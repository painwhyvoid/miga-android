package com.github.kr328.clash.warp

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * Cascading device-spoofing presets (Platform -> Model) and JSON profile
 * export/import for transferring a Happ subscription slot between devices.
 */
object DeviceSpoofCatalog {

    data class DevicePreset(
        val modelValue: String,
        val displayLabel: String,
    )

    val platforms: List<String> = listOf("Android", "iOS", "Windows")

    fun defaultOsVersion(platform: String): String = when (platform) {
        "iOS" -> "18.3"
        "Windows" -> "11"
        else -> "15"
    }

    fun defaultUserAgent(platform: String): String = when (platform) {
        "iOS" -> "Happ/4.8.17 (iOS)"
        "Windows" -> "Happ/4.8.17 (Windows)"
        else -> "Happ/4.8.17"
    }

    fun modelsForPlatform(platform: String): List<DevicePreset> = when (platform) {
        "iOS" -> listOf(
            DevicePreset("iPhone 16 Pro Max", "iPhone 16 Pro Max"),
            DevicePreset("iPhone 16 Pro", "iPhone 16 Pro"),
            DevicePreset("iPhone 15 Pro", "iPhone 15 Pro"),
            DevicePreset("iPhone 15", "iPhone 15"),
            DevicePreset("iPhone 14 Pro", "iPhone 14 Pro"),
            DevicePreset("iPhone 13", "iPhone 13"),
            DevicePreset("iPad Pro (M4)", "iPad Pro (M4)"),
        )
        "Windows" -> listOf(
            DevicePreset("Windows 11 Desktop", "Windows 11 Desktop"),
            DevicePreset("Windows 11 Laptop", "Windows 11 Laptop"),
            DevicePreset("Windows 10 PC", "Windows 10 PC"),
        )
        else -> listOf(
            DevicePreset("SM-S928B", "Samsung Galaxy S24 Ultra (SM-S928B)"),
            DevicePreset("SM-A546B", "Samsung Galaxy A54 (SM-A546B)"),
            DevicePreset("SM-S911B", "Samsung Galaxy S23 (SM-S911B)"),
            DevicePreset("23127PN0CG", "Xiaomi 14 (23127PN0CG)"),
            DevicePreset("2312DRAABG", "Redmi Note 13 Pro (2312DRAABG)"),
            DevicePreset("2311DRK48G", "POCO X6 Pro (2311DRK48G)"),
            DevicePreset("TECNO LH7n", "Tecno Pova 5 (TECNO LH7n)"),
            DevicePreset("TECNO CK7n", "Tecno Camon 20 (TECNO CK7n)"),
            DevicePreset("Pixel 8 Pro", "Google Pixel 8 Pro"),
            DevicePreset("Pixel 7", "Google Pixel 7"),
        )
    }

    data class ExportedSubscriptionSlot(
        val format: String = "miga-subscription-profile-v1",
        val url: String = "",
        val sub_user_agent: String = "Happ/4.8.17",
        val sub_hwid: String = "",
        val sub_device_os: String = "Android",
        val sub_ver_os: String = "15",
        val sub_device_model: String = "SM-S928B",
    )

    private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun exportToJson(slot: ExportedSubscriptionSlot): String = prettyGson.toJson(slot)

    fun importFromJson(json: String): ExportedSubscriptionSlot {
        val parsed = prettyGson.fromJson(json, ExportedSubscriptionSlot::class.java)
            ?: error("Пустой JSON-профиль")
        require(parsed.sub_hwid.isNotBlank() || parsed.url.isNotBlank()) {
            "В JSON не найдены поля sub_hwid или url"
        }
        return parsed
    }
}
