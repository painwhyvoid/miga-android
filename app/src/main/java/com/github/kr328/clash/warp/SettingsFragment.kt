package com.github.kr328.clash.warp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.R
import com.github.kr328.clash.RestartReceiver
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.warp.ui.AppleGlassPhysics
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private lateinit var store: WarpPreferencesStore
    private lateinit var serviceStore: ServiceStore
    private var currentState: WarpAppState = WarpAppState()

    private lateinit var txtAppVersionBadge: TextView
    private lateinit var txtCatNetworkSummary: TextView
    private lateinit var txtCatDohSummary: TextView
    private lateinit var txtCatAdBlockSummary: TextView
    private lateinit var txtTgProxyStatus: TextView
    private lateinit var switchTgProxy: MaterialSwitch
    private lateinit var txtCatSplitSummary: TextView
    private lateinit var txtCatRulesSummary: TextView
    private lateinit var txtCatDeviceSummary: TextView
    private lateinit var txtCatAppearanceSummary: TextView
    private lateinit var txtLoggingStatus: TextView
    private lateinit var switchLoggingEnabled: MaterialSwitch

    private var pendingSlotExportJson: String? = null
    private var pendingBackupJson: String? = null
    private var isUpdatingSwitches = false

    private val exportLogsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val content = AppLogger.readAllText()
                    requireContext().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
            }
            if (res.isSuccess) {
                AppLogger.system("Журнал работы экспортирован в файл")
                showMsg("Логи успешно экспортированы")
            } else {
                showErr("Ошибка экспорта логов: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private val exportSlotLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingSlotExportJson ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    requireContext().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл")
                }
            }
            if (res.isSuccess) {
                showMsg("Профиль подписки экспортирован в JSON")
            } else {
                showErr("Ошибка экспорта профиля: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private val importSlotLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val text = requireContext().contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: error("Не удалось прочитать файл")
                    DeviceSpoofCatalog.importFromJson(text)
                }
            }
            if (res.isFailure) {
                showErr("Ошибка импорта JSON: ${res.exceptionOrNull()?.message}")
                return@launch
            }
            val slot = res.getOrThrow()
            store.saveDeviceSpoofProfile(
                userAgent = slot.sub_user_agent,
                hwid = slot.sub_hwid,
                deviceOs = slot.sub_device_os,
                verOs = slot.sub_ver_os,
                deviceModel = slot.sub_device_model,
                source = "ImportJson",
            )
            store.saveUseHappHeaders(true, "ImportJson")
            showMsg("Профиль устройства импортирован (${slot.sub_device_os} / ${slot.sub_device_model})")

            if (slot.url.isNotBlank()) {
                showMsg("Загрузка подписки из импортированного профиля...")
                val subRes = SubscriptionManager.fetchSubscription(requireContext(), slot.url)
                if (subRes.isSuccess) {
                    val sub = subRes.getOrThrow()
                    store.addOrUpdateSubscription(sub)
                    val updated = store.getState()
                    runCatching {
                        WarpProfileSync.syncProfile(requireContext(), updated)
                    }
                    showMsg("Подписка «${sub.title}» (${sub.nodes.size} серв.) добавлена")
                } else {
                    showErr("Профиль сохранён, но подписка не загрузилась: ${subRes.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingBackupJson ?: return@registerForActivityResult
        pendingBackupJson = null
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    requireContext().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
            }
            if (res.isSuccess) showMsg("Бэкап настроек сохранён")
            else showErr("Ошибка сохранения бэкапа: ${res.exceptionOrNull()?.message}")
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val text = requireContext().contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: error("Не удалось прочитать файл")
                    MigaBackupManager.parseFromJson(text)
                }
            }
            if (res.isFailure) {
                showErr("Ошибка чтения бэкапа: ${res.exceptionOrNull()?.message}")
                return@launch
            }
            val backup = res.getOrThrow()
            store.restoreBackup(backup)
            WarpMainActivity.applyThemeMode(backup.appThemeMode)
            if (backup.tgProxyEnabled) LocalTgProxyServer.start() else LocalTgProxyServer.stop()
            val updated = store.getState()
            runCatching { WarpProfileSync.syncProfile(requireContext(), updated) }
            showMsg("Настройки восстановлены из бэкапа (подписок: ${backup.subscriptions.size})")
        }
    }

    data class AppToggleItem(
        val packageName: String,
        val label: String,
        val icon: Drawable,
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        store = WarpPreferencesStore(ctx)
        serviceStore = ServiceStore(ctx)

        txtAppVersionBadge = view.findViewById(R.id.txtAppVersionBadge)
        txtCatNetworkSummary = view.findViewById(R.id.txtCatNetworkSummary)
        txtCatDohSummary = view.findViewById(R.id.txtCatDohSummary)
        txtCatAdBlockSummary = view.findViewById(R.id.txtCatAdBlockSummary)
        txtTgProxyStatus = view.findViewById(R.id.txtTgProxyStatus)
        switchTgProxy = view.findViewById(R.id.switchTgProxy)
        txtCatSplitSummary = view.findViewById(R.id.txtCatSplitSummary)
        txtCatRulesSummary = view.findViewById(R.id.txtCatRulesSummary)
        txtCatDeviceSummary = view.findViewById(R.id.txtCatDeviceSummary)
        txtCatAppearanceSummary = view.findViewById(R.id.txtCatAppearanceSummary)
        txtLoggingStatus = view.findViewById(R.id.txtLoggingStatus)
        switchLoggingEnabled = view.findViewById(R.id.switchLoggingEnabled)

        txtAppVersionBadge.text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_COMMIT_SHA})"

        // Header buttons: Check Updates + GitHub
        val btnCheckUpdates: MaterialButton = view.findViewById(R.id.btnCheckUpdates)
        btnCheckUpdates.setOnClickListener {
            AppLogger.ui("Настройки: нажата кнопка «Проверить обновления»")
            btnCheckUpdates.isEnabled = false
            btnCheckUpdates.text = "Проверка..."
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                try {
                    when (val result = AppUpdateChecker.checkForUpdate(ctx, force = true)) {
                        is AppUpdateChecker.CheckResult.UpdateAvailable -> {
                            AppUpdateChecker.showUpdateDialog(ctx, result.info) {
                                viewLifecycleOwner.lifecycleScope.launch {
                                    store.saveDismissedUpdateVersion(result.info.latestVersion)
                                }
                            }
                        }
                        is AppUpdateChecker.CheckResult.UpToDate -> {
                            showMsg("Установлена последняя версия (v${result.currentVersion})")
                        }
                        is AppUpdateChecker.CheckResult.Error -> {
                            showErr("Ошибка проверки обновлений: ${result.message}")
                        }
                        is AppUpdateChecker.CheckResult.Skipped -> {
                            showMsg("Проверка обновлений пропущена")
                        }
                    }
                } finally {
                    btnCheckUpdates.isEnabled = true
                    btnCheckUpdates.text = "Проверить обновления"
                }
            }
        }

        view.findViewById<MaterialButton>(R.id.btnOpenGithub).setOnClickListener {
            AppLogger.ui("Настройки: открытие GitHub ${AppUpdateChecker.REPO_URL}")
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdateChecker.REPO_URL)))
            }.onFailure {
                showErr("Не удалось открыть браузер: ${it.message}")
            }
        }

        // Category cards with Apple Buttons spring physics
        val cardNetwork: View = view.findViewById(R.id.cardCatNetwork)
        val cardDoh: View = view.findViewById(R.id.cardCatDoh)
        val cardAdBlockHosts: View = view.findViewById(R.id.cardCatAdBlockHosts)
        val btnOpenTgProxy: MaterialButton = view.findViewById(R.id.btnOpenTgProxy)
        val cardSplit: View = view.findViewById(R.id.cardCatSplitTunnel)
        val cardRules: View = view.findViewById(R.id.cardCatRoutingRules)
        val cardDevice: View = view.findViewById(R.id.cardCatDeviceSpoof)
        val cardAppearance: View = view.findViewById(R.id.cardCatAppearance)
        val btnSaveBackup: MaterialButton = view.findViewById(R.id.btnSaveBackup)
        val btnRestoreBackup: MaterialButton = view.findViewById(R.id.btnRestoreBackup)
        val btnOpenLogs: MaterialButton = view.findViewById(R.id.btnOpenLogs)
        val btnExportLogs: MaterialButton = view.findViewById(R.id.btnExportLogs)

        listOf(
            btnCheckUpdates,
            view.findViewById<View>(R.id.btnOpenGithub),
            cardNetwork,
            cardDoh,
            cardAdBlockHosts,
            btnOpenTgProxy,
            cardSplit,
            cardRules,
            cardDevice,
            cardAppearance,
            btnSaveBackup,
            btnRestoreBackup,
            btnOpenLogs,
            btnExportLogs,
        ).forEach { AppleGlassPhysics.attach(it, growDp = 3.5f, leanDp = 4f) }

        cardNetwork.setOnClickListener {
            AppLogger.ui("Настройки: открыта категория «Сеть и туннель»")
            showNetworkDialog()
        }
        cardDoh.setOnClickListener {
            showDohDialog()
        }
        cardAdBlockHosts.setOnClickListener {
            showAdBlockHostsDialog()
        }

        switchTgProxy.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                if (isChecked) {
                    val started = LocalTgProxyServer.start()
                    if (started.isSuccess) {
                        store.saveTgProxyEnabled(true, "Settings")
                        showMsg("TG SOCKS5 Proxy запущен (127.0.0.1:10808)")
                    } else {
                        isUpdatingSwitches = true
                        switchTgProxy.isChecked = false
                        isUpdatingSwitches = false
                        showErr("Ошибка запуска TG Proxy: ${started.exceptionOrNull()?.message}")
                    }
                } else {
                    LocalTgProxyServer.stop()
                    store.saveTgProxyEnabled(false, "Settings")
                    showMsg("TG SOCKS5 Proxy остановлен")
                }
            }
        }

        btnOpenTgProxy.setOnClickListener {
            if (!LocalTgProxyServer.isRunning()) {
                LocalTgProxyServer.start()
                viewLifecycleOwner.lifecycleScope.launch { store.saveTgProxyEnabled(true, "OpenTg") }
            }
            LocalTgProxyServer.openInTelegram(ctx).onFailure {
                showErr("Telegram не установлен или не поддерживает tg://socks")
            }
        }

        btnSaveBackup.setOnClickListener {
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            pendingBackupJson = MigaBackupManager.exportToJson(currentState)
            exportBackupLauncher.launch("miga_backup_$stamp.json")
        }

        btnRestoreBackup.setOnClickListener {
            importBackupLauncher.launch(arrayOf("application/json", "*/*"))
        }

        switchLoggingEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                store.saveLoggingEnabled(isChecked, "Settings")
                val level = if (isChecked) "info" else "silent"
                if (Remote.broadcasts.clashRunning) {
                    val patchRes = MihomoApiClient.patchLogLevel(level)
                    if (isChecked) AppLogger.attachCoreLogObserver()
                    if (patchRes.isSuccess) {
                        showMsg("Логирование: ${if (isChecked) "вкл (info)" else "выкл (silent)"} — применено на лету")
                    } else {
                        showMsg("Логирование: ${if (isChecked) "вкл" else "выкл"}")
                    }
                } else {
                    showMsg("Логирование: ${if (isChecked) "вкл (info)" else "выкл (silent)"}")
                }
            }
        }
        cardSplit.setOnClickListener {
            AppLogger.ui("Настройки: открыта категория «Приложения без VPN»")
            showSplitTunnelDialog()
        }
        cardRules.setOnClickListener {
            AppLogger.ui("Настройки: открыта категория «Маршрутизация и базы»")
            showRoutingRulesDialog()
        }
        cardDevice.setOnClickListener {
            AppLogger.ui("Настройки: открыта категория «Подписки и устройство»")
            showDeviceSpoofDialog()
        }
        cardAppearance.setOnClickListener {
            AppLogger.ui("Настройки: открыта категория «Внешний вид»")
            showAppearanceDialog()
        }

        // Logs buttons
        btnOpenLogs.setOnClickListener {
            AppLogger.ui("Настройки: нажата кнопка «Открыть логи»")
            showLogsDialog()
        }
        btnExportLogs.setOnClickListener {
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            AppLogger.ui("Настройки: экспорт логов (.txt) miga_log_$stamp.txt")
            exportLogsLauncher.launch("miga_log_$stamp.txt")
        }

        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            store.stateFlow.collectLatest { state ->
                currentState = state
                isUpdatingSwitches = true
                switchTgProxy.isChecked = state.tgProxyEnabled
                switchLoggingEnabled.isChecked = state.loggingEnabled
                isUpdatingSwitches = false

                val ipv6Label = if (!state.enableIpv6) "IPv6 откл." else "IPv6 вкл."
                val dnsLabel = if (state.useDohDns) "DoH DNS" else "Системный DNS"
                txtCatNetworkSummary.text = "$ipv6Label • $dnsLabel"
                txtCatDohSummary.text =
                    "VPN: ${DnsPresets.vpnPresetLabel(state.vpnDohPreset)} • Direct: ${DnsPresets.directPresetLabel(state.directDohPreset)}"
                val hostsCount = DnsPresets.parseCustomHosts(state.customHostsText).size
                val adLabel = if (state.adBlockEnabled) "AdBlock вкл (${state.adBlockLists.joinToString("+")})" else "AdBlock выкл"
                txtCatAdBlockSummary.text = "$adLabel • Hosts: $hostsCount"
                txtTgProxyStatus.text = if (state.tgProxyEnabled) {
                    "127.0.0.1:10808 • Активен"
                } else {
                    "127.0.0.1:10808 • Выключен"
                }
                txtCatSplitSummary.text = "Исключено приложений: ${state.bypassedApps.size} • Автовыбор РФ"
                txtCatRulesSummary.text = "roscomvpn-geosite (${state.ruleProviderUrls.size} баз) • кэш 24 ч"
                txtCatDeviceSummary.text = "${state.subDeviceOs} ${state.subVerOs} • ${state.subDeviceModel}"
                txtCatAppearanceSummary.text = when (state.appThemeMode) {
                    WarpAppState.THEME_LIGHT -> "Тема: Светлая (Apple Light)"
                    WarpAppState.THEME_SYSTEM -> "Тема: Системная"
                    else -> "Тема: Тёмная (Apple Dark)"
                }
                txtLoggingStatus.text = if (state.loggingEnabled) {
                    "Вкл (log-level: info — запись в буфер и файл)"
                } else {
                    "Выкл (log-level: silent — экономия батареи)"
                }
            }
        }
    }

    private fun showDohDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val state = currentState

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
        }

        fun label(t: String) = TextView(ctx).apply {
            text = t
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
        }

        val vpnSpinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, DnsPresets.vpnPresets.map { it.label })
            setSelection(DnsPresets.vpnPresets.indexOfFirst { it.id == state.vpnDohPreset }.coerceAtLeast(0))
        }
        val editVpnCustom = EditText(ctx).apply {
            hint = "https://dns.example.com/dns-query"
            setText(state.vpnDohCustomUrl)
            textSize = 13f
        }

        val directSpinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, DnsPresets.directPresets.map { it.label })
            setSelection(DnsPresets.directPresets.indexOfFirst { it.id == state.directDohPreset }.coerceAtLeast(0))
        }
        val editDirectCustom = EditText(ctx).apply {
            hint = "https://dns.quad9.net/dns-query"
            setText(state.directDohCustomUrl)
            textSize = 13f
        }

        root.addView(label("VPN DoH (зарубежные домены):"))
        root.addView(vpnSpinner)
        root.addView(label("Свой URL для VPN DoH (если выбран «Свой URL»):"))
        root.addView(editVpnCustom)
        root.addView(label("Direct DoH (резолв серверов без цензуры):"))
        root.addView(directSpinner)
        root.addView(label("Свой URL для Direct DoH (если выбран «Свой URL»):"))
        root.addView(editDirectCustom)

        MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("DNS over HTTPS (DoH)")
            .setView(ScrollView(ctx).apply { addView(root) })
            .setPositiveButton("Сохранить") { _, _ ->
                val vpnPreset = DnsPresets.vpnPresets[vpnSpinner.selectedItemPosition].id
                val directPreset = DnsPresets.directPresets[directSpinner.selectedItemPosition].id
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.saveDohSettings(
                        vpnPreset = vpnPreset,
                        vpnCustomUrl = editVpnCustom.text?.toString().orEmpty(),
                        directPreset = directPreset,
                        directCustomUrl = editDirectCustom.text?.toString().orEmpty(),
                    )
                    val updated = store.getState()
                    runCatching { WarpProfileSync.syncProfile(ctx, updated) }
                    showMsg("Настройки DoH сохранены")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showAdBlockHostsDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val state = currentState

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
        }

        val switchAdBlock = MaterialSwitch(ctx).apply {
            text = "Включить блокировку рекламы (AdBlock)"
            isChecked = state.adBlockEnabled
        }
        val checkAdGuard = MaterialCheckBox(ctx).apply {
            text = "AdGuard DNS Filter (mrs)"
            isChecked = "adguard" in state.adBlockLists
        }
        val checkOisd = MaterialCheckBox(ctx).apply {
            text = "OISD Big (clash)"
            isChecked = "oisd" in state.adBlockLists
        }
        val hostsLabel = TextView(ctx).apply {
            text = "Редактор Hosts (формат: IP домен, по строке):"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        val editHosts = EditText(ctx).apply {
            hint = "127.0.0.1 ads.example.com\n192.168.1.10 nas.local"
            setText(state.customHostsText)
            minLines = 4
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
        }

        root.addView(switchAdBlock)
        root.addView(checkAdGuard)
        root.addView(checkOisd)
        root.addView(hostsLabel)
        root.addView(editHosts)

        MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Блокировка рекламы и Hosts")
            .setView(ScrollView(ctx).apply { addView(root) })
            .setPositiveButton("Сохранить") { _, _ ->
                val lists = buildSet {
                    if (checkAdGuard.isChecked) add("adguard")
                    if (checkOisd.isChecked) add("oisd")
                }
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.saveAdBlockAndHosts(
                        adBlockEnabled = switchAdBlock.isChecked,
                        adBlockLists = lists,
                        customHostsText = editHosts.text?.toString().orEmpty(),
                    )
                    val updated = store.getState()
                    runCatching { WarpProfileSync.syncProfile(ctx, updated) }
                    showMsg("Настройки AdBlock и Hosts применены")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showAppearanceDialog() {
        val ctx = requireContext()
        val labels = arrayOf("Тёмная (Apple Dark)", "Светлая (Apple Light)", "Как в системе")
        val values = arrayOf(WarpAppState.THEME_DARK, WarpAppState.THEME_LIGHT, WarpAppState.THEME_SYSTEM)
        val checked = values.indexOf(currentState.appThemeMode).coerceAtLeast(0)

        MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Внешний вид")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val chosen = values[which]
                dialog.dismiss()
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.saveAppThemeMode(chosen, "Settings")
                    WarpMainActivity.applyThemeMode(chosen)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // 1. Сеть и туннель
    private fun showNetworkDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val state = currentState

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
        }

        val switchDisableIpv6 = MaterialSwitch(ctx).apply {
            text = "Отключить IPv6 (рекомендуется в РФ)"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = !state.enableIpv6
        }
        val switchDoh = MaterialSwitch(ctx).apply {
            text = "Двухконтурный DoH DNS (Яндекс + 1.1.1.1)"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = state.useDohDns
        }
        val receiverState = ctx.packageManager.getComponentEnabledSetting(RestartReceiver::class.componentName)
        val switchAutostart = MaterialSwitch(ctx).apply {
            text = "Автозапуск VPN при включении устройства"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = receiverState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }

        val pingLabel = TextView(ctx).apply {
            text = "URL для HTTP GET-пинга:"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        val editPing = EditText(ctx).apply {
            setText(state.pingTestUrl)
            setTextColor(Color.parseColor("#F1F5F9"))
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 13f
        }

        root.addView(switchDisableIpv6)
        root.addView(switchDoh)
        root.addView(switchAutostart)
        root.addView(pingLabel)
        root.addView(editPing)

        MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Сеть и туннель")
            .setView(ScrollView(ctx).apply { addView(root) })
            .setPositiveButton("Сохранить") { _, _ ->
                val enableIpv6 = !switchDisableIpv6.isChecked
                val useDoh = switchDoh.isChecked
                val autostart = switchAutostart.isChecked
                val pingUrl = editPing.text?.toString()?.trim()
                    ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                    ?: WarpAppState.DEFAULT_PING_TEST_URL

                val newState = if (autostart) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                ctx.packageManager.setComponentEnabledSetting(
                    RestartReceiver::class.componentName,
                    newState,
                    PackageManager.DONT_KILL_APP,
                )

                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    serviceStore.allowIpv6 = enableIpv6
                    store.saveEnableIpv6(enableIpv6, "Settings")
                    store.saveUseDohDns(useDoh, "Settings")
                    store.savePingTestUrl(pingUrl, "Settings")
                    val updated = store.getState()
                    runCatching { WarpProfileSync.syncProfile(ctx, updated) }
                    showMsg("Настройки сети сохранены")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // 2. Приложения без VPN (Split Tunneling) с кнопкой «Автовыбор РФ (1 клик)»
    private fun showSplitTunnelDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val selected = currentState.bypassedApps.toMutableSet()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, (4 * d).toInt())
        }

        val btnAutoRu = MaterialButton(ctx).apply {
            text = "Автовыбор РФ (1 клик)"
            textSize = 12f
        }
        val searchInput = EditText(ctx).apply {
            hint = "Поиск приложения или пакета..."
            setTextColor(Color.parseColor("#F1F5F9"))
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 13f
        }
        val loadingTxt = TextView(ctx).apply {
            text = "Загрузка списка приложений..."
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }
        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (340 * d).toInt(),
            )
        }

        val adapter = AppToggleAdapter(selected) { pkg, checked ->
            if (checked) selected.add(pkg) else selected.remove(pkg)
        }
        rv.adapter = adapter

        root.addView(btnAutoRu)
        root.addView(searchInput)
        root.addView(loadingTxt)
        root.addView(rv)

        var allInstalled: List<AppToggleItem> = emptyList()
        fun applyFilter(q: String) {
            val low = q.trim().lowercase()
            val filtered = if (low.isEmpty()) {
                allInstalled
            } else {
                allInstalled.filter {
                    it.label.lowercase().contains(low) || it.packageName.lowercase().contains(low)
                }
            }.sortedWith(compareByDescending<AppToggleItem> { it.packageName in selected }.thenBy { it.label.lowercase() })
            adapter.submit(filtered)
        }

        btnAutoRu.setOnClickListener {
            selected.addAll(ServiceStore.DEFAULT_RUSSIAN_BYPASS_PACKAGES)
            applyFilter(searchInput.text?.toString().orEmpty())
            showMsg("Выбраны РФ-банки, ВК, Яндекс и маркетплейсы")
        }

        searchInput.doAfterTextChanged { text ->
            applyFilter(text?.toString().orEmpty())
        }

        val dialog = MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Приложения без VPN")
            .setView(root)
            .setPositiveButton("Сохранить") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.saveBypassedApps(selected, "SettingsSplit")
                    showMsg(
                        if (Remote.broadcasts.clashRunning) {
                            "Сохранено (${selected.size}). Переподключите VPN для применения."
                        } else {
                            "Исключено приложений: ${selected.size}"
                        }
                    )
                }
            }
            .setNegativeButton("Отмена", null)
            .show()

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = ctx.packageManager
                val selfPkg = ctx.packageName
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { app ->
                        app.packageName != selfPkg &&
                            ((app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                                pm.getLaunchIntentForPackage(app.packageName) != null)
                    }
                    .map { app ->
                        AppToggleItem(
                            packageName = app.packageName,
                            label = pm.getApplicationLabel(app).toString(),
                            icon = pm.getApplicationIcon(app),
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }
            if (!dialog.isShowing) return@launch
            allInstalled = loaded
            loadingTxt.visibility = View.GONE
            applyFilter(searchInput.text?.toString().orEmpty())
        }
    }

    // 3. Маршрутизация и базы (roscomvpn-geosite, 12 ч)
    private fun showRoutingRulesDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val state = currentState

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).toInt(), pad, (8 * d).toInt())
        }

        val info = TextView(ctx).apply {
            text = "Источник: hydraponique/roscomvpn-geosite\n" +
                "Активных баз (.mrs): ${state.ruleProviderUrls.size}\n" +
                "Локальный кэш: ./ruleset/ (интервал 24 ч / 86400 сек)\n" +
                "Старт VPN не блокируется скачиванием гео-баз.\n" +
                "Статус ядра: ${if (Remote.broadcasts.clashRunning) "VPN активен (можно обновить в фоне)" else "VPN остановлен"}"
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(0f, 1.2f)
        }
        root.addView(info)

        MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
            .setTitle("Маршрутизация и базы")
            .setView(root)
            .setPositiveButton("Обновить гео-базы") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    if (!Remote.broadcasts.clashRunning) {
                        showMsg("Базы автоматически загрузятся при следующем старте VPN")
                        return@launch
                    }
                    showMsg("Обновление баз roscomvpn-geosite...")
                    val results = withContext(Dispatchers.IO) {
                        MihomoApiClient.updateAllRuleProviders(currentState.ruleProviderUrls.keys.toList())
                    }
                    val ok = results.count { it.second.isSuccess }
                    showMsg("Базы обновлены: $ok из ${results.size}")
                }
            }
            .setNeutralButton("Сбросить URL") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.saveRuleProviderUrls(DefaultRuleProviders.urls, "SettingsReset")
                    showMsg("URL баз roscomvpn сброшены на стандартные")
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    // 4. Подписки и устройство (Happ / HWID + Платформа -> Модель + JSON экспорт/импорт)
    private fun showDeviceSpoofDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()

        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val hwidInitial = store.getOrCreateHappHwid()
            val state = store.getState()
            if (!isAdded) return@launch

            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
            }

            fun makeLabel(text: String) = TextView(ctx).apply {
                this.text = text
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, (10 * d).toInt(), 0, (2 * d).toInt())
            }

            val switchHapp = MaterialSwitch(ctx).apply {
                text = "Отправлять заголовки Happ (x-hwid / устройство)"
                setTextColor(Color.parseColor("#E2E8F0"))
                isChecked = state.useHappHeaders
            }

            val platformSpinner = Spinner(ctx)
            val platformAdapter = ArrayAdapter(
                ctx,
                android.R.layout.simple_spinner_dropdown_item,
                DeviceSpoofCatalog.platforms,
            )
            platformSpinner.adapter = platformAdapter
            val initialPlatformIdx = DeviceSpoofCatalog.platforms.indexOf(state.subDeviceOs).coerceAtLeast(0)
            platformSpinner.setSelection(initialPlatformIdx)

            val modelSpinner = Spinner(ctx)
            val editCustomModel = EditText(ctx).apply {
                hint = "Своя модель устройства"
                setText(state.subDeviceModel)
                setTextColor(Color.parseColor("#F1F5F9"))
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13f
            }

            val editVerOs = EditText(ctx).apply {
                hint = "Версия ОС (например 15, 18.3, 11)"
                setText(state.subVerOs)
                setTextColor(Color.parseColor("#F1F5F9"))
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13f
            }

            val editUserAgent = EditText(ctx).apply {
                hint = "User-Agent (например Happ/4.8.17)"
                setText(state.subUserAgent)
                setTextColor(Color.parseColor("#F1F5F9"))
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13f
            }

            val editHwid = EditText(ctx).apply {
                hint = "32-символьный hex x-hwid"
                setText(hwidInitial)
                setTextColor(Color.parseColor("#00F5D4"))
                textSize = 12.5f
                typeface = android.graphics.Typeface.MONOSPACE
            }

            var currentPresets: List<DeviceSpoofCatalog.DevicePreset> = emptyList()
            var isFirstPlatformBind = true

            fun bindModels(platform: String, preselectModel: String?) {
                currentPresets = DeviceSpoofCatalog.modelsForPlatform(platform)
                val labels = currentPresets.map { it.displayLabel } + "Своя модель (ручной ввод)"
                modelSpinner.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, labels)
                val matchIdx = preselectModel?.let { m ->
                    currentPresets.indexOfFirst { it.modelValue.equals(m, ignoreCase = true) }
                } ?: -1
                if (matchIdx >= 0) {
                    modelSpinner.setSelection(matchIdx)
                } else if (!preselectModel.isNullOrBlank()) {
                    modelSpinner.setSelection(labels.lastIndex)
                    editCustomModel.setText(preselectModel)
                } else {
                    modelSpinner.setSelection(0)
                    editCustomModel.setText(currentPresets.first().modelValue)
                }
            }

            platformSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val plat = DeviceSpoofCatalog.platforms[pos]
                    if (isFirstPlatformBind) {
                        isFirstPlatformBind = false
                        bindModels(plat, state.subDeviceModel)
                    } else {
                        bindModels(plat, null)
                        editVerOs.setText(DeviceSpoofCatalog.defaultOsVersion(plat))
                        editUserAgent.setText(DeviceSpoofCatalog.defaultUserAgent(plat))
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }

            modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos in currentPresets.indices) {
                        editCustomModel.setText(currentPresets[pos].modelValue)
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }

            val hwidButtonsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnCopyHwid = MaterialButton(ctx).apply {
                text = "Скопировать"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6 * d).toInt()
                }
                setOnClickListener {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("x-hwid", editHwid.text?.toString().orEmpty()))
                    showMsg("x-hwid скопирован")
                }
            }
            val btnRegenHwid = MaterialButton(ctx).apply {
                text = "Перегенерировать"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    viewLifecycleOwner.lifecycleScope.launch {
                        val fresh = store.regenerateSubHwid("SettingsDialog")
                        editHwid.setText(fresh)
                        showMsg("Новый x-hwid сгенерирован")
                    }
                }
            }
            hwidButtonsRow.addView(btnCopyHwid)
            hwidButtonsRow.addView(btnRegenHwid)

            val jsonButtonsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (8 * d).toInt(), 0, 0)
            }
            val btnExportJson = MaterialButton(ctx).apply {
                text = "Экспорт JSON"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6 * d).toInt()
                }
                setOnClickListener {
                    val firstSubUrl = currentState.subscriptions.firstOrNull()?.url.orEmpty()
                    val slot = DeviceSpoofCatalog.ExportedSubscriptionSlot(
                        url = firstSubUrl,
                        sub_user_agent = editUserAgent.text?.toString()?.trim().orEmpty(),
                        sub_hwid = editHwid.text?.toString()?.trim().orEmpty(),
                        sub_device_os = DeviceSpoofCatalog.platforms[platformSpinner.selectedItemPosition],
                        sub_ver_os = editVerOs.text?.toString()?.trim().orEmpty(),
                        sub_device_model = editCustomModel.text?.toString()?.trim().orEmpty(),
                    )
                    pendingSlotExportJson = DeviceSpoofCatalog.exportToJson(slot)
                    exportSlotLauncher.launch("miga_subscription_profile.json")
                }
            }
            val btnImportJson = MaterialButton(ctx).apply {
                text = "Импорт JSON"
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    importSlotLauncher.launch(arrayOf("application/json", "*/*"))
                }
            }
            jsonButtonsRow.addView(btnExportJson)
            jsonButtonsRow.addView(btnImportJson)

            root.addView(switchHapp)
            root.addView(makeLabel("Платформа (x-device-os):"))
            root.addView(platformSpinner)
            root.addView(makeLabel("Модель устройства (выбор из списка):"))
            root.addView(modelSpinner)
            root.addView(makeLabel("Модель (x-device-model, можно ввести вручную):"))
            root.addView(editCustomModel)
            root.addView(makeLabel("Версия ОС (x-ver-os):"))
            root.addView(editVerOs)
            root.addView(makeLabel("User-Agent:"))
            root.addView(editUserAgent)
            root.addView(makeLabel("Постоянный x-hwid (32 hex):"))
            root.addView(editHwid)
            root.addView(hwidButtonsRow)
            root.addView(jsonButtonsRow)

            MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
                .setTitle("Подписки и устройство (Happ)")
                .setView(ScrollView(ctx).apply { addView(root) })
                .setPositiveButton("Сохранить") { _, _ ->
                    val plat = DeviceSpoofCatalog.platforms[platformSpinner.selectedItemPosition]
                    viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                        store.saveUseHappHeaders(switchHapp.isChecked, "SettingsDevice")
                        store.saveDeviceSpoofProfile(
                            userAgent = editUserAgent.text?.toString().orEmpty(),
                            hwid = editHwid.text?.toString().orEmpty(),
                            deviceOs = plat,
                            verOs = editVerOs.text?.toString().orEmpty(),
                            deviceModel = editCustomModel.text?.toString().orEmpty(),
                            source = "SettingsDevice",
                        )
                        showMsg("Профиль устройства сохранён ($plat / ${editCustomModel.text})")
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    // 5. Просмотр логов
    private fun showLogsDialog() {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val logText = withContext(Dispatchers.IO) {
                AppLogger.readAllText().lines().takeLast(400).joinToString("\n")
            }
            val textView = TextView(ctx).apply {
                text = logText
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(Color.parseColor("#E2E8F0"))
                setTextIsSelectable(true)
                val pad = (16 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            }
            val scrollView = ScrollView(ctx).apply {
                addView(textView)
                post { fullScroll(View.FOCUS_DOWN) }
            }
            MaterialAlertDialogBuilder(ctx, R.style.ThemeOverlay_WarpMihomo_GlassDialog)
                .setTitle("Журнал работы MIGA")
                .setView(scrollView)
                .setPositiveButton("Скопировать") { _, _ ->
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("miga_logs", logText))
                    showMsg("Логи скопированы в буфер")
                }
                .setNeutralButton("Очистить") { _, _ ->
                    AppLogger.clear()
                    showMsg("Журнал очищен")
                }
                .setNegativeButton("Закрыть", null)
                .show()
        }
    }

    private fun showMsg(msg: String) {
        view?.let {
            val sb = Snackbar.make(it, msg, Snackbar.LENGTH_SHORT)
            activity?.findViewById<View>(R.id.floatingNavCard)?.let { anchor -> sb.anchorView = anchor }
            sb.show()
        }
    }

    private fun showErr(msg: String) {
        view?.let {
            val sb = Snackbar.make(it, msg, Snackbar.LENGTH_LONG)
            activity?.findViewById<View>(R.id.floatingNavCard)?.let { anchor -> sb.anchorView = anchor }
            sb.show()
        }
    }

    private class AppToggleAdapter(
        private val selected: Set<String>,
        private val onToggle: (String, Boolean) -> Unit,
    ) : RecyclerView.Adapter<AppToggleAdapter.VH>() {
        private var items: List<AppToggleItem> = emptyList()

        fun submit(newItems: List<AppToggleItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app_toggle, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.icon.setImageDrawable(item.icon)
            holder.name.text = item.label
            holder.pkg.text = item.packageName
            holder.check.setOnCheckedChangeListener(null)
            holder.check.isChecked = item.packageName in selected
            holder.check.setOnCheckedChangeListener { _, isChecked ->
                onToggle(item.packageName, isChecked)
            }
            holder.itemView.setOnClickListener {
                holder.check.isChecked = !holder.check.isChecked
            }
        }

        override fun getItemCount(): Int = items.size

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.appIcon)
            val name: TextView = v.findViewById(R.id.appLabel)
            val pkg: TextView = v.findViewById(R.id.appPackage)
            val check: MaterialCheckBox = v.findViewById(R.id.appCheckbox)
        }
    }
}
