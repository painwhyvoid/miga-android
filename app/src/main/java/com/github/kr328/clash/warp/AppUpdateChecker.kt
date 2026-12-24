package com.github.kr328.clash.warp

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Checks for new MIGA releases via GitHub Releases API (`painwhyvoid/miga`),
 * compares SemVer/prerelease versions, selects the matching device ABI APK,
 * and presents a Liquid Glass update dialog.
 */
object AppUpdateChecker {

    const val REPO_URL = "https://github.com/painwhyvoid/miga"
    private const val RELEASES_LATEST_API = "https://api.github.com/repos/painwhyvoid/miga/releases/latest"
    private const val RELEASES_LIST_API = "https://api.github.com/repos/painwhyvoid/miga/releases?per_page=3"
    private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours

    data class UpdateInfo(
        val latestVersion: String,
        val tagName: String,
        val title: String,
        val changelog: String,
        val downloadUrl: String,
        val releasePageUrl: String,
        val matchedAbi: String?,
        val assetName: String?,
    )

    sealed class CheckResult {
        data class UpdateAvailable(val info: UpdateInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Skipped(val reason: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    fun currentVersionName(): String = normalizeVersion(BuildConfig.VERSION_NAME)

    suspend fun checkForUpdate(
        context: Context,
        force: Boolean = false,
    ): CheckResult = withContext(Dispatchers.IO) {
        val store = WarpPreferencesStore(context)
        val state = runCatching { store.getState() }.getOrDefault(WarpAppState())
        val current = currentVersionName()

        if (!force) {
            val elapsed = System.currentTimeMillis() - state.lastUpdateCheckMs
            if (state.lastUpdateCheckMs > 0L && elapsed < CHECK_INTERVAL_MS) {
                return@withContext CheckResult.Skipped("recent_check")
            }
        }

        try {
            val releaseObj = fetchLatestReleaseJson(current)
                ?: return@withContext CheckResult.UpToDate(current)

            store.saveLastUpdateCheckMs(System.currentTimeMillis())

            val tagName = releaseObj.get("tag_name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            if (tagName.isEmpty()) {
                return@withContext CheckResult.UpToDate(current)
            }
            val latestVer = normalizeVersion(tagName)
            val isNewer = isNewerVersion(latestVer, current)
            AppLogger.system("Проверка обновлений GitHub: текущая=$current, последняя=$latestVer (isNewer=$isNewer)")

            if (!isNewer) {
                return@withContext CheckResult.UpToDate(current)
            }
            if (!force && state.dismissedUpdateVersion.equals(latestVer, ignoreCase = true)) {
                return@withContext CheckResult.Skipped("dismissed_$latestVer")
            }

            val htmlUrl = releaseObj.get("html_url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "$REPO_URL/releases"
            val title = releaseObj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "MIGA $latestVer"
            val body = releaseObj.get("body")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()

            val primaryAbi = Build.SUPPORTED_ABIS?.firstOrNull()?.trim().orEmpty()
            val (assetName, assetUrl) = selectBestApkAsset(releaseObj, primaryAbi)

            CheckResult.UpdateAvailable(
                UpdateInfo(
                    latestVersion = latestVer,
                    tagName = tagName,
                    title = title,
                    changelog = body.ifBlank { "Доступна новая версия MIGA $latestVer." },
                    downloadUrl = assetUrl ?: htmlUrl,
                    releasePageUrl = htmlUrl,
                    matchedAbi = primaryAbi.ifBlank { null },
                    assetName = assetName,
                )
            )
        } catch (e: Exception) {
            AppLogger.system("Ошибка проверки обновлений GitHub: ${e.message}")
            CheckResult.Error(e.message ?: "Ошибка сети")
        }
    }

    fun showUpdateDialog(
        context: Context,
        info: UpdateInfo,
        onLater: () -> Unit,
    ) {
        val d = context.resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).toInt(), pad, (6 * d).toInt())
        }

        val subtitle = TextView(context).apply {
            val abiInfo = buildString {
                append("Текущая: ${currentVersionName()} → Новая: ${info.latestVersion}")
                if (!info.assetName.isNullOrBlank()) {
                    append("\nФайл: ${info.assetName}")
                } else if (!info.matchedAbi.isNullOrBlank()) {
                    append("\nАрхитектура: ${info.matchedAbi}")
                }
            }
            text = abiInfo
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val notes = TextView(context).apply {
            text = info.changelog
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(0f, 1.15f)
        }
        container.addView(subtitle)
        container.addView(notes)

        val scroll = ScrollView(context).apply { addView(container) }

        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Доступно обновление: ${info.title}")
            .setView(scroll)
            .setPositiveButton("Скачать APK") { _, _ ->
                AppLogger.ui("Обновление: нажата кнопка «Скачать APK» (${info.downloadUrl})")
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)))
                }.onFailure {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releasePageUrl)))
                    }
                }
            }
            .setNegativeButton("Позже") { _, _ ->
                AppLogger.ui("Обновление ${info.latestVersion} отложено пользователем")
                onLater()
            }
            .show()
    }

    private fun fetchLatestReleaseJson(currentVersion: String): JsonObject? {
        val latest = httpGetJson(RELEASES_LATEST_API, currentVersion)
        if (latest != null && latest.isJsonObject) {
            return latest.asJsonObject
        }
        // Fallback if repository currently has only prereleases (GitHub /releases/latest returns 404)
        val list = httpGetJson(RELEASES_LIST_API, currentVersion)
        if (list != null && list.isJsonArray) {
            for (el in list.asJsonArray) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val isDraft = obj.get("draft")?.takeIf { !it.isJsonNull }?.asBoolean == true
                if (!isDraft) return obj
            }
        }
        return null
    }

    private fun httpGetJson(urlStr: String, currentVersion: String) = run {
        val conn = (URL(urlStr).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MIGA-Android/$currentVersion")
            setRequestProperty("Connection", "close")
        }
        try {
            val code = conn.responseCode
            if (code == 404) {
                null
            } else if (code in 200..299) {
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                JsonParser.parseString(body)
            } else {
                error("GitHub API HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun selectBestApkAsset(release: JsonObject, primaryAbi: String): Pair<String?, String?> {
        val assets = release.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null to null
        val apkAssets = assets.mapNotNull { el ->
            val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString ?: return@mapNotNull null
            val url = obj.get("browser_download_url")?.takeIf { !it.isJsonNull }?.asString ?: return@mapNotNull null
            if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
            name to url
        }
        if (apkAssets.isEmpty()) return null to null

        if (primaryAbi.isNotBlank()) {
            apkAssets.firstOrNull { it.first.contains(primaryAbi, ignoreCase = true) }?.let { return it }
        }
        apkAssets.firstOrNull { it.first.contains("universal", ignoreCase = true) }?.let { return it }
        return apkAssets.first()
    }

    fun normalizeVersion(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .replace(Regex("\\.(debug|meta|alpha)$", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    fun isNewerVersion(remoteRaw: String, currentRaw: String): Boolean {
        val r = parseSemVer(normalizeVersion(remoteRaw))
        val c = parseSemVer(normalizeVersion(currentRaw))
        val maxLen = maxOf(r.numbers.size, c.numbers.size)
        for (i in 0 until maxLen) {
            val rv = r.numbers.getOrElse(i) { 0 }
            val cv = c.numbers.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        // Same numeric version: release (null prerelease) > prerelease
        if (r.prerelease == null && c.prerelease != null) return true
        if (r.prerelease != null && c.prerelease == null) return false
        if (r.prerelease == null && c.prerelease == null) return false
        return comparePrerelease(r.prerelease!!, c.prerelease!!) > 0
    }

    private data class SemVer(val numbers: List<Int>, val prerelease: String?)

    private fun parseSemVer(v: String): SemVer {
        val dashIdx = v.indexOf('-')
        val corePart = if (dashIdx >= 0) v.substring(0, dashIdx) else v
        val prePart = if (dashIdx >= 0) v.substring(dashIdx + 1).trim().lowercase().takeIf { it.isNotEmpty() } else null
        val nums = corePart.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return SemVer(nums, prePart)
    }

    private fun comparePrerelease(a: String, b: String): Int {
        fun rank(s: String): Int = when {
            s.startsWith("alpha") -> 1
            s.startsWith("beta") -> 2
            s.startsWith("rc") -> 3
            else -> 0
        }
        val ra = rank(a)
        val rb = rank(b)
        if (ra != rb) return ra.compareTo(rb)
        val numA = Regex("(\\d+)").find(a)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val numB = Regex("(\\d+)").find(b)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (numA != numB) return numA.compareTo(numB)
        return a.compareTo(b)
    }
}
