package com.github.kr328.clash.warp

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Lightweight local SOCKS5 proxy on 127.0.0.1:10808 for Telegram (`tg://socks?server=127.0.0.1&port=10808`).
 * Relays TCP CONNECT tunnels with low overhead; when VPN is active, outbound sockets go through Mihomo TUN.
 */
object LocalTgProxyServer {

    const val HOST = "127.0.0.1"
    const val PORT = 10808
    const val TG_DEEP_LINK = "tg://socks?server=$HOST&port=$PORT"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptJob: Job? = null

    fun isRunning(): Boolean = serverSocket?.let { !it.isClosed } == true

    @Synchronized
    fun start(): Result<Unit> {
        if (isRunning()) return Result.success(Unit)
        return runCatching {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(HOST, PORT))
            serverSocket = ss
            acceptJob = scope.launch {
                AppLogger.system("TG SOCKS5 Proxy запущен на $HOST:$PORT")
                while (isActive && !ss.isClosed) {
                    val client = runCatching { ss.accept() }.getOrNull() ?: break
                    launch { handleClient(client) }
                }
            }
        }.onFailure { e ->
            AppLogger.system("Ошибка запуска TG SOCKS5 Proxy ($HOST:$PORT): ${e.message}", e)
            stop()
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        AppLogger.system("TG SOCKS5 Proxy остановлен")
    }

    fun openInTelegram(context: Context): Result<Unit> = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(TG_DEEP_LINK)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun handleClient(client: Socket) {
        client.use { c ->
            c.soTimeout = 30000
            val cIn = c.getInputStream()
            val cOut = c.getOutputStream()

            // 1. SOCKS5 greeting
            val ver = cIn.read()
            if (ver != 0x05) return
            val nMethods = cIn.read()
            if (nMethods <= 0) return
            val methods = ByteArray(nMethods)
            if (!readFully(cIn, methods)) return
            // Reply: no-auth (0x00)
            cOut.write(byteArrayOf(0x05, 0x00))
            cOut.flush()

            // 2. SOCKS5 request
            val header = ByteArray(4)
            if (!readFully(cIn, header)) return
            if (header[0].toInt() != 0x05 || header[1].toInt() != 0x01) {
                // Only CONNECT (0x01) supported
                cOut.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cOut.flush()
                return
            }

            val atyp = header[3].toInt() and 0xFF
            val targetHost: String = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    if (!readFully(cIn, addr)) return
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                0x03 -> {
                    val len = cIn.read()
                    if (len <= 0) return
                    val domain = ByteArray(len)
                    if (!readFully(cIn, domain)) return
                    String(domain, Charsets.UTF_8)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    if (!readFully(cIn, addr)) return
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                else -> return
            }

            val portBuf = ByteArray(2)
            if (!readFully(cIn, portBuf)) return
            val targetPort = ((portBuf[0].toInt() and 0xFF) shl 8) or (portBuf[1].toInt() and 0xFF)

            val remote = Socket()
            try {
                remote.connect(InetSocketAddress(targetHost, targetPort), 10000)
                remote.soTimeout = 0
                c.soTimeout = 0
            } catch (_: Exception) {
                cOut.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cOut.flush()
                runCatching { remote.close() }
                return
            }

            // Success reply
            cOut.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            cOut.flush()

            remote.use { r ->
                val rIn = r.getInputStream()
                val rOut = r.getOutputStream()
                val t1 = Thread { pipe(cIn, rOut) }
                t1.isDaemon = true
                t1.start()
                pipe(rIn, cOut)
                runCatching { t1.join(1000) }
            }
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun pipe(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Exception) {
            // Stream closed
        }
    }
}
