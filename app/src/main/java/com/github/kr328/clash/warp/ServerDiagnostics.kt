package com.github.kr328.clash.warp

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.github.kr328.clash.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Targeted local diagnostics (`DNS -> TCP -> TLS -> Proxy GET`) without any external APIs.
 * Runs ONLY on single servers/profiles or manually chosen subscription nodes — NEVER on url-test auto groups.
 */
object ServerDiagnostics {

    enum class StepStatus { OK, FAIL, SKIP }

    data class StepResult(
        val stage: String,
        val status: StepStatus,
        val latencyMs: Long,
        val detail: String,
    )

    data class Report(
        val targetName: String,
        val protocol: String,
        val server: String,
        val port: Int,
        val sni: String?,
        val steps: List<StepResult>,
        val summary: String,
        val suggestWarpDmeCascade: Boolean,
    )

    suspend fun run(
        context: Context,
        state: WarpAppState,
        targetName: String,
        protocol: String,
        server: String,
        port: Int,
        sni: String? = null,
    ): Report = withContext(Dispatchers.IO) {
        val steps = mutableListOf<StepResult>()
        val protoUp = protocol.uppercase()
        val isUdpOnly = protoUp.contains("WARP") || protoUp.contains("PROTON") ||
            protoUp.contains("AWG") || protoUp.contains("WG") ||
            protoUp == "HY2" || protoUp == "TUIC"

        AppLogger.system("Диагностика [$targetName] ($protocol $server:$port, sni=${sni ?: "-"}) старт")

        // 1. DNS
        var resolvedIp: String? = null
        val dnsStart = SystemClock.elapsedRealtime()
        val isIpLiteral = server.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || server.contains(':')
        if (isIpLiteral) {
            resolvedIp = server
            steps.add(StepResult("DNS", StepStatus.OK, 0L, "IP-адрес: $server (резолв не требуется)"))
        } else {
            val dnsRes = runCatching { InetAddress.getAllByName(server) }
            val dnsMs = SystemClock.elapsedRealtime() - dnsStart
            if (dnsRes.isSuccess && !dnsRes.getOrNull().isNullOrEmpty()) {
                resolvedIp = dnsRes.getOrNull()!!.first().hostAddress
                steps.add(StepResult("DNS", StepStatus.OK, dnsMs, "$server → $resolvedIp"))
            } else {
                val msg = dnsRes.exceptionOrNull()?.message ?: "Не удалось разрешить домен"
                steps.add(StepResult("DNS", StepStatus.FAIL, dnsMs, "Ошибка DNS: $msg"))
                return@withContext Report(
                    targetName = targetName,
                    protocol = protocol,
                    server = server,
                    port = port,
                    sni = sni,
                    steps = steps,
                    summary = "Домен не резолвится (проверьте DNS или доступность хоста).",
                    suggestWarpDmeCascade = false,
                )
            }
        }

        val targetIp = resolvedIp ?: server
        var tcpOk = false
        var tlsOk = false
        var tcpDropOrBan = false
        var tlsResetByDpi = false

        // 2. TCP Connect (~1.5s timeout)
        if (isUdpOnly) {
            steps.add(StepResult("TCP", StepStatus.SKIP, 0L, "UDP-протокол ($protocol) — проверка TCP пропущена"))
            steps.add(StepResult("TLS", StepStatus.SKIP, 0L, "UDP-протокол ($protocol) — проверка TCP/TLS пропущена"))
            tcpOk = true
            tlsOk = true
        } else {
            val tcpStart = SystemClock.elapsedRealtime()
            val tcpRes = runCatching {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(targetIp, port), 1500)
                }
            }
            val tcpMs = SystemClock.elapsedRealtime() - tcpStart
            if (tcpRes.isSuccess) {
                tcpOk = true
                steps.add(StepResult("TCP", StepStatus.OK, tcpMs, "TCP-соединение с $targetIp:$port установлено"))
            } else {
                tcpDropOrBan = true
                val reason = tcpRes.exceptionOrNull()?.message ?: "timeout"
                steps.add(StepResult("TCP", StepStatus.FAIL, tcpMs, "TCP Drop / Бан IP ($reason)"))
                steps.add(StepResult("TLS", StepStatus.SKIP, 0L, "Пропущено из-за обрыва TCP"))
            }

            // 3. TLS Handshake (with real SNI)
            if (tcpOk) {
                val tlsHost = sni?.takeIf { it.isNotBlank() } ?: server
                val tlsStart = SystemClock.elapsedRealtime()
                val tlsRes = runCatching {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    Socket().use { raw ->
                        raw.connect(InetSocketAddress(targetIp, port), 1800)
                        raw.soTimeout = 2500
                        val ssl = factory.createSocket(raw, tlsHost, port, true) as SSLSocket
                        try {
                            val params = ssl.sslParameters
                            if (!tlsHost.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) && !tlsHost.contains(':')) {
                                params.serverNames = listOf(SNIHostName(tlsHost))
                                ssl.sslParameters = params
                            }
                            ssl.startHandshake()
                            ssl.session.protocol
                        } finally {
                            runCatching { ssl.close() }
                        }
                    }
                }
                val tlsMs = SystemClock.elapsedRealtime() - tlsStart
                if (tlsRes.isSuccess) {
                    tlsOk = true
                    steps.add(
                        StepResult(
                            "TLS",
                            StepStatus.OK,
                            tlsMs,
                            "TLS OK (${tlsRes.getOrNull()}, SNI: $tlsHost)"
                        )
                    )
                } else {
                    val err = tlsRes.exceptionOrNull()
                    val msg = err?.message.orEmpty()
                    // Certificate mismatch on Reality/self-signed still proves TLS handshake passed DPI!
                    val isCertOnly = err is javax.net.ssl.SSLHandshakeException &&
                        (msg.contains("Trust anchor", true) ||
                            msg.contains("CertPathValidatorException", true) ||
                            msg.contains("Hostname", true))
                    if (isCertOnly) {
                        tlsOk = true
                        steps.add(
                            StepResult(
                                "TLS",
                                StepStatus.OK,
                                tlsMs,
                                "TLS дошёл до сервера (SNI: $tlsHost, сертификат Reality/self-signed)"
                            )
                        )
                    } else {
                        tlsResetByDpi = true
                        steps.add(
                            StepResult(
                                "TLS",
                                StepStatus.FAIL,
                                tlsMs,
                                "ТСПУ: сброс TLS/SNI (${msg.ifBlank { err?.javaClass?.simpleName ?: "RST" }})"
                            )
                        )
                    }
                }
            }
        }

        // 4. HTTP GET through proxy (only if TCP & TLS passed)
        var proxyGetOk = false
        if (tcpOk && tlsOk) {
            val getStart = SystemClock.elapsedRealtime()
            val ping = runCatching {
                ProxyLatencyTester.measureSingle(context, state, targetName)
            }.getOrNull()
            val getMs = SystemClock.elapsedRealtime() - getStart
            if (ping is ProxyLatencyTester.PingResult.Success) {
                proxyGetOk = true
                val quality = when {
                    ping.delayMs > 1200 -> "Высокая задержка (${ping.delayMs} мс — сервер перегружен)"
                    else -> "HTTP GET 204 OK (${ping.delayMs} мс)"
                }
                steps.add(StepResult("GET", StepStatus.OK, ping.delayMs.toLong(), quality))
            } else {
                val errMsg = (ping as? ProxyLatencyTester.PingResult.Error)?.reason ?: "Таймаут / Ошибка прокси"
                steps.add(StepResult("GET", StepStatus.FAIL, getMs, "Перегружен / Ошибка прокси ($errMsg)"))
            }
        } else {
            steps.add(StepResult("GET", StepStatus.SKIP, 0L, "Пропущено: не пройдены TCP/TLS"))
        }

        val summary = when {
            tcpDropOrBan -> "TCP Drop / Бан IP. Попробуйте каскад через WARP-DME."
            tlsResetByDpi -> "ТСПУ: сброс TLS/SNI. Попробуйте каскад через WARP-DME."
            proxyGetOk -> "Узел полностью рабочий (DNS, транспорт и прокси отвечают)."
            isUdpOnly -> "UDP-туннель не отвечает на HTTP GET. Проверьте режим обфускации AWG 3.1, порт или каскад через WARP-DME."
            else -> "TCP/TLS пройдены, но сам прокси перегружен или не отвечает на HTTP GET."
        }

        val suggestCascade = tcpDropOrBan || tlsResetByDpi || (isUdpOnly && !proxyGetOk)
        AppLogger.system("Диагностика [$targetName] завершена: $summary")
        Report(
            targetName = targetName,
            protocol = protocol,
            server = server,
            port = port,
            sni = sni,
            steps = steps,
            summary = summary,
            suggestWarpDmeCascade = suggestCascade,
        )
    }

    fun showReportDialog(
        context: Context,
        report: Report,
        onTryWarpDmeCascade: (() -> Unit)? = null,
    ) {
        val d = context.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).toInt(), pad, (6 * d).toInt())
        }

        val header = TextView(context).apply {
            text = "${report.protocol} • ${report.server}:${report.port}" +
                (report.sni?.let { "\nSNI: $it" } ?: "")
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        container.addView(header)

        for (step in report.steps) {
            val icon = when (step.status) {
                StepStatus.OK -> "✅"
                StepStatus.FAIL -> "❌"
                StepStatus.SKIP -> "⏭"
            }
            val color = when (step.status) {
                StepStatus.OK -> "#34D399"
                StepStatus.FAIL -> "#FB7185"
                StepStatus.SKIP -> "#94A3B8"
            }
            val msStr = if (step.latencyMs > 0L) " (${step.latencyMs} мс)" else ""
            val row = TextView(context).apply {
                text = "$icon ${step.stage}$msStr\n${step.detail}"
                textSize = 12.5f
                setTextColor(Color.parseColor(color))
                setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
            }
            container.addView(row)
        }

        val summaryView = TextView(context).apply {
            text = "\nИтог: ${report.summary}"
            textSize = 13f
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
        }
        container.addView(summaryView)

        val scroll = ScrollView(context).apply { addView(container) }
        val builder = MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Диагностика: ${report.targetName}")
            .setView(scroll)
            .setPositiveButton("Закрыть", null)

        if (report.suggestWarpDmeCascade && onTryWarpDmeCascade != null) {
            builder.setNeutralButton("Попробовать через WARP-DME") { _, _ ->
                onTryWarpDmeCascade()
            }
        }
        builder.show()
    }
}
