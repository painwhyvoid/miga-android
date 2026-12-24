package com.github.kr328.clash.warp

import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Parses proxy URIs (vless, hy2/hysteria2, tuic, ss/ss-2022, trojan), Base64 URI lists,
 * and Clash/Mihomo YAML `proxies:` blocks into valid Mihomo YAML entries.
 * All proxy names are double-quoted so emojis and special characters never break YAML.
 */
object ProxyUriParser {

    data class ParsedProxy(
        val name: String,
        val protocol: String, // "VLESS", "HY2", "TUIC", "SS", "Trojan", "Clash"
        val server: String,
        val port: Int,
        val rawUri: String,
        val yamlBlock: String,
    )

    data class ParseResult(
        val format: String, // "Clash YAML", "Base64 URI-list", "URI-list", "Xray JSON", "Happ crypt", "HTML", "Empty", "Unknown"
        val proxies: List<ParsedProxy>,
    )

    fun parseInput(rawText: String): List<ParsedProxy> = parseInputWithFormat(rawText).proxies

    fun parseInputWithFormat(rawText: String): ParseResult {
        val trimmed = rawText.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return ParseResult("Empty", emptyList())

        if (looksLikeHappCrypt(trimmed)) {
            return ParseResult("Happ crypt", emptyList())
        }
        if (looksLikeHtml(trimmed)) {
            return ParseResult("HTML", emptyList())
        }

        // Try Xray JSON (single object or array of configs with `outbounds`)
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val xrayParsed = runCatching { parseXrayJson(trimmed) }.getOrDefault(emptyList())
            if (xrayParsed.isNotEmpty()) {
                return ParseResult("Xray JSON", xrayParsed)
            }
        }

        // Try direct URI lines
        val directLines = splitCandidateLines(trimmed)
        val directParsed = directLines.mapNotNull { parseSingleUri(it) }
        if (directParsed.isNotEmpty()) {
            return ParseResult("URI-list", directParsed)
        }

        // Try Clash/Mihomo YAML proxies section
        if (looksLikeClashYaml(trimmed)) {
            val yamlParsed = parseClashYamlProxies(trimmed)
            if (yamlParsed.isNotEmpty()) {
                return ParseResult("Clash YAML", yamlParsed)
            }
        }

        // Try Base64 decoding (subscription body or encoded link bundle)
        val decoded = tryDecodeBase64(trimmed)?.trim()?.removePrefix("\uFEFF")
        if (!decoded.isNullOrBlank()) {
            if (looksLikeHappCrypt(decoded)) {
                return ParseResult("Happ crypt", emptyList())
            }
            if (looksLikeHtml(decoded)) {
                return ParseResult("HTML", emptyList())
            }
            if (decoded.startsWith("{") || decoded.startsWith("[")) {
                val xrayDecoded = runCatching { parseXrayJson(decoded) }.getOrDefault(emptyList())
                if (xrayDecoded.isNotEmpty()) {
                    return ParseResult("Xray JSON", xrayDecoded)
                }
            }
            val decodedLines = splitCandidateLines(decoded)
            val decodedParsed = decodedLines.mapNotNull { parseSingleUri(it) }
            if (decodedParsed.isNotEmpty()) {
                return ParseResult("Base64 URI-list", decodedParsed)
            }
            if (looksLikeClashYaml(decoded)) {
                val yamlParsed = parseClashYamlProxies(decoded)
                if (yamlParsed.isNotEmpty()) {
                    return ParseResult("Clash YAML", yamlParsed)
                }
            }
        }

        return ParseResult("Unknown", emptyList())
    }

    fun sanitizeProxyName(raw: String): String {
        return raw.replace(',', ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifEmpty { "Proxy" }
    }

    fun parseSingleUri(rawUri: String): ParsedProxy? {
        val line = rawUri.trim()
        if (line.isEmpty()) return null
        val scheme = line.substringBefore("://", "").lowercase()
        val parsed = when (scheme) {
            "vless" -> runCatching { parseVless(line) }.getOrNull()
            "vmess" -> runCatching { parseVmess(line) }.getOrNull()
            "hy2", "hysteria2" -> runCatching { parseHysteria2(line) }.getOrNull()
            "tuic" -> runCatching { parseTuic(line) }.getOrNull()
            "ss" -> runCatching { parseShadowsocks(line) }.getOrNull()
            "trojan" -> runCatching { parseTrojan(line) }.getOrNull()
            else -> null
        } ?: return null
        val safeName = sanitizeProxyName(parsed.name)
        return if (safeName != parsed.name) {
            parsed.copy(name = safeName, yamlBlock = renameYamlBlock(parsed.yamlBlock, safeName))
        } else {
            parsed
        }
    }

    fun isProxyUri(text: String): Boolean {
        val s = text.trim().lowercase()
        return s.startsWith("vless://") ||
            s.startsWith("hy2://") ||
            s.startsWith("hysteria2://") ||
            s.startsWith("tuic://") ||
            s.startsWith("ss://") ||
            s.startsWith("trojan://")
    }

    fun renameYamlBlock(yamlBlock: String, newName: String): String {
        val safeName = sanitizeProxyName(newName)
        val lines = yamlBlock.lines()
        if (lines.isEmpty()) return yamlBlock
        val out = StringBuilder()
        var replaced = false
        for (line in lines) {
            val trimmed = line.trimStart()
            if (!replaced && trimmed.startsWith("- {")) {
                val flowRegex = Regex("""(\bname\s*:\s*)("([^"\\]|\\.)*"|'[^']*'|[^,}\]]+)""")
                val match = flowRegex.find(line)
                val updated = if (match != null) {
                    line.replaceRange(match.range, "${match.groupValues[1]}${yamlStr(safeName)}")
                } else {
                    line
                }
                out.append(updated).append('\n')
                replaced = true
            } else if (!replaced && trimmed.startsWith("- name:")) {
                out.append("  - name: ").append(yamlStr(safeName)).append('\n')
                replaced = true
            } else if (!replaced && trimmed.startsWith("name:")) {
                val indent = line.takeWhile { it.isWhitespace() }
                out.append(indent).append("name: ").append(yamlStr(safeName)).append('\n')
                replaced = true
            } else if (line.isNotEmpty()) {
                out.append(line).append('\n')
            }
        }
        return out.toString()
    }

    private fun parseVless(raw: String): ParsedProxy? {
        val parsed = splitUriParts(raw) ?: return null
        val uuid = urlDecode(parsed.userInfo)
        val server = parsed.host
        val port = parsed.port ?: return null
        if (uuid.isEmpty() || server.isEmpty()) return null

        val params = parsed.params
        val name = parsed.fragment?.takeIf { it.isNotBlank() } ?: "VLESS $server:$port"
        val security = params["security"]?.lowercase().orEmpty()
        val rawNetwork = params["type"]?.lowercase()?.takeIf { it.isNotEmpty() } ?: "tcp"
        val network = when (rawNetwork) {
            "splithttp" -> "xhttp"
            else -> rawNetwork
        }
        val flow = params["flow"].orEmpty()
        val encryption = params["encryption"]?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }
        val sni = params["sni"]?.takeIf { it.isNotEmpty() } ?: params["servername"]?.takeIf { it.isNotEmpty() }
        val fp = params["fp"]?.takeIf { it.isNotEmpty() } ?: "chrome"
        val alpn = splitCommaList(params["alpn"])
        val allowInsecure = isTruthy(params["allowInsecure"]) || isTruthy(params["insecure"])
        val enableTls = security == "tls" || security == "reality"

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: vless")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            appendLine("    uuid: ${yamlStr(uuid)}")
            appendLine("    udp: true")
            if (flow.isNotEmpty()) {
                appendLine("    flow: ${yamlStr(flow)}")
            }
            if (encryption != null) {
                appendLine("    encryption: ${yamlStr(encryption)}")
            }
            if (enableTls) {
                appendLine("    tls: true")
                appendLine("    client-fingerprint: ${yamlStr(fp)}")
                val effectiveSni = sni ?: if (network == "ws" || network == "xhttp") params["host"]?.takeIf { it.isNotEmpty() } else null
                if (!effectiveSni.isNullOrEmpty()) {
                    appendLine("    servername: ${yamlStr(effectiveSni)}")
                }
                if (alpn.isNotEmpty()) {
                    appendLine("    alpn:")
                    alpn.forEach { appendLine("      - ${yamlStr(it)}") }
                }
                if (allowInsecure) {
                    appendLine("    skip-cert-verify: true")
                }
            }
            if (security == "reality") {
                val pbk = params["pbk"].orEmpty()
                val sid = params["sid"].orEmpty()
                if (pbk.isNotEmpty()) {
                    appendLine("    reality-opts:")
                    appendLine("      public-key: ${yamlStr(pbk)}")
                    if (sid.isNotEmpty()) {
                        appendLine("      short-id: ${yamlStr(sid)}")
                    }
                }
            }
            if (network != "tcp") {
                appendLine("    network: $network")
                when (network) {
                    "ws" -> {
                        val path = params["path"]?.takeIf { it.isNotEmpty() } ?: "/"
                        val hostHeader = params["host"]?.takeIf { it.isNotEmpty() }
                        appendLine("    ws-opts:")
                        appendLine("      path: ${yamlStr(path)}")
                        if (hostHeader != null) {
                            appendLine("      headers:")
                            appendLine("        Host: ${yamlStr(hostHeader)}")
                        }
                    }
                    "grpc" -> {
                        val serviceName = params["serviceName"]?.takeIf { it.isNotEmpty() }
                            ?: params["path"]?.takeIf { it.isNotEmpty() }.orEmpty()
                        if (serviceName.isNotEmpty()) {
                            appendLine("    grpc-opts:")
                            appendLine("      grpc-service-name: ${yamlStr(serviceName)}")
                        }
                    }
                    "xhttp" -> {
                        val path = params["path"]?.takeIf { it.isNotEmpty() } ?: "/"
                        val hostHeader = params["host"]?.takeIf { it.isNotEmpty() }
                        val mode = params["mode"]?.takeIf { it.isNotEmpty() }
                        appendLine("    xhttp-opts:")
                        appendLine("      path: ${yamlStr(path)}")
                        if (hostHeader != null) {
                            appendLine("      host: ${yamlStr(hostHeader)}")
                        }
                        if (mode != null) {
                            appendLine("      mode: ${yamlStr(mode)}")
                        }
                    }
                    "http", "h2" -> {
                        val path = params["path"]?.takeIf { it.isNotEmpty() }
                        val hostHeader = params["host"]?.takeIf { it.isNotEmpty() }
                        if (path != null || hostHeader != null) {
                            val optsKey = if (network == "h2") "h2-opts" else "http-opts"
                            appendLine("    $optsKey:")
                            if (path != null) {
                                if (network == "h2") {
                                    appendLine("      path: ${yamlStr(path)}")
                                } else {
                                    appendLine("      path:")
                                    appendLine("        - ${yamlStr(path)}")
                                }
                            }
                            if (hostHeader != null) {
                                if (network == "h2") {
                                    appendLine("      host:")
                                    appendLine("        - ${yamlStr(hostHeader)}")
                                } else {
                                    appendLine("      headers:")
                                    appendLine("        Host:")
                                    appendLine("          - ${yamlStr(hostHeader)}")
                                }
                            }
                        }
                    }
                }
            }
        }
        return ParsedProxy(name, "VLESS", server, port, raw, yaml)
    }

    private fun parseHysteria2(raw: String): ParsedProxy? {
        val parsed = splitUriParts(raw) ?: return null
        val password = urlDecode(parsed.userInfo)
        val server = parsed.host
        val port = parsed.port ?: 443
        if (password.isEmpty() || server.isEmpty()) return null

        val params = parsed.params
        val name = parsed.fragment?.takeIf { it.isNotBlank() } ?: "HY2 $server:$port"
        val sni = params["sni"]?.takeIf { it.isNotEmpty() } ?: params["peer"]?.takeIf { it.isNotEmpty() }
        val obfs = params["obfs"]?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }
        val obfsPassword = params["obfs-password"]?.takeIf { it.isNotEmpty() }
        val allowInsecure = isTruthy(params["insecure"]) || isTruthy(params["allowInsecure"])
        val mport = params["mport"]?.takeIf { it.isNotEmpty() }
        val alpn = splitCommaList(params["alpn"])

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: hysteria2")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            if (mport != null) {
                appendLine("    ports: ${yamlStr(mport)}")
            }
            appendLine("    password: ${yamlStr(password)}")
            if (obfs != null) {
                appendLine("    obfs: ${yamlStr(obfs)}")
            }
            if (obfsPassword != null) {
                appendLine("    obfs-password: ${yamlStr(obfsPassword)}")
            }
            if (sni != null) {
                appendLine("    sni: ${yamlStr(sni)}")
            }
            if (alpn.isNotEmpty()) {
                appendLine("    alpn:")
                alpn.forEach { appendLine("      - ${yamlStr(it)}") }
            }
            if (allowInsecure) {
                appendLine("    skip-cert-verify: true")
            }
        }
        return ParsedProxy(name, "HY2", server, port, raw, yaml)
    }

    private fun parseTuic(raw: String): ParsedProxy? {
        val parsed = splitUriParts(raw) ?: return null
        val server = parsed.host
        val port = parsed.port ?: 443
        if (server.isEmpty() || parsed.userInfo.isEmpty()) return null

        val colonIdx = parsed.userInfo.indexOf(':')
        val uuid: String
        val password: String
        val token: String
        if (colonIdx > 0) {
            uuid = urlDecode(parsed.userInfo.substring(0, colonIdx))
            password = urlDecode(parsed.userInfo.substring(colonIdx + 1))
            token = ""
        } else {
            uuid = ""
            password = ""
            token = urlDecode(parsed.userInfo)
        }

        val params = parsed.params
        val name = parsed.fragment?.takeIf { it.isNotBlank() } ?: "TUIC $server:$port"
        val congestion = params["congestion_control"]?.takeIf { it.isNotEmpty() }
            ?: params["congestion-controller"]?.takeIf { it.isNotEmpty() }
            ?: "bbr"
        val udpMode = params["udp_relay_mode"]?.takeIf { it.isNotEmpty() }
            ?: params["udp-relay-mode"]?.takeIf { it.isNotEmpty() }
            ?: "native"
        val sni = params["sni"]?.takeIf { it.isNotEmpty() }
        val alpn = splitCommaList(params["alpn"]).ifEmpty { listOf("h3") }
        val allowInsecure = isTruthy(params["allow_insecure"]) || isTruthy(params["allowInsecure"]) || isTruthy(params["insecure"])
        val disableSni = isTruthy(params["disable_sni"])
        val reduceRtt = isTruthy(params["reduce_rtt"])

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: tuic")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            if (uuid.isNotEmpty()) {
                appendLine("    uuid: ${yamlStr(uuid)}")
                appendLine("    password: ${yamlStr(password)}")
            } else {
                appendLine("    token: ${yamlStr(token)}")
            }
            appendLine("    congestion-controller: ${yamlStr(congestion)}")
            appendLine("    udp-relay-mode: ${yamlStr(udpMode)}")
            if (alpn.isNotEmpty()) {
                appendLine("    alpn:")
                alpn.forEach { appendLine("      - ${yamlStr(it)}") }
            }
            if (sni != null) {
                appendLine("    sni: ${yamlStr(sni)}")
            }
            if (disableSni) {
                appendLine("    disable-sni: true")
            }
            if (reduceRtt) {
                appendLine("    reduce-rtt: true")
            }
            if (allowInsecure) {
                appendLine("    skip-cert-verify: true")
            }
        }
        return ParsedProxy(name, "TUIC", server, port, raw, yaml)
    }

    private fun parseShadowsocks(raw: String): ParsedProxy? {
        // Formats:
        // 1) ss://base64(method:password)@host:port?plugin=...#name
        // 2) ss://method:password@host:port#name (SS-2022 plain or URL-encoded)
        // 3) ss://base64(method:password@host:port)#name
        val afterScheme = raw.substringAfter("://", "")
        val hashIdx = afterScheme.indexOf('#')
        val fragment = if (hashIdx >= 0) urlDecode(afterScheme.substring(hashIdx + 1)) else null
        val beforeHash = if (hashIdx >= 0) afterScheme.substring(0, hashIdx) else afterScheme

        val qIdx = beforeHash.indexOf('?')
        val query = if (qIdx >= 0) beforeHash.substring(qIdx + 1) else ""
        val authorityPart = if (qIdx >= 0) beforeHash.substring(0, qIdx) else beforeHash

        val params = parseQueryParams(query)
        val method: String
        val password: String
        val server: String
        val port: Int

        if ('@' in authorityPart) {
            val atIdx = authorityPart.lastIndexOf('@')
            val userPart = authorityPart.substring(0, atIdx)
            val hostPort = parseHostPort(authorityPart.substring(atIdx + 1)) ?: return null
            server = hostPort.first
            port = hostPort.second ?: return null

            val creds = if (':' in userPart && userPart.substringBefore(':').startsWith("2022-") ||
                (':' in urlDecode(userPart) && !isLikelyBase64MethodPass(userPart))
            ) {
                urlDecode(userPart)
            } else {
                tryDecodeBase64(urlDecode(userPart)) ?: urlDecode(userPart)
            }
            val colon = creds.indexOf(':')
            if (colon <= 0) return null
            method = creds.substring(0, colon)
            password = creds.substring(colon + 1)
        } else {
            val decoded = tryDecodeBase64(authorityPart) ?: return null
            val atIdx = decoded.lastIndexOf('@')
            if (atIdx <= 0) return null
            val creds = decoded.substring(0, atIdx)
            val hostPort = parseHostPort(decoded.substring(atIdx + 1)) ?: return null
            val colon = creds.indexOf(':')
            if (colon <= 0) return null
            method = creds.substring(0, colon)
            password = creds.substring(colon + 1)
            server = hostPort.first
            port = hostPort.second ?: return null
        }

        val name = fragment?.takeIf { it.isNotBlank() } ?: "SS $server:$port"
        val pluginRaw = params["plugin"]?.takeIf { it.isNotEmpty() }

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: ss")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            appendLine("    cipher: ${yamlStr(method)}")
            appendLine("    password: ${yamlStr(password)}")
            appendLine("    udp: true")
            if (pluginRaw != null) {
                val parts = pluginRaw.split(';')
                val pluginName = parts.firstOrNull().orEmpty()
                if (pluginName == "obfs-local" || pluginName == "simple-obfs") {
                    appendLine("    plugin: obfs")
                    val opts = parts.drop(1).associate {
                        it.substringBefore('=') to it.substringAfter('=', "")
                    }
                    if (opts.isNotEmpty()) {
                        appendLine("    plugin-opts:")
                        opts["obfs"]?.let { appendLine("      mode: ${yamlStr(it)}") }
                        opts["obfs-host"]?.let { appendLine("      host: ${yamlStr(it)}") }
                    }
                } else if (pluginName == "v2ray-plugin") {
                    appendLine("    plugin: v2ray-plugin")
                    val opts = parts.drop(1)
                    if (opts.isNotEmpty()) {
                        appendLine("    plugin-opts:")
                        var hasMode = false
                        for (opt in opts) {
                            when {
                                opt == "tls" -> appendLine("      tls: true")
                                opt.startsWith("mode=") -> {
                                    hasMode = true
                                    appendLine("      mode: ${yamlStr(opt.substringAfter('='))}")
                                }
                                opt.startsWith("host=") -> appendLine("      host: ${yamlStr(opt.substringAfter('='))}")
                                opt.startsWith("path=") -> appendLine("      path: ${yamlStr(opt.substringAfter('='))}")
                            }
                        }
                        if (!hasMode) appendLine("      mode: websocket")
                    }
                }
            }
        }
        return ParsedProxy(name, "SS", server, port, raw, yaml)
    }

    private fun parseTrojan(raw: String): ParsedProxy? {
        val parsed = splitUriParts(raw) ?: return null
        val password = urlDecode(parsed.userInfo)
        val server = parsed.host
        val port = parsed.port ?: 443
        if (password.isEmpty() || server.isEmpty()) return null

        val params = parsed.params
        val name = parsed.fragment?.takeIf { it.isNotBlank() } ?: "Trojan $server:$port"
        val sni = params["sni"]?.takeIf { it.isNotEmpty() } ?: params["peer"]?.takeIf { it.isNotEmpty() }
        val fp = params["fp"]?.takeIf { it.isNotEmpty() } ?: "chrome"
        val allowInsecure = isTruthy(params["allowInsecure"]) || isTruthy(params["insecure"])
        val network = params["type"]?.lowercase()?.takeIf { it.isNotEmpty() && it != "tcp" }
        val alpn = splitCommaList(params["alpn"])

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: trojan")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            appendLine("    password: ${yamlStr(password)}")
            appendLine("    udp: true")
            appendLine("    client-fingerprint: ${yamlStr(fp)}")
            if (sni != null) {
                appendLine("    sni: ${yamlStr(sni)}")
            }
            if (alpn.isNotEmpty()) {
                appendLine("    alpn:")
                alpn.forEach { appendLine("      - ${yamlStr(it)}") }
            }
            if (allowInsecure) {
                appendLine("    skip-cert-verify: true")
            }
            if (params["security"]?.equals("reality", ignoreCase = true) == true) {
                val pbk = params["pbk"].orEmpty()
                val sid = params["sid"].orEmpty()
                if (pbk.isNotEmpty()) {
                    appendLine("    reality-opts:")
                    appendLine("      public-key: ${yamlStr(pbk)}")
                    if (sid.isNotEmpty()) {
                        appendLine("      short-id: ${yamlStr(sid)}")
                    }
                }
            }
            if (network == "ws") {
                val path = params["path"]?.takeIf { it.isNotEmpty() } ?: "/"
                val hostHeader = params["host"]?.takeIf { it.isNotEmpty() }
                appendLine("    network: ws")
                appendLine("    ws-opts:")
                appendLine("      path: ${yamlStr(path)}")
                if (hostHeader != null) {
                    appendLine("      headers:")
                    appendLine("        Host: ${yamlStr(hostHeader)}")
                }
            } else if (network == "grpc") {
                val serviceName = params["serviceName"]?.takeIf { it.isNotEmpty() }.orEmpty()
                appendLine("    network: grpc")
                if (serviceName.isNotEmpty()) {
                    appendLine("    grpc-opts:")
                    appendLine("      grpc-service-name: ${yamlStr(serviceName)}")
                }
            }
        }
        return ParsedProxy(name, "Trojan", server, port, raw, yaml)
    }

    /**
     * Extracts proxy definitions from a Clash/Mihomo YAML subscription document,
     * preserving nested fields and ensuring every proxy name is double-quoted.
     */
    fun parseClashYamlProxies(yamlText: String): List<ParsedProxy> {
        val lines = yamlText.lines()
        val startIdx = lines.indexOfFirst { it.trim() == "proxies:" }
        if (startIdx < 0) return emptyList()

        val items = mutableListOf<List<String>>()
        var currentItem: MutableList<String>? = null

        for (i in (startIdx + 1) until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val indent = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
            // Stop once another top-level YAML key starts (e.g. proxy-groups:, rules:)
            if (indent == 0 && !trimmed.startsWith("-")) {
                break
            }

            if (trimmed.startsWith("- ") && indent <= 2) {
                currentItem?.let { items.add(it) }
                currentItem = mutableListOf(line)
            } else {
                currentItem?.add(line)
            }
        }
        currentItem?.let { items.add(it) }

        return items.mapNotNull { itemLines ->
            convertYamlItemBlock(itemLines)
        }
    }

    private fun convertYamlItemBlock(itemLines: List<String>): ParsedProxy? {
        if (itemLines.isEmpty()) return null
        val firstLineTrimmed = itemLines.first().trim()
        // Handle single-line flow map: - {name: "...", type: vless, server: "...", port: 443, ...}
        if (firstLineTrimmed.startsWith("- {") && firstLineTrimmed.endsWith("}")) {
            val flowBody = firstLineTrimmed.removePrefix("- {").removeSuffix("}")
            val rawName = extractYamlScalar(flowBody, "name") ?: return null
            val name = sanitizeProxyName(rawName)
            val server = extractYamlScalar(flowBody, "server").orEmpty()
            val port = extractYamlScalar(flowBody, "port")?.toIntOrNull() ?: 443
            val type = extractYamlScalar(flowBody, "type")?.uppercase() ?: "PROXY"
            val fixedBlock = renameYamlBlock("  $firstLineTrimmed\n", name)
            return ParsedProxy(name, normalizeProto(type), server, port, "", fixedBlock)
        }

        // Standard multi-line YAML block item
        var name: String? = null
        var server = ""
        var port = 443
        var type = "PROXY"

        val baseIndent = itemLines.first().indexOf('-').coerceAtLeast(0)
        val normalized = mutableListOf<String>()

        for ((idx, rawLine) in itemLines.withIndex()) {
            val trimmed = rawLine.trim()
            if (idx == 0) {
                val afterDash = trimmed.removePrefix("-").trim()
                val k = afterDash.substringBefore(':').trim()
                val v = unquoteYaml(afterDash.substringAfter(':', "").trim())
                when (k) {
                    "name" -> {
                        name = v
                        normalized.add("  - name: ${yamlStr(v)}")
                    }
                    else -> {
                        if (k == "server") server = v
                        if (k == "port") port = v.toIntOrNull() ?: port
                        if (k == "type") type = v
                        normalized.add("  - $afterDash")
                    }
                }
            } else {
                val rawIndent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                val relIndent = (rawIndent - baseIndent).coerceAtLeast(2)
                val indentStr = " ".repeat(relIndent + 2)
                val k = trimmed.substringBefore(':').trim()
                val v = unquoteYaml(trimmed.substringAfter(':', "").trim())
                if (relIndent <= 2) {
                    when (k) {
                        "name" -> {
                            name = v
                            normalized.add("${indentStr}name: ${yamlStr(v)}")
                        }
                        "server" -> {
                            server = v
                            normalized.add("$indentStr$trimmed")
                        }
                        "port" -> {
                            port = v.toIntOrNull() ?: port
                            normalized.add("$indentStr$trimmed")
                        }
                        "type" -> {
                            type = v
                            normalized.add("$indentStr$trimmed")
                        }
                        else -> normalized.add("$indentStr$trimmed")
                    }
                } else {
                    normalized.add("$indentStr$trimmed")
                }
            }
        }

        val resolvedName = name?.takeIf { it.isNotBlank() }?.let { sanitizeProxyName(it) } ?: return null
        val rawBlock = normalized.joinToString("\n", postfix = "\n")
        val yamlBlock = if (resolvedName != name) renameYamlBlock(rawBlock, resolvedName) else rawBlock
        return ParsedProxy(resolvedName, normalizeProto(type), server, port, "", yamlBlock)
    }

    private fun extractYamlScalar(flowBody: String, key: String): String? {
        val regex = Regex("""(?:^|,)\s*$key\s*:\s*("([^"\\]|\\.)*"|'[^']*'|[^,}\]]+)""")
        val match = regex.find(flowBody) ?: return null
        return unquoteYaml(match.groupValues[1].trim())
    }

    fun normalizeGroupBaseName(rawName: String): String {
        return rawName
            .replace(Regex("(?:\\s*(?:\\(\\s*\\d+\\s*\\)|#\\s*\\d+))+\\s*$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    data class SubscriptionGroupBucket(
        val name: String,
        val protocol: String,
        val nodes: List<SubscriptionNode>,
    )

    data class SubscriptionGrouping(
        val autoGroups: List<SubscriptionGroupBucket>,
        val standaloneNodes: List<SubscriptionNode>,
    )

    fun buildSubscriptionGrouping(nodes: List<SubscriptionNode>): SubscriptionGrouping {
        val buckets = linkedMapOf<String, MutableList<SubscriptionNode>>()
        for (node in nodes) {
            val base = normalizeGroupBaseName(node.name).ifEmpty { node.name }
            buckets.getOrPut(base) { mutableListOf() }.add(node)
        }
        val autoGroups = mutableListOf<SubscriptionGroupBucket>()
        val standalone = mutableListOf<SubscriptionNode>()
        for ((base, list) in buckets) {
            if (list.size >= 2) {
                val protos = list.map { normalizeProto(it.protocol) }.distinct()
                val protoLabel = if (protos.size == 1) protos.first() else protos.take(2).joinToString("/")
                autoGroups.add(SubscriptionGroupBucket(base, protoLabel, list))
            } else {
                standalone.add(list.first())
            }
        }
        return SubscriptionGrouping(autoGroups, standalone)
    }

    fun normalizeProto(rawType: String): String = when (rawType.lowercase().trim()) {
        "vless" -> "VLESS"
        "vmess" -> "VMESS"
        "hysteria2", "hy2", "hysteria" -> "HY2"
        "tuic" -> "TUIC"
        "ss", "shadowsocks" -> "SS"
        "trojan" -> "TROJAN"
        "wireguard", "wg" -> "WG"
        "awg", "amneziawg", "wg / awg 3.1" -> "AWG 3.1"
        else -> rawType.trim().uppercase().ifEmpty { "PROXY" }
    }

    private fun parseVmess(raw: String): ParsedProxy? {
        val payload = raw.substringAfter("vmess://", "").trim()
        if (payload.isEmpty()) return null
        val jsonStr = tryDecodeBase64(payload) ?: return null
        val obj = runCatching { JsonParser.parseString(jsonStr).asJsonObject }.getOrNull() ?: return null
        val server = obj.str("add")?.takeIf { it.isNotBlank() } ?: return null
        val port = obj.int("port") ?: obj.str("port")?.toIntOrNull() ?: return null
        val uuid = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val alterId = obj.int("aid") ?: obj.str("aid")?.toIntOrNull() ?: 0
        val cipher = obj.str("scy")?.takeIf { it.isNotBlank() } ?: "auto"
        val net = obj.str("net")?.lowercase()?.takeIf { it.isNotBlank() } ?: "tcp"
        val tls = obj.str("tls")?.lowercase().orEmpty() == "tls"
        val sni = obj.str("sni")?.takeIf { it.isNotBlank() } ?: obj.str("host")?.takeIf { it.isNotBlank() }
        val fp = obj.str("fp")?.takeIf { it.isNotBlank() } ?: "chrome"
        val path = obj.str("path")?.takeIf { it.isNotBlank() } ?: "/"
        val host = obj.str("host")?.takeIf { it.isNotBlank() }
        val name = sanitizeProxyName(obj.str("ps")?.takeIf { it.isNotBlank() } ?: "VMess $server:$port")

        val yaml = buildString {
            appendLine("  - name: ${yamlStr(name)}")
            appendLine("    type: vmess")
            appendLine("    server: ${yamlStr(server)}")
            appendLine("    port: $port")
            appendLine("    uuid: ${yamlStr(uuid)}")
            appendLine("    alterId: $alterId")
            appendLine("    cipher: ${yamlStr(cipher)}")
            appendLine("    udp: true")
            if (tls) {
                appendLine("    tls: true")
                appendLine("    client-fingerprint: ${yamlStr(fp)}")
                if (!sni.isNullOrEmpty()) appendLine("    servername: ${yamlStr(sni)}")
            }
            if (net == "ws") {
                appendLine("    network: ws")
                appendLine("    ws-opts:")
                appendLine("      path: ${yamlStr(path)}")
                if (host != null) {
                    appendLine("      headers:")
                    appendLine("        Host: ${yamlStr(host)}")
                }
            } else if (net == "grpc") {
                appendLine("    network: grpc")
                appendLine("    grpc-opts:")
                appendLine("      grpc-service-name: ${yamlStr(path)}")
            }
        }
        return ParsedProxy(name, "VMess", server, port, raw, yaml)
    }

    fun injectDialerProxy(yamlBlock: String, dialerProxy: String): String {
        val trimmed = yamlBlock.trimEnd()
        if (trimmed.startsWith("  - {") && trimmed.endsWith("}")) {
            if (trimmed.contains("dialer-proxy:")) return yamlBlock
            return trimmed.dropLast(1) + ", dialer-proxy: ${yamlStr(dialerProxy)}}\n"
        }
        val filtered = yamlBlock.lines().filterNot { it.trimStart().startsWith("dialer-proxy:") }
        val sb = StringBuilder()
        for (line in filtered) {
            if (line.isNotEmpty()) sb.appendLine(line)
        }
        sb.appendLine("    dialer-proxy: ${yamlStr(dialerProxy)}")
        return sb.toString()
    }

    fun extractSni(yamlBlock: String): String? {
        for (key in listOf("servername", "sni")) {
            val m = Regex("""(?m)^\s*$key\s*:\s*(.+)$""").find(yamlBlock)
                ?: Regex("""$key\s*:\s*("([^"\\]|\\.)*"|'[^']*'|[^,}\]]+)""").find(yamlBlock)
            if (m != null) {
                val v = unquoteYaml(m.groupValues[1].trim())
                if (v.isNotEmpty()) return v
            }
        }
        return null
    }

    private data class SplitUri(
        val scheme: String,
        val userInfo: String,
        val host: String,
        val port: Int?,
        val params: Map<String, String>,
        val fragment: String?,
    )

    private fun splitUriParts(raw: String): SplitUri? {
        val schemeIdx = raw.indexOf("://")
        if (schemeIdx <= 0) return null
        val scheme = raw.substring(0, schemeIdx).lowercase()
        val rest = raw.substring(schemeIdx + 3)

        val hashIdx = rest.indexOf('#')
        val fragment = if (hashIdx >= 0) urlDecode(rest.substring(hashIdx + 1)) else null
        val beforeHash = if (hashIdx >= 0) rest.substring(0, hashIdx) else rest

        val qIdx = beforeHash.indexOf('?')
        val query = if (qIdx >= 0) beforeHash.substring(qIdx + 1) else ""
        val authority = if (qIdx >= 0) beforeHash.substring(0, qIdx) else beforeHash

        // Strip trailing slash from host:port/?... if present
        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx) else ""
        val hostPortRaw = (if (atIdx >= 0) authority.substring(atIdx + 1) else authority).substringBefore('/')
        val (host, port) = parseHostPort(hostPortRaw) ?: return null

        return SplitUri(scheme, userInfo, host, port, parseQueryParams(query), fragment)
    }

    private fun parseHostPort(rawHostPort: String): Pair<String, Int?>? {
        val trimmed = rawHostPort.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val host = trimmed.substring(1, endBracket)
            val after = trimmed.substring(endBracket + 1)
            val port = if (after.startsWith(":")) after.substring(1).toIntOrNull() else null
            host to port
        } else {
            val colon = trimmed.lastIndexOf(':')
            if (colon > 0) {
                val host = trimmed.substring(0, colon)
                val port = trimmed.substring(colon + 1).toIntOrNull()
                host to port
            } else {
                trimmed to null
            }
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val key = urlDecode(pair.substring(0, eq))
                val value = urlDecode(pair.substring(eq + 1))
                result[key] = value
            }
        }
        return result
    }

    private fun splitCandidateLines(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun looksLikeClashYaml(text: String): Boolean =
        text.lines().any { it.trim() == "proxies:" }

    private fun looksLikeHappCrypt(text: String): Boolean {
        val low = text.trim().lowercase()
        if (low.startsWith("happ://crypt")) return true
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        return lines.isNotEmpty() && lines.all { it.lowercase().startsWith("happ://crypt") }
    }

    private fun looksLikeHtml(text: String): Boolean {
        val low = text.trimStart().lowercase()
        return low.startsWith("<!doctype html") || low.startsWith("<html") || low.startsWith("<head")
    }

    private fun parseXrayJson(jsonText: String): List<ParsedProxy> {
        val root = JsonParser.parseString(jsonText)
        val configObjects = mutableListOf<JsonObject>()
        when {
            root.isJsonObject -> configObjects.add(root.asJsonObject)
            root.isJsonArray -> {
                for (el in root.asJsonArray) {
                    if (el.isJsonObject) configObjects.add(el.asJsonObject)
                }
            }
            else -> return emptyList()
        }

        val result = mutableListOf<ParsedProxy>()
        for (cfg in configObjects) {
            val remarks = cfg.str("remarks")?.takeIf { it.isNotBlank() }
            val outbounds = cfg.arr("outbounds")
            if (outbounds != null) {
                for (el in outbounds) {
                    if (!el.isJsonObject) continue
                    parseXrayOutbound(el.asJsonObject, remarks)?.let { result.add(it) }
                }
            } else if (cfg.has("protocol")) {
                parseXrayOutbound(cfg, remarks)?.let { result.add(it) }
            }
        }
        return result
    }

    private fun parseXrayOutbound(ob: JsonObject, fallbackRemarks: String?): ParsedProxy? {
        val protocol = ob.str("protocol")?.lowercase()?.trim() ?: return null
        if (protocol in setOf("freedom", "blackhole", "dns", "direct", "reject", "loopback")) {
            return null
        }
        val tag = ob.str("tag")?.takeIf {
            it.isNotBlank() && !it.equals("proxy", true) && !it.equals("out", true)
        }
        val settings = ob.obj("settings") ?: return null
        val stream = ob.obj("streamSettings")

        val rawNetwork = stream?.str("network")?.lowercase()?.takeIf { it.isNotBlank() } ?: "tcp"
        val network = when (rawNetwork) {
            "splithttp" -> "xhttp"
            "raw" -> "tcp"
            else -> rawNetwork
        }
        val security = stream?.str("security")?.lowercase().orEmpty()
        val tlsObj = stream?.obj("tlsSettings")
        val realityObj = stream?.obj("realitySettings")
        val wsObj = stream?.obj("wsSettings")
        val grpcObj = stream?.obj("grpcSettings")
        val xhttpObj = stream?.obj("xhttpSettings") ?: stream?.obj("splithttpSettings")

        val sni = realityObj?.str("serverName")?.takeIf { it.isNotBlank() }
            ?: tlsObj?.str("serverName")?.takeIf { it.isNotBlank() }
        val fp = realityObj?.str("fingerprint")?.takeIf { it.isNotBlank() }
            ?: tlsObj?.str("fingerprint")?.takeIf { it.isNotBlank() }
            ?: "chrome"
        val alpn = tlsObj?.arr("alpn")?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString?.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
        val allowInsecure = tlsObj?.bool("allowInsecure") == true

        fun StringBuilder.appendStreamSettings(defaultTls: Boolean = false) {
            val enableTls = defaultTls || security == "tls" || security == "reality"
            if (enableTls) {
                appendLine("    tls: true")
                appendLine("    client-fingerprint: ${yamlStr(fp)}")
                if (!sni.isNullOrEmpty()) {
                    appendLine("    servername: ${yamlStr(sni)}")
                }
                if (alpn.isNotEmpty()) {
                    appendLine("    alpn:")
                    alpn.forEach { appendLine("      - ${yamlStr(it)}") }
                }
                if (allowInsecure) {
                    appendLine("    skip-cert-verify: true")
                }
            }
            if (security == "reality" && realityObj != null) {
                val pbk = realityObj.str("publicKey").orEmpty()
                val sid = realityObj.str("shortId").orEmpty()
                if (pbk.isNotEmpty()) {
                    appendLine("    reality-opts:")
                    appendLine("      public-key: ${yamlStr(pbk)}")
                    if (sid.isNotEmpty()) {
                        appendLine("      short-id: ${yamlStr(sid)}")
                    }
                }
            }
            if (network != "tcp") {
                appendLine("    network: $network")
                when (network) {
                    "ws" -> {
                        val path = wsObj?.str("path")?.takeIf { it.isNotBlank() } ?: "/"
                        val hostHeader = wsObj?.str("host")?.takeIf { it.isNotBlank() }
                            ?: wsObj?.obj("headers")?.str("Host")?.takeIf { it.isNotBlank() }
                        appendLine("    ws-opts:")
                        appendLine("      path: ${yamlStr(path)}")
                        if (hostHeader != null) {
                            appendLine("      headers:")
                            appendLine("        Host: ${yamlStr(hostHeader)}")
                        }
                    }
                    "grpc" -> {
                        val serviceName = grpcObj?.str("serviceName")?.takeIf { it.isNotBlank() }.orEmpty()
                        if (serviceName.isNotEmpty()) {
                            appendLine("    grpc-opts:")
                            appendLine("      grpc-service-name: ${yamlStr(serviceName)}")
                        }
                    }
                    "xhttp" -> {
                        val path = xhttpObj?.str("path")?.takeIf { it.isNotBlank() } ?: "/"
                        val host = xhttpObj?.str("host")?.takeIf { it.isNotBlank() }
                        val mode = xhttpObj?.str("mode")?.takeIf { it.isNotBlank() }
                        appendLine("    xhttp-opts:")
                        appendLine("      path: ${yamlStr(path)}")
                        if (host != null) appendLine("      host: ${yamlStr(host)}")
                        if (mode != null) appendLine("      mode: ${yamlStr(mode)}")
                    }
                }
            }
        }

        return when (protocol) {
            "vless" -> {
                val vnext = settings.arr("vnext")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
                val server = vnext.str("address")?.takeIf { it.isNotBlank() } ?: return null
                val port = vnext.int("port") ?: return null
                val user = vnext.arr("users")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
                val uuid = user.str("id")?.takeIf { it.isNotBlank() } ?: return null
                val flow = user.str("flow").orEmpty()
                val encryption = user.str("encryption")?.takeIf { it.isNotBlank() && !it.equals("none", true) }
                val name = sanitizeProxyName(fallbackRemarks ?: tag ?: "VLESS $server:$port")
                val yaml = buildString {
                    appendLine("  - name: ${yamlStr(name)}")
                    appendLine("    type: vless")
                    appendLine("    server: ${yamlStr(server)}")
                    appendLine("    port: $port")
                    appendLine("    uuid: ${yamlStr(uuid)}")
                    appendLine("    udp: true")
                    if (flow.isNotEmpty()) appendLine("    flow: ${yamlStr(flow)}")
                    if (encryption != null) appendLine("    encryption: ${yamlStr(encryption)}")
                    appendStreamSettings()
                }
                ParsedProxy(name, "VLESS", server, port, "xray-json://$server:$port", yaml)
            }
            "trojan" -> {
                val srv = settings.arr("servers")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
                val server = srv.str("address")?.takeIf { it.isNotBlank() } ?: return null
                val port = srv.int("port") ?: return null
                val password = srv.str("password")?.takeIf { it.isNotBlank() } ?: return null
                val name = sanitizeProxyName(fallbackRemarks ?: tag ?: "Trojan $server:$port")
                val yaml = buildString {
                    appendLine("  - name: ${yamlStr(name)}")
                    appendLine("    type: trojan")
                    appendLine("    server: ${yamlStr(server)}")
                    appendLine("    port: $port")
                    appendLine("    password: ${yamlStr(password)}")
                    appendLine("    udp: true")
                    appendStreamSettings(defaultTls = true)
                }
                ParsedProxy(name, "Trojan", server, port, "xray-json://$server:$port", yaml)
            }
            "shadowsocks" -> {
                val srv = settings.arr("servers")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: settings
                val server = srv.str("address")?.takeIf { it.isNotBlank() } ?: return null
                val port = srv.int("port") ?: return null
                val method = srv.str("method")?.takeIf { it.isNotBlank() } ?: return null
                val password = srv.str("password")?.takeIf { it.isNotBlank() } ?: return null
                val name = sanitizeProxyName(fallbackRemarks ?: tag ?: "SS $server:$port")
                val yaml = buildString {
                    appendLine("  - name: ${yamlStr(name)}")
                    appendLine("    type: ss")
                    appendLine("    server: ${yamlStr(server)}")
                    appendLine("    port: $port")
                    appendLine("    cipher: ${yamlStr(method)}")
                    appendLine("    password: ${yamlStr(password)}")
                    appendLine("    udp: true")
                }
                ParsedProxy(name, "SS", server, port, "xray-json://$server:$port", yaml)
            }
            "hysteria2", "hy2" -> {
                val srv = settings.arr("servers")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: settings
                val server = srv.str("address") ?: srv.str("server") ?: return null
                val port = srv.int("port") ?: return null
                val password = srv.str("password") ?: srv.str("auth") ?: return null
                val name = sanitizeProxyName(fallbackRemarks ?: tag ?: "HY2 $server:$port")
                val yaml = buildString {
                    appendLine("  - name: ${yamlStr(name)}")
                    appendLine("    type: hysteria2")
                    appendLine("    server: ${yamlStr(server)}")
                    appendLine("    port: $port")
                    appendLine("    password: ${yamlStr(password)}")
                    if (!sni.isNullOrEmpty()) appendLine("    sni: ${yamlStr(sni)}")
                    if (allowInsecure) appendLine("    skip-cert-verify: true")
                    val obfs = srv.str("obfs")
                    val obfsPass = srv.str("obfsPassword") ?: srv.str("obfs-password")
                    if (!obfs.isNullOrBlank()) {
                        appendLine("    obfs: ${yamlStr(obfs)}")
                        if (!obfsPass.isNullOrBlank()) appendLine("    obfs-password: ${yamlStr(obfsPass)}")
                    }
                }
                ParsedProxy(name, "HY2", server, port, "xray-json://$server:$port", yaml)
            }
            "tuic" -> {
                val srv = settings.arr("servers")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: settings
                val server = srv.str("address") ?: srv.str("server") ?: return null
                val port = srv.int("port") ?: return null
                val uuid = srv.str("uuid") ?: return null
                val password = srv.str("password").orEmpty()
                val cc = srv.str("congestionControl") ?: srv.str("congestion_control") ?: "bbr"
                val udpMode = srv.str("udpRelayMode") ?: srv.str("udp_relay_mode") ?: "native"
                val name = sanitizeProxyName(fallbackRemarks ?: tag ?: "TUIC $server:$port")
                val yaml = buildString {
                    appendLine("  - name: ${yamlStr(name)}")
                    appendLine("    type: tuic")
                    appendLine("    server: ${yamlStr(server)}")
                    appendLine("    port: $port")
                    appendLine("    uuid: ${yamlStr(uuid)}")
                    if (password.isNotEmpty()) appendLine("    password: ${yamlStr(password)}")
                    appendLine("    congestion-controller: ${yamlStr(cc)}")
                    appendLine("    udp-relay-mode: ${yamlStr(udpMode)}")
                    if (!sni.isNullOrEmpty()) appendLine("    sni: ${yamlStr(sni)}")
                    if (alpn.isNotEmpty()) {
                        appendLine("    alpn:")
                        alpn.forEach { appendLine("      - ${yamlStr(it)}") }
                    }
                    if (allowInsecure) appendLine("    skip-cert-verify: true")
                }
                ParsedProxy(name, "TUIC", server, port, "xray-json://$server:$port", yaml)
            }
            else -> null
        }
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() }

    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun tryDecodeBase64(input: String): String? {
        val compact = input.replace("\\s".toRegex(), "")
        if (compact.isEmpty() || "://" in compact) return null
        val padded = when (compact.length % 4) {
            2 -> "$compact=="
            3 -> "$compact="
            else -> compact
        }
        val normalized = padded.replace('-', '+').replace('_', '/')
        return runCatching {
            val bytes = Base64.decode(normalized, Base64.DEFAULT)
            String(bytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun isLikelyBase64MethodPass(s: String): Boolean {
        val decoded = tryDecodeBase64(s) ?: return false
        return ':' in decoded && decoded.none { it.code < 32 || it.code == 127 }
    }

    private fun splitCommaList(value: String?): List<String> =
        value?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun isTruthy(value: String?): Boolean {
        val v = value?.trim()?.lowercase() ?: return false
        return v == "1" || v == "true" || v == "yes"
    }

    private fun urlDecode(value: String): String = runCatching {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    }.getOrElse { value }

    private fun unquoteYaml(value: String): String {
        val v = value.trim()
        return when {
            v.length >= 2 && v.startsWith("\"") && v.endsWith("\"") ->
                v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            v.length >= 2 && v.startsWith("'") && v.endsWith("'") ->
                v.substring(1, v.length - 1).replace("''", "'")
            else -> v
        }
    }

    private fun yamlStr(value: String): String = WgToMihomoConverter.yamlQuote(value)
}
