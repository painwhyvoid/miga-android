package com.github.kr328.clash.warp

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * Full settings backup & restore in a single JSON file (SAF).
 */
object MigaBackupManager {

    data class BackupPayload(
        val format: String = "miga-backup-v1",
        val exportedAtMs: Long = System.currentTimeMillis(),
        val subscriptions: List<SubscriptionProfile> = emptyList(),
        val uriProfiles: List<ImportedUriProfile> = emptyList(),
        val serviceSelections: Map<String, String> = emptyMap(),
        val byedpiCustomDomains: List<String> = emptyList(),
        val vpnCustomDomains: List<String> = emptyList(),
        val byedpiStrategyCmd: String = "-o1 -a1 -r-5+se",
        val useDohDns: Boolean = true,
        val vpnDohPreset: String = "cloudflare",
        val vpnDohCustomUrl: String = "",
        val directDohPreset: String = "quad9",
        val directDohCustomUrl: String = "",
        val enableIpv6: Boolean = false,
        val pingTestUrl: String = WarpAppState.DEFAULT_PING_TEST_URL,
        val adBlockEnabled: Boolean = false,
        val adBlockLists: Set<String> = setOf("adguard"),
        val customHostsText: String = "",
        val loggingEnabled: Boolean = false,
        val tgProxyEnabled: Boolean = false,
        val useHappHeaders: Boolean = true,
        val subUserAgent: String = "Happ/4.8.17",
        val subDeviceOs: String = "Android",
        val subVerOs: String = "15",
        val subDeviceModel: String = "SM-S928B",
        val bypassedApps: Set<String> = emptySet(),
        val appThemeMode: String = WarpAppState.THEME_DARK,
    )

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun exportToJson(state: WarpAppState): String {
        val payload = BackupPayload(
            subscriptions = state.subscriptions,
            uriProfiles = state.uriProfiles,
            serviceSelections = state.serviceSelections,
            byedpiCustomDomains = state.byedpiCustomDomains,
            vpnCustomDomains = state.vpnCustomDomains,
            byedpiStrategyCmd = state.byedpiStrategyCmd,
            useDohDns = state.useDohDns,
            vpnDohPreset = state.vpnDohPreset,
            vpnDohCustomUrl = state.vpnDohCustomUrl,
            directDohPreset = state.directDohPreset,
            directDohCustomUrl = state.directDohCustomUrl,
            enableIpv6 = state.enableIpv6,
            pingTestUrl = state.pingTestUrl,
            adBlockEnabled = state.adBlockEnabled,
            adBlockLists = state.adBlockLists,
            customHostsText = state.customHostsText,
            loggingEnabled = state.loggingEnabled,
            tgProxyEnabled = state.tgProxyEnabled,
            useHappHeaders = state.useHappHeaders,
            subUserAgent = state.subUserAgent,
            subDeviceOs = state.subDeviceOs,
            subVerOs = state.subVerOs,
            subDeviceModel = state.subDeviceModel,
            bypassedApps = state.bypassedApps,
            appThemeMode = state.appThemeMode,
        )
        return gson.toJson(payload)
    }

    fun parseFromJson(json: String): BackupPayload {
        val parsed = gson.fromJson(json, BackupPayload::class.java)
            ?: error("Пустой файл бэкапа")
        require(parsed.format.startsWith("miga-backup")) {
            "Неизвестный формат бэкапа: ${parsed.format}"
        }
        return parsed
    }
}
