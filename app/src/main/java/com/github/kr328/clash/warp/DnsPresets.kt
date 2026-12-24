package com.github.kr328.clash.warp

object DnsPresets {

    data class Preset(
        val id: String,
        val label: String,
        val urls: List<String>,
    )

    val vpnPresets: List<Preset> = listOf(
        Preset("cloudflare", "Cloudflare (1.1.1.1)", listOf("https://1.1.1.1/dns-query")),
        Preset("google", "Google (dns.google)", listOf("https://dns.google/dns-query")),
        Preset("quad9", "Quad9 (9.9.9.9)", listOf("https://dns.quad9.net/dns-query")),
        Preset("adguard", "AdGuard DNS", listOf("https://dns.adguard-dns.com/dns-query")),
        Preset("custom", "Свой URL", emptyList()),
    )

    val directPresets: List<Preset> = listOf(
        Preset("quad9", "Quad9 (без цензуры)", listOf("https://dns.quad9.net/dns-query")),
        Preset("adguard_unfiltered", "AdGuard Unfiltered", listOf("https://unfiltered.adguard-dns.com/dns-query")),
        Preset("yandex", "Яндекс DNS", listOf("https://common.dot.dns.yandex.net/dns-query")),
        Preset("custom", "Свой URL", emptyList()),
    )

    fun resolveVpnDoh(presetId: String, customUrl: String): List<String> {
        if (presetId == "custom") {
            val clean = customUrl.trim()
            if (clean.startsWith("https://", true) || clean.startsWith("tls://", true)) {
                return listOf(clean)
            }
        }
        return vpnPresets.firstOrNull { it.id == presetId }?.urls?.takeIf { it.isNotEmpty() }
            ?: listOf("https://1.1.1.1/dns-query")
    }

    fun resolveDirectDoh(presetId: String, customUrl: String): List<String> {
        if (presetId == "custom") {
            val clean = customUrl.trim()
            if (clean.startsWith("https://", true) || clean.startsWith("tls://", true)) {
                return listOf(clean)
            }
        }
        return directPresets.firstOrNull { it.id == presetId }?.urls?.takeIf { it.isNotEmpty() }
            ?: listOf("https://dns.quad9.net/dns-query")
    }

    fun vpnPresetLabel(presetId: String): String =
        vpnPresets.firstOrNull { it.id == presetId }?.label ?: "Cloudflare (1.1.1.1)"

    fun directPresetLabel(presetId: String): String =
        directPresets.firstOrNull { it.id == presetId }?.label ?: "Quad9 (без цензуры)"

    /**
     * Parses lines of "IP domain [domain2 ...]" into `(domain, ip)` pairs for Mihomo `hosts:`.
     */
    fun parseCustomHosts(raw: String): List<Pair<String, String>> {
        val result = linkedMapOf<String, String>()
        for (line in raw.lineSequence()) {
            val clean = line.substringBefore('#').trim()
            if (clean.isEmpty()) continue
            val parts = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.size < 2) continue
            val ip = parts[0]
            if (!ip.contains('.') && !ip.contains(':')) continue
            for (i in 1 until parts.size) {
                val domain = parts[i].lowercase().trim()
                if (domain.isNotEmpty()) {
                    result[domain] = ip
                }
            }
        }
        return result.entries.map { it.key to it.value }
    }
}
