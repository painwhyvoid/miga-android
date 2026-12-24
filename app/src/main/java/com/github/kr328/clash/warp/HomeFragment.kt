package com.github.kr328.clash.warp

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.R
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.warp.ui.AppleAmbientBackdropView
import com.github.kr328.clash.warp.ui.AppleGlassPhysics
import com.github.kr328.clash.warp.ui.AppleHeroConnectOrb
import com.github.kr328.clash.warp.ui.VpnVisualState
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.utility.getPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile
import mobile.ProgressListener
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class HomeFragment : Fragment() {

    private lateinit var store: WarpPreferencesStore
    private lateinit var profileAdapter: WgProfileAdapter
    private lateinit var subscriptionAdapter: SubscriptionCardAdapter

    private lateinit var homeScrollView: androidx.core.widget.NestedScrollView
    private lateinit var vpnStatusDot: View
    private lateinit var vpnStatusTitle: TextView
    private lateinit var heroOrbHalo: AppleAmbientBackdropView
    private lateinit var heroPowerOrb: AppleHeroConnectOrb
    private lateinit var heroPowerIcon: ImageView
    private lateinit var heroPowerLabel: TextView
    private lateinit var heroSessionTimer: TextView
    private lateinit var cardActiveServer: View
    private lateinit var txtActiveServerName: TextView
    private lateinit var txtActiveServerProto: TextView
    private lateinit var txtActiveServerPing: TextView
    private lateinit var txtExternalIp: TextView
    private lateinit var txtTrafficSpeed: TextView
    private lateinit var txtActiveByeDpiStrategy: TextView
    private lateinit var tileCreateWarp: View
    private lateinit var tileCreateWarpDme: View
    private lateinit var tileImportProton: View
    private lateinit var tileImportAwg: View
    private lateinit var tileAddUriOrSub: View
    private lateinit var warpProgressContainer: View
    private lateinit var warpProgressBar: LinearProgressIndicator
    private lateinit var warpProgressText: TextView
    private lateinit var subscriptionsSection: View
    private lateinit var txtNoProfiles: TextView
    private lateinit var btnPingAll: MaterialButton
    private lateinit var pingAllProgress: View
    private lateinit var btnWarpIpV4: MaterialButton
    private lateinit var btnWarpIpV6: MaterialButton
    private lateinit var btnWarpIpAuto: MaterialButton
    private lateinit var switchWarpTunnelIpv6: com.google.android.material.materialswitch.MaterialSwitch

    private var isUpdatingIpv6Switch = false

    private var currentState = WarpAppState()
    private var vpnRunning = false
    private var sessionStartTimestampMs: Long = 0L
    private var sessionTotalBytes: Long = 0L
    private var haloAnimator: AnimatorSet? = null
    private var telemetryJob: Job? = null
    private var fetchIpJob: Job? = null
    private var pingCooldownJob: Job? = null
    @Volatile
    private var isGeneratingWarp: Boolean = false
    private var pendingExportContent: String? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startTunnelAndByeDpi()
        } else {
            showError("Разрешение на VPN не предоставлено")
        }
    }

    private val importProtonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        handleConfImport(uri.toString(), isProton = true)
    }

    private val importAwgLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        handleConfImport(uri.toString(), isProton = false)
    }

    private val exportConfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val content = pendingExportContent ?: return@registerForActivityResult
        pendingExportContent = null
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    requireContext().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
            }
            if (res.isSuccess) {
                showMessage("Конфиг успешно экспортирован")
            } else {
                showError("Ошибка экспорта: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = WarpPreferencesStore(requireContext())
        ServiceManager.refresh(requireContext())

        homeScrollView = view.findViewById(R.id.homeScrollView)
        vpnStatusDot = view.findViewById(R.id.vpnStatusDot)
        vpnStatusTitle = view.findViewById(R.id.vpnStatusTitle)
        heroOrbHalo = view.findViewById(R.id.heroOrbHalo)
        heroPowerOrb = view.findViewById(R.id.heroPowerOrb)
        heroPowerIcon = view.findViewById(R.id.heroPowerIcon)
        heroPowerLabel = view.findViewById(R.id.heroPowerLabel)
        heroSessionTimer = view.findViewById(R.id.heroSessionTimer)
        cardActiveServer = view.findViewById(R.id.cardActiveServer)
        txtActiveServerName = view.findViewById(R.id.txtActiveServerName)
        txtActiveServerProto = view.findViewById(R.id.txtActiveServerProto)
        txtActiveServerPing = view.findViewById(R.id.txtActiveServerPing)
        txtExternalIp = view.findViewById(R.id.txtExternalIp)
        txtTrafficSpeed = view.findViewById(R.id.txtTrafficSpeed)
        txtActiveByeDpiStrategy = view.findViewById(R.id.txtActiveByeDpiStrategy)
        tileCreateWarp = view.findViewById(R.id.tileCreateWarp)
        tileCreateWarpDme = view.findViewById(R.id.tileCreateWarpDme)
        tileImportProton = view.findViewById(R.id.tileImportProton)
        tileImportAwg = view.findViewById(R.id.tileImportAwg)
        tileAddUriOrSub = view.findViewById(R.id.tileAddUriOrSub)
        warpProgressContainer = view.findViewById(R.id.warpProgressContainer)
        warpProgressBar = view.findViewById(R.id.warpProgressBar)
        warpProgressText = view.findViewById(R.id.warpProgressText)
        subscriptionsSection = view.findViewById(R.id.subscriptionsSection)
        txtNoProfiles = view.findViewById(R.id.txtNoProfiles)
        btnPingAll = view.findViewById(R.id.btnPingAll)
        pingAllProgress = view.findViewById(R.id.pingAllProgress)
        btnWarpIpV4 = view.findViewById(R.id.btnWarpIpV4)
        btnWarpIpV6 = view.findViewById(R.id.btnWarpIpV6)
        btnWarpIpAuto = view.findViewById(R.id.btnWarpIpAuto)
        switchWarpTunnelIpv6 = view.findViewById(R.id.switchWarpTunnelIpv6)

        fun selectWarpIpVersion(mode: String) {
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                store.saveWarpEndpointIpVersion(mode, "Home")
                showMessage("Эндпоинт WARP: ${mode.uppercase()}")
            }
        }
        btnWarpIpV4.setOnClickListener { selectWarpIpVersion(WarpAppState.WARP_IP_V4) }
        btnWarpIpV6.setOnClickListener { selectWarpIpVersion(WarpAppState.WARP_IP_V6) }
        btnWarpIpAuto.setOnClickListener { selectWarpIpVersion(WarpAppState.WARP_IP_AUTO) }

        switchWarpTunnelIpv6.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingIpv6Switch) return@setOnCheckedChangeListener
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                val ctx = requireContext()
                com.github.kr328.clash.service.store.ServiceStore(ctx).allowIpv6 = isChecked
                store.saveEnableIpv6(isChecked, "HomeWarp")
                val updated = store.getState()
                runCatching { WarpProfileSync.syncProfile(ctx, updated) }
                showMessage(if (isChecked) "IPv6 внутри туннеля включён" else "IPv6 внутри туннеля выключен")
            }
        }

        // Attach native Apple Buttons spring physics to interactive tiles & cards
        listOf(
            cardActiveServer,
            tileCreateWarp,
            tileCreateWarpDme,
            tileImportProton,
            tileImportAwg,
            tileAddUriOrSub,
            btnPingAll,
        ).forEach { AppleGlassPhysics.attach(it, growDp = 4f, leanDp = 5f) }

        cardActiveServer.setOnClickListener {
            AppLogger.ui("Главная: нажата карточка активного канала -> переход в Маршруты")
            (activity as? WarpMainActivity)?.navigateToRouting()
        }

        val subsRv: RecyclerView = view.findViewById(R.id.subscriptionsRecyclerView)
        subsRv.layoutManager = LinearLayoutManager(requireContext())
        subsRv.itemAnimator = null
        subscriptionAdapter = SubscriptionCardAdapter(
            onPing = { pingSubscription(it) },
            onPingNode = { sub, node -> pingSingleSubscriptionNode(sub, node) },
            onDiagnoseNode = { sub, node -> diagnoseSubscriptionNode(sub, node) },
            onToggleCascade = { sub, enabled -> toggleSubscriptionCascade(sub, enabled) },
            onRefresh = { refreshSubscription(it) },
            onOpenCabinet = { openSubscriptionCabinet(it) },
            onDelete = { confirmDeleteSubscription(it) },
        )
        subsRv.adapter = subscriptionAdapter

        val profilesRv: RecyclerView = view.findViewById(R.id.profilesRecyclerView)
        profilesRv.layoutManager = LinearLayoutManager(requireContext())
        profilesRv.itemAnimator = null
        profileAdapter = WgProfileAdapter(
            onPing = { pingSingleProfile(it) },
            onDiagnose = { diagnoseProfileItem(it) },
            onSwitchPatchMode = { showAwgSwitchModeDialog(it) },
            onSwitchPort = { item, newPort -> switchEndpointPort(item, newPort) },
            onToggleProtonCascade = { item, enabled -> toggleProtonCascade(item, enabled) },
            onRegenWarp = { item -> createWarpOneClick(dmeOnly = item.isWarpDme) },
            onView = { showConfDialog(it) },
            onExport = {
                AppLogger.ui("Главная: экспорт профиля «${it.displayName}»")
                pendingExportContent = it.confContent
                exportConfLauncher.launch(buildExportFilename(it))
            },
            onDelete = { confirmDeleteProfile(it) },
        )
        profilesRv.adapter = profileAdapter

        btnPingAll.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «Пинг всех (GET)»")
            pingAllProfilesAndSubscriptions()
        }

        heroPowerOrb.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка питания VPN (vpnRunning=$vpnRunning)")
            if (vpnRunning) {
                stopTunnelAndByeDpi()
            } else {
                val prepare = VpnService.prepare(requireContext())
                if (prepare != null) {
                    vpnPermissionLauncher.launch(prepare)
                } else {
                    startTunnelAndByeDpi()
                }
            }
        }

        view.findViewById<MaterialButton>(R.id.btnRefreshIp).setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка обновления IP")
            fetchExternalIp(manual = true)
        }

        tileCreateWarp.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «WARP (1 клик)» (зарубежная без DME)")
            createWarpOneClick(dmeOnly = false)
        }

        tileCreateWarpDme.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «WARP-DME (1 клик)» (РФ-релей)")
            createWarpOneClick(dmeOnly = true)
        }

        tileImportProton.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «Протон (Фикс)»")
            importProtonLauncher.launch(arrayOf("*/*"))
        }

        tileImportAwg.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «Свой .conf»")
            importAwgLauncher.launch(arrayOf("*/*"))
        }

        tileAddUriOrSub.setOnClickListener {
            AppLogger.ui("Главная: нажата кнопка «Ссылка / Подписка»")
            showAddUriOrSubscriptionDialog()
        }

        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            store.stateFlow.collectLatest { state ->
                currentState = state
                txtActiveByeDpiStrategy.text = "ByeDPI: ${state.byedpiStrategyCmd}"
                if (vpnRunning) {
                    if (state.vpnStartTimestampMs > 0L) {
                        sessionStartTimestampMs = state.vpnStartTimestampMs
                    }
                    val cachedIp = state.lastExternalIp
                    val curText = txtExternalIp.text?.toString().orEmpty()
                    if (!cachedIp.isNullOrBlank() &&
                        (curText == "IP: Ожидание подключения" || curText == "IP: определяется...")
                    ) {
                        txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
                        txtExternalIp.text = "IP: $cachedIp"
                    }
                }
                renderWarpIpv6Controls(state)
                renderActiveServerCard(state)
                renderSubscriptions(state)
                renderProfiles(state)
            }
        }

        if (Remote.broadcasts.clashRunning) {
            viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                val initial = store.getState()
                currentState = initial
                if (initial.vpnStartTimestampMs > 0L) {
                    sessionStartTimestampMs = initial.vpnStartTimestampMs
                }
                if (!initial.lastExternalIp.isNullOrBlank()) {
                    txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
                    txtExternalIp.text = "IP: ${initial.lastExternalIp}"
                    fetchExternalIp(silent = true)
                } else {
                    fetchExternalIp()
                }
            }
        } else {
            txtExternalIp.text = "IP: Ожидание подключения"
        }
    }

    override fun onResume() {
        super.onResume()
        refreshVpnUi()
    }

    override fun onPause() {
        super.onPause()
        telemetryJob?.cancel()
        stopHaloPulse()
    }

    override fun onDestroyView() {
        telemetryJob?.cancel()
        stopHaloPulse()
        super.onDestroyView()
    }

    private fun renderSubscriptions(state: WarpAppState) {
        if (state.subscriptions.isEmpty()) {
            subscriptionsSection.visibility = View.GONE
            subscriptionAdapter.submitList(emptyList())
        } else {
            subscriptionsSection.visibility = View.VISIBLE
            subscriptionAdapter.submitList(state.subscriptions)
        }
    }

    private fun renderProfiles(state: WarpAppState) {
        val savedScrollY = if (::homeScrollView.isInitialized) homeScrollView.scrollY else 0
        val list = mutableListOf<ProfileCardItem>()
        if (!state.autoWarpConf.isNullOrBlank()) {
            val endpoint = extractField(state.autoWarpConf, "Endpoint") ?: "Cloudflare WARP"
            val modeLabel = AwgPatchMode.fromId(state.autoWarpPatchMode).shortLabel
            val activePort = Amnezia31Patcher.extractEndpointPort(state.autoWarpConf)
            val warpPorts = Amnezia31Patcher.WARP_PORTS.map { it to it.toString() }
            list.add(
                ProfileCardItem(
                    id = MihomoConfigBuilder.PROXY_AUTO_WARP,
                    displayName = "Auto-WARP (Зарубежный)",
                    protocolTag = "WARP",
                    subtitle = "AWG 3.1 ($modeLabel) • Без DME • $endpoint",
                    confContent = state.autoWarpConf,
                    isWarp = true,
                    patchMode = state.autoWarpPatchMode,
                    activePort = activePort,
                    portOptions = warpPorts,
                    pingResult = state.profilePings[MihomoConfigBuilder.PROXY_AUTO_WARP],
                )
            )
        }
        if (!state.warpDmeConf.isNullOrBlank()) {
            val endpoint = extractField(state.warpDmeConf, "Endpoint") ?: "Cloudflare WARP DME"
            val modeLabel = AwgPatchMode.fromId(state.warpDmePatchMode).shortLabel
            val activePort = Amnezia31Patcher.extractEndpointPort(state.warpDmeConf)
            val warpPorts = Amnezia31Patcher.WARP_PORTS.map { it to it.toString() }
            list.add(
                ProfileCardItem(
                    id = MihomoConfigBuilder.PROXY_WARP_DME,
                    displayName = "WARP-DME (РФ-релей для каскада)",
                    protocolTag = "DME",
                    subtitle = "AWG 3.1 ($modeLabel) • Только DME • $endpoint",
                    confContent = state.warpDmeConf,
                    isWarpDme = true,
                    patchMode = state.warpDmePatchMode,
                    activePort = activePort,
                    portOptions = warpPorts,
                    pingResult = state.profilePings[MihomoConfigBuilder.PROXY_WARP_DME],
                )
            )
        }
        for (p in state.importedProfiles) {
            val endpoint = extractField(p.confContent, "Endpoint") ?: "WireGuard"
            val isProton = p.kind == "proton"
            val tag = if (isProton) "PROTON" else "AWG"
            val subPrefix = if (isProton) {
                val cascadeTag = if (p.cascadeViaWarp) " • Каскад WARP" else ""
                "Proton • ${AwgPatchMode.fromId(p.patchMode).shortLabel}$cascadeTag"
            } else {
                "AmneziaWG"
            }
            val currentPort = Amnezia31Patcher.extractEndpointPort(p.confContent)
            val origPort = p.originalPort ?: currentPort
            val protonPorts = if (isProton) {
                buildList {
                    if (origPort != null) add(origPort to "Исх.$origPort")
                    add(500 to "500")
                    add(4500 to "4500")
                    add(1701 to "1701")
                }.distinctBy { it.first }
            } else {
                emptyList()
            }
            list.add(
                ProfileCardItem(
                    id = p.name,
                    displayName = p.name,
                    protocolTag = tag,
                    subtitle = "$subPrefix • $endpoint",
                    confContent = p.confContent,
                    isProton = isProton,
                    patchMode = p.patchMode,
                    activePort = currentPort,
                    portOptions = protonPorts,
                    cascadeViaWarp = p.cascadeViaWarp,
                    pingResult = state.profilePings[p.name],
                )
            )
        }
        for (u in state.uriProfiles) {
            list.add(
                ProfileCardItem(
                    id = u.name,
                    displayName = u.name,
                    protocolTag = u.protocol,
                    subtitle = "${u.protocol} • ${u.server}:${u.port}",
                    confContent = "${u.uri}\n\n# Mihomo YAML:\n${u.yamlBlock.trim()}",
                    isUriProfile = true,
                    pingResult = state.profilePings[u.name],
                )
            )
        }
        list.add(
            ProfileCardItem(
                id = MihomoConfigBuilder.PROXY_BYEDPI,
                displayName = MihomoConfigBuilder.PROXY_BYEDPI,
                protocolTag = "BYEDPI",
                subtitle = "SOCKS5 127.0.0.1:1080 • ${state.byedpiStrategyCmd}",
                confContent = "ByeByeDPI local SOCKS5 proxy\nHost: 127.0.0.1\nPort: 1080\nFlags: ${state.byedpiStrategyCmd}",
                isByeDpi = true,
                isBuiltIn = true,
                pingResult = state.profilePings[MihomoConfigBuilder.PROXY_BYEDPI],
            )
        )
        txtNoProfiles.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        profileAdapter.submitList(list)
        if (::homeScrollView.isInitialized && savedScrollY > 0) {
            homeScrollView.post {
                if (isAdded) homeScrollView.scrollTo(0, savedScrollY)
            }
        }
    }

    private fun refreshVpnUi() {
        val nowRunning = Remote.broadcasts.clashRunning
        vpnRunning = nowRunning
        if (vpnRunning) {
            if (currentState.vpnStartTimestampMs > 0L) {
                sessionStartTimestampMs = currentState.vpnStartTimestampMs
            }
            if (sessionStartTimestampMs <= 0L) {
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    val savedState = store.getState()
                    val resolvedTs = if (savedState.vpnStartTimestampMs > 0L) {
                        savedState.vpnStartTimestampMs
                    } else {
                        System.currentTimeMillis().also { store.saveVpnStartTimestampMs(it, "VPN Restore") }
                    }
                    sessionStartTimestampMs = resolvedTs
                    if (!savedState.lastExternalIp.isNullOrBlank() &&
                        (txtExternalIp.text == "IP: Ожидание подключения" || txtExternalIp.text == "IP: определяется...")
                    ) {
                        txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
                        txtExternalIp.text = "IP: ${savedState.lastExternalIp}"
                    }
                }
                if (sessionStartTimestampMs <= 0L) {
                    sessionStartTimestampMs = System.currentTimeMillis()
                }
            }
            if (!currentState.lastExternalIp.isNullOrBlank() &&
                (txtExternalIp.text == "IP: Ожидание подключения" || txtExternalIp.text == "IP: определяется...")
            ) {
                txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
                txtExternalIp.text = "IP: ${currentState.lastExternalIp}"
                if (fetchIpJob == null) {
                    fetchExternalIp(silent = true)
                }
            }
            val connectedColor = ContextCompat.getColor(requireContext(), R.color.apple_state_connected)
            val textPrimary = ContextCompat.getColor(requireContext(), R.color.apple_text_primary)
            vpnStatusDot.setBackgroundResource(android.R.drawable.presence_online)
            vpnStatusTitle.text = "Подключено"
            vpnStatusTitle.setTextColor(connectedColor)
            heroPowerOrb.visualState = VpnVisualState.CONNECTED
            heroOrbHalo.visualState = VpnVisualState.CONNECTED
            heroPowerIcon.imageTintList = ColorStateList.valueOf(connectedColor)
            heroPowerLabel.text = "ПОДКЛЮЧЕНО"
            heroPowerLabel.setTextColor(textPrimary)
            heroSessionTimer.setTextColor(connectedColor)
            heroSessionTimer.visibility = View.VISIBLE
            txtExternalIp.setTextColor(textPrimary)
            startTelemetryLoop()
        } else {
            sessionStartTimestampMs = 0L
            sessionTotalBytes = 0L
            fetchIpJob?.cancel()
            fetchIpJob = null
            if (currentState.vpnStartTimestampMs > 0L || !currentState.lastExternalIp.isNullOrBlank()) {
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.clearVpnSession("VPN Idle Sync")
                }
            }
            val idleColor = ContextCompat.getColor(requireContext(), R.color.apple_state_disconnected)
            val textPrimary = ContextCompat.getColor(requireContext(), R.color.apple_text_primary)
            val textSecondary = ContextCompat.getColor(requireContext(), R.color.apple_text_secondary)
            vpnStatusDot.setBackgroundResource(android.R.drawable.presence_offline)
            vpnStatusTitle.text = "Отключено"
            vpnStatusTitle.setTextColor(textSecondary)
            heroPowerOrb.visualState = VpnVisualState.DISCONNECTED
            heroOrbHalo.visualState = VpnVisualState.DISCONNECTED
            heroPowerIcon.imageTintList = ColorStateList.valueOf(idleColor)
            heroPowerLabel.text = "ПОДКЛЮЧИТЬ"
            heroPowerLabel.setTextColor(textPrimary)
            heroSessionTimer.visibility = View.GONE
            txtTrafficSpeed.text = "↓ 0 B/s  |  ↑ 0 B/s"
            txtExternalIp.text = "IP: Ожидание подключения"
            txtExternalIp.setTextColor(textSecondary)
            stopHaloPulse()
            telemetryJob?.cancel()
        }
    }

    private fun renderWarpIpv6Controls(state: WarpAppState) {
        val accent = ContextCompat.getColor(requireContext(), R.color.apple_accent_blue)
        val inactiveText = ContextCompat.getColor(requireContext(), R.color.apple_text_secondary)
        val inactiveStroke = ContextCompat.getColor(requireContext(), R.color.apple_glass_stroke)
        val activeFill = Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent))

        fun styleBtn(btn: MaterialButton, active: Boolean) {
            btn.setTextColor(if (active) accent else inactiveText)
            btn.strokeColor = ColorStateList.valueOf(if (active) accent else inactiveStroke)
            btn.backgroundTintList = ColorStateList.valueOf(if (active) activeFill else Color.TRANSPARENT)
        }
        styleBtn(btnWarpIpV4, state.warpEndpointIpVersion == WarpAppState.WARP_IP_V4)
        styleBtn(btnWarpIpV6, state.warpEndpointIpVersion == WarpAppState.WARP_IP_V6)
        styleBtn(btnWarpIpAuto, state.warpEndpointIpVersion == WarpAppState.WARP_IP_AUTO)

        isUpdatingIpv6Switch = true
        switchWarpTunnelIpv6.isChecked = state.enableIpv6
        isUpdatingIpv6Switch = false
    }

    private fun renderActiveServerCard(state: WarpAppState) {
        val channels = MihomoConfigBuilder.availableChannels(state)
        val primaryCat = MihomoConfigBuilder.categories.firstOrNull { it.groupName == "AI" }
            ?: MihomoConfigBuilder.categories.first()
        val activeName = MihomoConfigBuilder.effectiveChannel(primaryCat, state.serviceSelections, channels)
        txtActiveServerName.text = activeName

        val proto = resolveProtocolForChannel(state, activeName)
        txtActiveServerProto.text = proto

        val ping = state.profilePings[activeName]
        val delay = ping?.delayMs
        if (delay != null && delay > 0) {
            txtActiveServerPing.text = "$delay ms"
            val pingColor = when {
                delay < 150 -> ContextCompat.getColor(requireContext(), R.color.apple_state_connected)
                delay <= 350 -> ContextCompat.getColor(requireContext(), R.color.apple_accent_blue)
                else -> ContextCompat.getColor(requireContext(), R.color.apple_state_error)
            }
            txtActiveServerPing.setTextColor(pingColor)
        } else {
            txtActiveServerPing.text = "—"
            txtActiveServerPing.setTextColor(ContextCompat.getColor(requireContext(), R.color.apple_text_secondary))
        }
    }

    private fun resolveProtocolForChannel(state: WarpAppState, channelName: String): String {
        if (channelName == MihomoConfigBuilder.PROXY_AUTO_WARP || channelName == MihomoConfigBuilder.PROXY_WARP_DME) {
            return "AWG 3.1"
        }
        if (channelName == MihomoConfigBuilder.PROXY_BYEDPI) return "BYEDPI"
        if (channelName == MihomoConfigBuilder.PROXY_DIRECT) return "DIRECT"
        state.importedProfiles.firstOrNull { it.name == channelName }?.let { return "AWG 3.1" }
        state.uriProfiles.firstOrNull { it.name == channelName }?.let {
            return ProxyUriParser.normalizeProto(it.protocol)
        }
        for (sub in state.subscriptions) {
            val grouping = ProxyUriParser.buildSubscriptionGrouping(sub.nodes)
            grouping.autoGroups.firstOrNull { it.name == channelName }?.let { return it.protocol }
            sub.nodes.firstOrNull { it.name == channelName }?.let {
                return ProxyUriParser.normalizeProto(it.protocol)
            }
        }
        return "PROXY"
    }

    private fun startHaloPulse() {
        if (haloAnimator?.isRunning == true) return
        val scaleX = ObjectAnimator.ofFloat(heroOrbHalo, View.SCALE_X, 0.94f, 1.08f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600
        }
        val scaleY = ObjectAnimator.ofFloat(heroOrbHalo, View.SCALE_Y, 0.94f, 1.08f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600
        }
        val alpha = ObjectAnimator.ofFloat(heroOrbHalo, View.ALPHA, 0.48f, 0.95f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 1600
        }
        haloAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            start()
        }
    }

    private fun stopHaloPulse() {
        haloAnimator?.cancel()
        haloAnimator = null
        heroOrbHalo.scaleX = 1.0f
        heroOrbHalo.scaleY = 1.0f
        heroOrbHalo.alpha = 1.0f
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = viewLifecycleOwner.lifecycleScope.launch {
            launch {
                while (isActive && vpnRunning) {
                    val baseTs = if (sessionStartTimestampMs > 0L) sessionStartTimestampMs else System.currentTimeMillis()
                    val elapsedSec = ((System.currentTimeMillis() - baseTs).coerceAtLeast(0L)) / 1000L
                    val h = elapsedSec / 3600
                    val m = (elapsedSec % 3600) / 60
                    val s = elapsedSec % 60
                    heroSessionTimer.text = String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                    delay(1000)
                }
            }
            launch {
                while (isActive && vpnRunning) {
                    runCatching {
                        MihomoApiClient.streamTraffic { down, up ->
                            sessionTotalBytes += (down.coerceAtLeast(0L) + up.coerceAtLeast(0L))
                            val totalLabel = formatVolume(sessionTotalBytes)
                            withContext(Dispatchers.Main) {
                                if (isAdded) {
                                    txtTrafficSpeed.text = "↓ ${formatSpeed(down)}  |  ↑ ${formatSpeed(up)}  •  $totalLabel"
                                }
                            }
                        }
                    }
                    delay(1500)
                }
            }
        }
    }

    private fun formatVolume(bytes: Long): String {
        val v = bytes.coerceAtLeast(0L).toDouble()
        val gb = 1024.0 * 1024.0 * 1024.0
        val mb = 1024.0 * 1024.0
        return when {
            v >= gb -> String.format(Locale.US, "%.2f ГБ", v / gb)
            v >= mb -> String.format(Locale.US, "%.1f МБ", v / mb)
            v >= 1024.0 -> String.format(Locale.US, "%.0f КБ", v / 1024.0)
            else -> "${bytes.coerceAtLeast(0L)} Б"
        }
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        val v = bytesPerSec.coerceAtLeast(0L)
        return when {
            v >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB/s", v / (1024.0 * 1024.0))
            v >= 1024 -> String.format(Locale.US, "%.0f KB/s", v / 1024.0)
            else -> "$v B/s"
        }
    }

    private fun startTunnelAndByeDpi() {
        viewLifecycleOwner.lifecycleScope.launch {
            heroPowerOrb.isEnabled = false
            val connectingColor = ContextCompat.getColor(requireContext(), R.color.apple_state_connecting)
            heroPowerOrb.visualState = VpnVisualState.CONNECTING
            heroOrbHalo.visualState = VpnVisualState.CONNECTING
            heroPowerIcon.imageTintList = ColorStateList.valueOf(connectingColor)
            vpnStatusTitle.text = "Подключение..."
            vpnStatusTitle.setTextColor(connectingColor)
            heroPowerLabel.text = "ПОДКЛЮЧЕНИЕ"
            try {
                val ctx = requireContext()
                AppLogger.system("Запуск VPN-туннеля Mihomo (стратегия ByeByeDPI: ${currentState.byedpiStrategyCmd})")
                WarpProfileSync.syncProfile(ctx, currentState)
                val byeStarted = ServiceManager.ensureProxyRunning(ctx, currentState.byedpiStrategyCmd)
                if (!byeStarted) {
                    AppLogger.byedpi("Не удалось запустить локальный SOCKS5-прокси ByeByeDPI (127.0.0.1:1080)")
                    showError("Не удалось запустить локальный SOCKS5-прокси ByeByeDPI (127.0.0.1:1080)")
                }
                val intent = ctx.startClashService()
                if (intent != null) {
                    vpnPermissionLauncher.launch(intent)
                } else {
                    AppLogger.attachCoreLogObserver()
                    delay(800)
                    val startTs = System.currentTimeMillis()
                    sessionStartTimestampMs = startTs
                    store.saveVpnStartTimestampMs(startTs, "VPN Start")
                    vpnRunning = true
                    refreshVpnUi()
                    fetchExternalIp()
                    launch {
                        WarpProfileSync.syncActiveRoutesAfterStart(store.getState())
                    }
                }
            } catch (e: Exception) {
                AppLogger.core("Ошибка запуска VPN: ${e.message}", e)
                val errColor = ContextCompat.getColor(requireContext(), R.color.apple_state_error)
                heroPowerOrb.visualState = VpnVisualState.ERROR
                heroOrbHalo.visualState = VpnVisualState.ERROR
                heroPowerIcon.imageTintList = ColorStateList.valueOf(errColor)
                vpnStatusTitle.text = "Ошибка"
                vpnStatusTitle.setTextColor(errColor)
                heroPowerLabel.text = "ОШИБКА"
                showError("Ошибка запуска VPN: ${e.message}")
            } finally {
                heroPowerOrb.isEnabled = true
            }
        }
    }

    private fun stopTunnelAndByeDpi() {
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            heroPowerOrb.isEnabled = false
            fetchIpJob?.cancel()
            fetchIpJob = null
            try {
                AppLogger.detachCoreLogObserver()
                requireContext().stopClashService()
                ServiceManager.waitStop()
                sessionStartTimestampMs = 0L
                store.clearVpnSession("VPN Stop")
                AppLogger.system("VPN-туннель Mihomo и ByeByeDPI остановлены")
                vpnRunning = false
                refreshVpnUi()
            } catch (e: Exception) {
                AppLogger.system("Ошибка остановки VPN: ${e.message}", e)
                showError("Ошибка остановки VPN: ${e.message}")
            } finally {
                heroPowerOrb.isEnabled = true
            }
        }
    }

    private fun createWarpOneClick(dmeOnly: Boolean = false) {
        if (isGeneratingWarp) {
            AppLogger.ui("WARP (1 клик): повторное нажатие проигнорировано (генерация уже выполняется)")
            return
        }
        val profileTag = if (dmeOnly) "WARP-DME" else "Auto-WARP"
        isGeneratingWarp = true
        tileCreateWarp.isEnabled = false
        tileCreateWarpDme.isEnabled = false
        warpProgressContainer.visibility = View.VISIBLE
        warpProgressBar.isIndeterminate = false
        warpProgressBar.progress = 2
        warpProgressText.text = "Запуск локального прокси ByeByeDPI (127.0.0.1:1080)..."

        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            try {
                val ctx = requireContext()
                val started = ServiceManager.ensureProxyRunning(ctx, currentState.byedpiStrategyCmd)
                if (started) {
                    delay(250)
                } else {
                    AppLogger.byedpi("Не удалось поднять ByeByeDPI перед регистрацией $profileTag")
                }

                val modeHint = if (dmeOnly) "только DME (РФ-релей)" else "исключение DME (Зарубеж)"
                warpProgressText.text = "Запуск сканера $profileTag ($modeHint)..."
                val listener = ProgressListener { stage, detail, percent ->
                    runCatching {
                        if (stage == "WARP_LOG") {
                            AppLogger.warp(detail)
                            return@runCatching
                        }
                        view?.post {
                            if (!isAdded) return@post
                            val pct = percent.toInt().coerceIn(0, 100)
                            warpProgressBar.progress = pct
                            warpProgressText.text = "$stage ($pct%): $detail"
                        }
                    }
                }
                val ipVersion = currentState.warpEndpointIpVersion
                val rawConf = withContext(Dispatchers.IO) {
                    Mobile.generateWarpConfigWithOptions(listener, dmeOnly, ipVersion)
                }
                WgToMihomoConverter.parse(rawConf)
                val patchedConf = Amnezia31Patcher.patch(
                    confText = rawConf,
                    mode = AwgPatchMode.QUIC_31,
                    mtuOverride = 1280,
                )
                if (dmeOnly) {
                    store.saveWarpDmeConf(
                        conf = patchedConf,
                        patchMode = AwgPatchMode.QUIC_31.id,
                        source = "WARP-DME 1-клик",
                    )
                } else {
                    store.saveAutoWarpConf(
                        conf = patchedConf,
                        patchMode = AwgPatchMode.QUIC_31.id,
                        source = "WARP 1-клик",
                    )
                    store.autoAssignAutoWarpToVpnCategories(source = "Auto-WARP 1-клик")
                }
                val updated = store.getState()
                WarpProfileSync.syncProfile(ctx, updated)
                applyPingCooldownUi()
                AppLogger.warp("$profileTag конфиг ($modeHint) пропатчен в AmneziaWG 3.1 (QUIC, MTU=1280) и сохранён")
                showMessage("$profileTag ($modeHint) успешно создан!")
            } catch (t: Throwable) {
                AppLogger.warp("Ошибка создания $profileTag: ${t.message ?: t.javaClass.simpleName}", t)
                showError("Ошибка создания $profileTag: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                isGeneratingWarp = false
                if (!Remote.broadcasts.clashRunning) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        ServiceManager.waitStop()
                    }
                    AppLogger.byedpi("Временный прокси ByeByeDPI остановлен после генерации $profileTag (основной VPN выключен)")
                }
                if (isAdded) {
                    warpProgressContainer.visibility = View.GONE
                    tileCreateWarp.isEnabled = true
                    tileCreateWarpDme.isEnabled = true
                }
            }
        }
    }

    private fun showAddUriOrSubscriptionDialog() {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (10 * density).toInt(), (20 * density).toInt(), 0)
        }

        val input = EditText(ctx).apply {
            hint = "https://... или vless:// / hy2:// / tuic:// / ss:// / trojan://"
            minLines = 3
            maxLines = 6
            textSize = 13f
        }

        val btnPaste = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Вставить из буфера обмена"
            setOnClickListener {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                if (clip.isNotEmpty()) {
                    input.setText(clip)
                    input.setSelection(clip.length)
                } else {
                    showError("Буфер обмена пуст")
                }
            }
        }

        container.addView(input)
        container.addView(btnPaste)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("Ссылка или подписка (Happ)")
            .setMessage("Вставьте URL подписки (https://...) либо одну или несколько прокси-ссылок (vless://, hy2://, tuic://, ss://, trojan://).")
            .setView(container)
            .setPositiveButton("Добавить") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    showError("Поле ввода пусто")
                    return@setPositiveButton
                }
                processUriOrSubscriptionInput(raw)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun processUriOrSubscriptionInput(rawInput: String) {
        val ctx = requireContext()
        val firstLine = rawInput.lines().firstOrNull { it.trim().isNotEmpty() }?.trim().orEmpty()
        if (firstLine.startsWith("http://", ignoreCase = true) || firstLine.startsWith("https://", ignoreCase = true)) {
            warpProgressContainer.visibility = View.VISIBLE
            warpProgressBar.isIndeterminate = true
            warpProgressText.text = "Загрузка подписки (Happ User-Agent)..."
            viewLifecycleOwner.lifecycleScope.launch {
                val res = SubscriptionManager.fetchSubscription(ctx, firstLine)
                warpProgressContainer.visibility = View.GONE
                warpProgressBar.isIndeterminate = false
                if (res.isSuccess) {
                    val sub = res.getOrThrow()
                    store.addOrUpdateSubscription(sub)
                    WarpProfileSync.syncProfile(ctx, store.getState())
                    showMessage("Подписка «${sub.title}» (${sub.nodes.size} серв.) добавлена")
                } else {
                    val err = res.exceptionOrNull()
                    AppLogger.system("Ошибка загрузки подписки: ${err?.message}", err)
                    showError("Ошибка загрузки подписки: ${err?.message}")
                }
            }
            return
        }

        val parsedList = ProxyUriParser.parseInput(rawInput)
        if (parsedList.isEmpty()) {
            showError("Не удалось распознать ссылку (поддерживаются VLESS, HY2, TUIC, SS-2022, Trojan и HTTPS подписки)")
            return
        }

        if (parsedList.size == 1) {
            val single = parsedList.first()
            val nameInput = EditText(ctx).apply {
                setText(single.name)
                setSelection(text.length)
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Имя прокси (${single.protocol})")
                .setMessage("${single.server}:${single.port}")
                .setView(nameInput)
                .setPositiveButton("Сохранить") { _, _ ->
                    val chosenName = nameInput.text.toString().trim().ifEmpty { single.name }
                    val finalYaml = if (chosenName != single.name) {
                        ProxyUriParser.renameYamlBlock(single.yamlBlock, chosenName)
                    } else {
                        single.yamlBlock
                    }
                    viewLifecycleOwner.lifecycleScope.launch {
                        store.addOrUpdateUriProfile(
                            ImportedUriProfile(
                                name = chosenName,
                                uri = single.rawUri,
                                protocol = single.protocol,
                                server = single.server,
                                port = single.port,
                                yamlBlock = finalYaml,
                            )
                        )
                        WarpProfileSync.syncProfile(ctx, store.getState())
                        AppLogger.system("Добавлен ${single.protocol}-профиль «$chosenName»")
                        showMessage("Профиль «$chosenName» добавлен")
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                for (entry in parsedList) {
                    store.addOrUpdateUriProfile(
                        ImportedUriProfile(
                            name = entry.name,
                            uri = entry.rawUri,
                            protocol = entry.protocol,
                            server = entry.server,
                            port = entry.port,
                            yamlBlock = entry.yamlBlock,
                        )
                    )
                }
                WarpProfileSync.syncProfile(ctx, store.getState())
                applyPingCooldownUi()
                AppLogger.system("Импортировано ${parsedList.size} прокси-ссылок")
                showMessage("Добавлено ${parsedList.size} серверов")
            }
        }
    }

    private fun pingAllProfilesAndSubscriptions() {
        val ctx = requireContext()
        val state = currentState
        val localNames = buildList {
            if (!state.autoWarpConf.isNullOrBlank()) add(MihomoConfigBuilder.PROXY_AUTO_WARP)
            if (!state.warpDmeConf.isNullOrBlank()) add(MihomoConfigBuilder.PROXY_WARP_DME)
            state.importedProfiles.forEach { add(it.name) }
            state.uriProfiles.forEach { add(it.name) }
            add(MihomoConfigBuilder.PROXY_BYEDPI)
        }
        val subNodeNames = state.subscriptions.flatMap { sub -> sub.nodes.map { it.name } }
        val allTargets = (localNames + subNodeNames).distinct()
        if (allTargets.isEmpty()) {
            showError("Нет серверов для проверки")
            return
        }

        btnPingAll.isEnabled = false
        pingAllProgress.visibility = View.VISIBLE
        localNames.forEach { profileAdapter.setPinging(it, true) }
        state.subscriptions.forEach { subscriptionAdapter.setPinging(it.id, true) }

        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            try {
                val results = ProxyLatencyTester.measureAll(ctx, state, allTargets)
                val stored = results.mapValues { (_, res) -> res.toStored() }

                val localUpdates = localNames.associateWith { name ->
                    stored[name] ?: StoredPingResult(delayMs = -1, error = "Нет ответа")
                }
                store.saveProfilePings(localUpdates)

                for (sub in state.subscriptions) {
                    val subMap = sub.nodes.associate { node ->
                        node.name to (stored[node.name] ?: StoredPingResult(delayMs = -1, error = "Нет ответа"))
                    }
                    store.updateSubscriptionPingResults(sub.id, subMap)
                }

                val okCount = results.values.count { it is ProxyLatencyTester.PingResult.Success }
                showMessage("HTTP GET-пинг: доступны $okCount/${results.size}")
            } catch (e: Exception) {
                AppLogger.ping("Ошибка массового HTTP GET-пинга: ${e.message}", e)
                showError("Ошибка пинга: ${e.message}")
            } finally {
                localNames.forEach { profileAdapter.setPinging(it, false) }
                state.subscriptions.forEach { subscriptionAdapter.setPinging(it.id, false) }
                pingAllProgress.visibility = View.GONE
                btnPingAll.isEnabled = true
            }
        }
    }

    private fun pingSingleProfile(item: ProfileCardItem) {
        val ctx = requireContext()
        profileAdapter.setPinging(item.id, true)
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            try {
                val res = ProxyLatencyTester.measureSingle(ctx, currentState, item.id)
                store.saveProfilePings(mapOf(item.id to res.toStored()))
                when (res) {
                    is ProxyLatencyTester.PingResult.Success ->
                        showMessage("${item.displayName}: ${res.delayMs} ms")
                    is ProxyLatencyTester.PingResult.Error ->
                        showError("${item.displayName}: ${res.reason}")
                }
            } catch (e: Exception) {
                AppLogger.ping("Ошибка пинга «${item.displayName}»: ${e.message}", e)
                showError("Ошибка пинга: ${e.message}")
            } finally {
                profileAdapter.setPinging(item.id, false)
            }
        }
    }

    private fun pingSingleSubscriptionNode(sub: SubscriptionProfile, node: SubscriptionNode) {
        val ctx = requireContext()
        subscriptionAdapter.setNodePinging(sub.id, node.name, true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = ProxyLatencyTester.measureSingle(ctx, currentState, node.name)
                store.updateSubscriptionPingResults(sub.id, mapOf(node.name to res.toStored()))
                when (res) {
                    is ProxyLatencyTester.PingResult.Success ->
                        showMessage("${node.name}: ${res.delayMs} ms")
                    is ProxyLatencyTester.PingResult.Error ->
                        showError("${node.name}: ${res.reason}")
                }
            } catch (e: Exception) {
                AppLogger.ping("Ошибка пинга узла «${node.name}»: ${e.message}", e)
                showError("Ошибка пинга: ${e.message}")
            } finally {
                subscriptionAdapter.setNodePinging(sub.id, node.name, false)
            }
        }
    }

    private fun pingSubscription(sub: SubscriptionProfile) {
        val ctx = requireContext()
        subscriptionAdapter.setPinging(sub.id, true)
        subscriptionAdapter.expand(sub.id)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val results = SubscriptionManager.measurePings(ctx, currentState, sub)
                store.updateSubscriptionPingResults(sub.id, results)
                val okCount = results.values.count { (it.delayMs ?: -1) > 0 }
                showMessage("Пинг «${sub.title}»: $okCount/${results.size} доступны")
            } catch (e: Exception) {
                AppLogger.ping("Ошибка замера пинга «${sub.title}»: ${e.message}", e)
                showError("Ошибка замера пинга: ${e.message}")
            } finally {
                subscriptionAdapter.setPinging(sub.id, false)
            }
        }
    }

    private fun refreshSubscription(sub: SubscriptionProfile) {
        val ctx = requireContext()
        warpProgressContainer.visibility = View.VISIBLE
        warpProgressBar.isIndeterminate = true
        warpProgressText.text = "Обновление подписки «${sub.title}»..."
        viewLifecycleOwner.lifecycleScope.launch {
            val res = SubscriptionManager.fetchSubscription(
                context = ctx,
                rawUrl = sub.url,
                existingId = sub.id,
                existingTitle = sub.title,
            )
            warpProgressContainer.visibility = View.GONE
            warpProgressBar.isIndeterminate = false
            if (res.isSuccess) {
                val updatedSub = res.getOrThrow()
                store.addOrUpdateSubscription(updatedSub)
                WarpProfileSync.syncProfile(ctx, store.getState())
                applyPingCooldownUi()
                showMessage("Подписка «${updatedSub.title}» обновлена (${updatedSub.nodes.size} серв.)")
            } else {
                val err = res.exceptionOrNull()
                AppLogger.system("Ошибка обновления подписки «${sub.title}»: ${err?.message}", err)
                showError("Ошибка обновления «${sub.title}»: ${err?.message}")
            }
        }
    }

    private fun openSubscriptionCabinet(sub: SubscriptionProfile) {
        val url = sub.webPageUrl?.takeIf { it.isNotBlank() } ?: sub.supportUrl?.takeIf { it.isNotBlank() }
        if (url == null) {
            showError("Провайдер не передал ссылку на личный кабинет или поддержку")
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            showError("Не удалось открыть ссылку: ${it.message}")
        }
    }

    private fun confirmDeleteSubscription(sub: SubscriptionProfile) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Удалить подписку «${sub.title}»?")
            .setMessage("Все ${sub.nodes.size} серверов этой подписки будут удалены из конфигурации.")
            .setPositiveButton("Удалить") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    store.removeSubscription(sub.id)
                    WarpProfileSync.syncProfile(requireContext(), store.getState())
                    applyPingCooldownUi()
                    AppLogger.system("Подписка «${sub.title}» удалена")
                    showMessage("Подписка «${sub.title}» удалена")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun applyPingCooldownUi() {
        val rem = ProxyLatencyTester.remainingCooldownMs()
        if (rem <= 0L || !::btnPingAll.isInitialized) return
        pingCooldownJob?.cancel()
        pingCooldownJob = viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            btnPingAll.isEnabled = false
            btnPingAll.alpha = 0.5f
            delay(rem)
            if (isAdded) {
                btnPingAll.isEnabled = pingAllProgress.visibility != View.VISIBLE
                btnPingAll.alpha = 1f
            }
        }
    }

    private fun buildExportFilename(item: ProfileCardItem): String {
        return when {
            item.isWarpDme -> "miga_warp_dme.conf"
            item.isWarp -> "miga_warp.conf"
            item.isProton && item.displayName.equals("Proton-WG", ignoreCase = true) -> "miga_proton.conf"
            else -> {
                val slug = item.displayName.lowercase(Locale.US)
                    .replace(Regex("[^a-z0-9._-]+"), "_")
                    .trim('_', '.')
                    .ifEmpty { "profile" }
                val ext = if (item.isUriProfile) "txt" else "conf"
                "miga_$slug.$ext"
            }
        }
    }

    private fun switchEndpointPort(item: ProfileCardItem, newPort: Int) {
        val ctx = requireContext()
        AppLogger.ui("Главная: смена порта «${item.displayName}» на $newPort")
        val updatedConf = runCatching {
            Amnezia31Patcher.updateEndpointPort(item.confContent, newPort)
        }.getOrElse {
            AppLogger.system("Ошибка смены порта «${item.displayName}»: ${it.message}", it)
            showError("Не удалось сменить порт: ${it.message}")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            if (item.isWarpDme) {
                store.saveWarpDmeConf(
                    conf = updatedConf,
                    patchMode = item.patchMode,
                    source = "Порт WARP-DME $newPort",
                )
                AppLogger.warp("Порт WARP-DME изменён на $newPort")
            } else if (item.isWarp) {
                store.saveAutoWarpConf(
                    conf = updatedConf,
                    patchMode = item.patchMode,
                    source = "Порт WARP $newPort",
                )
                AppLogger.warp("Порт Auto-WARP изменён на $newPort")
            } else {
                val existing = currentState.importedProfiles.firstOrNull { it.name == item.displayName }
                val origPort = existing?.originalPort ?: Amnezia31Patcher.extractEndpointPort(item.confContent)
                store.addOrUpdateProfile(
                    ImportedWgProfile(
                        name = item.displayName,
                        confContent = updatedConf,
                        kind = existing?.kind ?: if (item.isProton) "proton" else "awg",
                        patchMode = item.patchMode,
                        originalPort = origPort,
                        cascadeViaWarp = existing?.cascadeViaWarp ?: false,
                    ),
                    source = "Порт ${item.displayName} $newPort",
                )
                AppLogger.system("Порт «${item.displayName}» изменён на $newPort")
            }
            WarpProfileSync.syncProfile(ctx, store.getState())
            applyPingCooldownUi()
            showMessage("Порт «${item.displayName}» изменён на $newPort")
        }
    }

    private fun toggleProtonCascade(item: ProfileCardItem, enabled: Boolean) {
        val ctx = requireContext()
        AppLogger.ui("Главная: переключатель «Каскад через WARP-DME» для «${item.displayName}» -> $enabled")
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            store.updateProfileCascade(item.displayName, enabled, source = "Главная")
            val updated = store.getState()
            WarpProfileSync.syncProfile(ctx, updated)
            applyPingCooldownUi()
            val hasWarpDme = !updated.warpDmeConf.isNullOrBlank()
            val msg = when {
                enabled && !hasWarpDme -> "Каскад включён, но сначала создайте WARP-DME для его работы"
                enabled -> "Каскад «${item.displayName}» → WARP-DME включён (MTU 1200)"
                else -> "Каскад «${item.displayName}» выключен (MTU 1280)"
            }
            showMessage(msg)
        }
    }

    private fun showAwgSwitchModeDialog(item: ProfileCardItem) {
        val currentMode = AwgPatchMode.fromId(item.patchMode)
        AppLogger.ui("Открыт диалог смены режима обфускации для «${item.displayName}» (текущий: ${currentMode.shortLabel})")
        showAwgPatchDialog(
            rawConfText = item.confContent,
            defaultName = item.displayName,
            initialMode = currentMode,
            isWarp = item.isWarp,
            isNewImport = false,
            isWarpDme = item.isWarpDme,
        )
    }

    private fun handleConfImport(uriString: String, isProton: Boolean) {
        val uri = Uri.parse(uriString)
        val rawText = runCatching {
            requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrElse {
            showError("Не удалось прочитать файл: ${it.message}")
            return
        }

        if (rawText.isNullOrBlank()) {
            showError("Файл .conf пуст")
            return
        }

        if (runCatching { WgToMihomoConverter.parse(rawText) }.isFailure) {
            val err = runCatching { WgToMihomoConverter.parse(rawText) }.exceptionOrNull()
            showError("Неверный формат WireGuard .conf: ${err?.message}")
            return
        }

        if (isProton) {
            AppLogger.ui("Импорт .conf Proton VPN: открытие диалога выбора режима AWG 3.1")
            showAwgPatchDialog(
                rawConfText = rawText,
                defaultName = "Proton-WG",
                initialMode = AwgPatchMode.QUIC_31,
                isWarp = false,
                isNewImport = true,
            )
            return
        }

        val defaultName = "AmneziaWG"
        val nameInput = EditText(requireContext()).apply {
            setText(defaultName)
            setSelection(text.length)
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Имя профиля AmneziaWG")
            .setMessage("Параметры обфускации будут сохранены без изменений.")
            .setView(nameInput)
            .setPositiveButton("Сохранить") { _, _ ->
                val profileName = nameInput.text.toString().trim().ifEmpty { defaultName }
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    try {
                        store.addOrUpdateProfile(
                            ImportedWgProfile(
                                name = profileName,
                                confContent = rawText,
                                kind = "awg",
                            )
                        )
                        val updated = store.getState()
                        WarpProfileSync.syncProfile(requireContext(), updated)
                        applyPingCooldownUi()
                        AppLogger.system("Импортирован профиль «$profileName» (AmneziaWG)")
                        showMessage("Профиль «$profileName» добавлен")
                    } catch (e: Exception) {
                        AppLogger.system("Ошибка сохранения профиля «$profileName»: ${e.message}", e)
                        showError("Ошибка сохранения профиля: ${e.message}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showAwgPatchDialog(
        rawConfText: String,
        defaultName: String,
        initialMode: AwgPatchMode,
        isWarp: Boolean,
        isNewImport: Boolean,
        isWarpDme: Boolean = false,
    ) {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * density).toInt(), pad, (12 * density).toInt())
        }

        val nameLabel = TextView(ctx).apply {
            text = "Имя профиля"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
        }
        val nameInput = EditText(ctx).apply {
            setText(defaultName)
            setSelection(text.length)
            isEnabled = isNewImport && !isWarp && !isWarpDme
        }
        root.addView(nameLabel)
        root.addView(nameInput)

        val modeLabel = TextView(ctx).apply {
            text = "Режим обфускации AmneziaWG 3.1 / NTC"
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, (10 * density).toInt(), 0, (4 * density).toInt())
        }
        root.addView(modeLabel)

        val modeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val modeRadioMap = linkedMapOf<Int, AwgPatchMode>()
        for (mode in AwgPatchMode.values()) {
            val rb = RadioButton(ctx).apply {
                id = View.generateViewId()
                text = mode.title
                textSize = 13f
                setTextColor(Color.parseColor("#F1F5F9"))
            }
            modeRadioMap[rb.id] = mode
            modeGroup.addView(rb)
            if (mode == initialMode) {
                modeGroup.check(rb.id)
            }
        }
        root.addView(modeGroup)

        val mtuLabel = TextView(ctx).apply {
            text = "MTU"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (8 * density).toInt(), 0, (2 * density).toInt())
        }
        val mtuGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val rbMtu1280 = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = "1280 (AWG 3.1 / Рекомендуемый)"
            textSize = 12.5f
            setTextColor(Color.parseColor("#F1F5F9"))
        }
        val rbMtu1380 = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = "1380 (Стандартный)"
            textSize = 12.5f
            setTextColor(Color.parseColor("#F1F5F9"))
        }
        mtuGroup.addView(rbMtu1280)
        mtuGroup.addView(rbMtu1380)
        val initialMtu = extractField(rawConfText, "MTU")?.toIntOrNull()
        mtuGroup.check(if (initialMtu == 1380) rbMtu1380.id else rbMtu1280.id)
        root.addView(mtuLabel)
        root.addView(mtuGroup)

        val hexLabel = TextView(ctx).apply {
            text = "Hex-дамп (минимум 64 hex-символа / 32 байта):"
            textSize = 12f
            setTextColor(Color.parseColor("#00F5D4"))
            setPadding(0, (8 * density).toInt(), 0, (2 * density).toInt())
        }
        val hexInput = EditText(ctx).apply {
            hint = "Вставьте hex-байты (--from-hex), пробелы и : очистятся"
            minLines = 3
            maxLines = 5
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val hexContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (initialMode == AwgPatchMode.CUSTOM_HEX) View.VISIBLE else View.GONE
            addView(hexLabel)
            addView(hexInput)
        }
        root.addView(hexContainer)

        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            addView(root)
        }

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            val chosen = modeRadioMap[checkedId] ?: AwgPatchMode.QUIC_31
            val isHex = chosen == AwgPatchMode.CUSTOM_HEX
            hexContainer.visibility = if (isHex) View.VISIBLE else View.GONE
            if (isHex) {
                scroll.post {
                    scroll.smoothScrollTo(0, hexContainer.bottom)
                    hexInput.requestFocus()
                }
            }
        }

        val title = when {
            isWarpDme -> "Режим обфускации WARP-DME"
            isWarp -> "Режим обфускации Auto-WARP"
            isNewImport -> "Фикс Proton VPN (AmneziaWG 3.1)"
            else -> "Сменить режим «$defaultName»"
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(if (isNewImport) "Импорт и фикс" else "Применить", null)
            .setNegativeButton("Отмена") { _, _ ->
                AppLogger.ui("Закрыт диалог режима обфускации для «$defaultName» (Отмена)")
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosenMode = modeRadioMap[modeGroup.checkedRadioButtonId] ?: AwgPatchMode.QUIC_31
                val chosenMtu = if (mtuGroup.checkedRadioButtonId == rbMtu1380.id) 1380 else 1280
                val rawHex = hexInput.text?.toString().orEmpty()
                if (chosenMode == AwgPatchMode.CUSTOM_HEX) {
                    val validation = Amnezia31Patcher.validateCustomHex(rawHex)
                    if (validation.isFailure) {
                        hexInput.error = validation.exceptionOrNull()?.message
                        scroll.post { scroll.smoothScrollTo(0, hexContainer.bottom) }
                        return@setOnClickListener
                    }
                }
                val profileName = nameInput.text.toString().trim().ifEmpty { defaultName }
                val patchedResult = runCatching {
                    Amnezia31Patcher.patch(
                        confText = rawConfText,
                        mode = chosenMode,
                        mtuOverride = chosenMtu,
                        customHex = rawHex,
                    )
                }
                if (patchedResult.isFailure) {
                    showError("Ошибка патчинга .conf: ${patchedResult.exceptionOrNull()?.message}")
                    return@setOnClickListener
                }
                val finalConf = patchedResult.getOrThrow()
                AppLogger.ui("Выбран режим ${chosenMode.shortLabel} (MTU=$chosenMtu) для «$profileName»")
                dialog.dismiss()

                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    try {
                        if (isWarpDme) {
                            store.saveWarpDmeConf(
                                conf = finalConf,
                                patchMode = chosenMode.id,
                                source = "Режим ${chosenMode.shortLabel}",
                            )
                            AppLogger.warp("WARP-DME: применён режим ${chosenMode.shortLabel} (MTU=$chosenMtu)")
                        } else if (isWarp) {
                            store.saveAutoWarpConf(
                                conf = finalConf,
                                patchMode = chosenMode.id,
                                source = "Режим ${chosenMode.shortLabel}",
                            )
                            AppLogger.warp("Auto-WARP: применён режим ${chosenMode.shortLabel} (MTU=$chosenMtu)")
                        } else {
                            val existingProfile = currentState.importedProfiles
                                .firstOrNull { it.name == profileName }
                            val existingOrigPort = existingProfile?.originalPort
                                ?: Amnezia31Patcher.extractEndpointPort(rawConfText)
                            store.addOrUpdateProfile(
                                ImportedWgProfile(
                                    name = profileName,
                                    confContent = finalConf,
                                    kind = "proton",
                                    patchMode = chosenMode.id,
                                    originalPort = existingOrigPort,
                                    cascadeViaWarp = existingProfile?.cascadeViaWarp ?: false,
                                )
                            )
                            AppLogger.system("Proton «$profileName»: применён режим ${chosenMode.shortLabel} (MTU=$chosenMtu)")
                        }
                        val updated = store.getState()
                        WarpProfileSync.syncProfile(ctx, updated)
                        applyPingCooldownUi()
                        showMessage("«$profileName»: режим ${chosenMode.shortLabel} применён")
                    } catch (e: Exception) {
                        AppLogger.system("Ошибка сохранения «$profileName»: ${e.message}", e)
                        showError("Ошибка сохранения профиля: ${e.message}")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showConfDialog(item: ProfileCardItem) {
        val textView = TextView(requireContext()).apply {
            text = item.confContent
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(36, 24, 36, 24)
        }
        val hScroll = HorizontalScrollView(requireContext()).apply { addView(textView) }
        val vScroll = ScrollView(requireContext()).apply { addView(hScroll) }

        val ext = if (item.isUriProfile) "" else ".conf"
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${item.displayName}$ext")
            .setView(vScroll)
            .setPositiveButton("Скопировать") { _, _ ->
                val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(item.displayName, item.confContent))
                showMessage("Конфиг скопирован в буфер обмена")
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun confirmDeleteProfile(item: ProfileCardItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Удалить «${item.displayName}»?")
            .setMessage("Профиль будет удалён из базы, а конфиг Mihomo пересобран.")
            .setPositiveButton("Удалить") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
                    try {
                        when {
                            item.isWarpDme -> store.clearWarpDmeConf()
                            item.isWarp -> store.clearAutoWarpConf()
                            item.isUriProfile -> store.removeUriProfile(item.displayName)
                            else -> store.removeProfile(item.displayName)
                        }
                        val updated = store.getState()
                        WarpProfileSync.syncProfile(requireContext(), updated)
                        applyPingCooldownUi()
                        AppLogger.system("Профиль «${item.displayName}» удалён")
                        showMessage("Профиль «${item.displayName}» удалён")
                    } catch (e: Exception) {
                        AppLogger.system("Ошибка удаления профиля «${item.displayName}»: ${e.message}", e)
                        showError("Ошибка удаления: ${e.message}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun fetchExternalIp(manual: Boolean = false, silent: Boolean = false) {
        if (!vpnRunning && !manual) {
            fetchIpJob?.cancel()
            fetchIpJob = null
            txtExternalIp.text = "IP: Ожидание подключения"
            txtExternalIp.setTextColor(Color.parseColor("#CBD5E1"))
            return
        }
        fetchIpJob?.cancel()
        if (!silent) {
            txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
            txtExternalIp.text = "IP: определяется..."
        }
        val useMihomoProxy = vpnRunning
        fetchIpJob = viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val url = URL("https://api.ipify.org")
                    val conn = if (useMihomoProxy) {
                        val proxy = java.net.Proxy(
                            java.net.Proxy.Type.HTTP,
                            java.net.InetSocketAddress("127.0.0.1", 7890)
                        )
                        url.openConnection(proxy) as HttpURLConnection
                    } else {
                        url.openConnection() as HttpURLConnection
                    }.apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                    }
                    try {
                        conn.inputStream.bufferedReader().use { it.readText().trim() }
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            if (!vpnRunning && !manual) return@launch
            if (result.isSuccess) {
                val ip = result.getOrThrow()
                txtExternalIp.setTextColor(Color.parseColor("#E2E8F0"))
                txtExternalIp.text = "IP: $ip"
                if (vpnRunning) {
                    store.saveLastExternalIp(ip, "ExternalIP")
                }
            } else if (!silent || currentState.lastExternalIp.isNullOrBlank()) {
                txtExternalIp.setTextColor(Color.parseColor("#FCA5A5"))
                txtExternalIp.text = "IP: ошибка (${result.exceptionOrNull()?.message ?: "нет сети"})"
            }
        }
    }

    private fun extractField(conf: String, key: String): String? {
        for (line in conf.lineSequence()) {
            val clean = line.substringBefore('#').trim()
            val eq = clean.indexOf('=')
            if (eq > 0 && clean.substring(0, eq).trim().equals(key, ignoreCase = true)) {
                return clean.substring(eq + 1).trim()
            }
        }
        return null
    }

    private fun toggleSubscriptionCascade(sub: SubscriptionProfile, enabled: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val state = store.getState()
            if (enabled && state.autoWarpConf.isNullOrBlank()) {
                showError("Сначала создайте Auto-WARP (1 клик) для работы каскада")
                store.updateSubscriptionCascade(sub.id, false, "UI")
                return@launch
            }
            store.updateSubscriptionCascade(sub.id, enabled, "UI")
            val updated = store.getState()
            runCatching {
                WarpProfileSync.syncProfile(requireContext(), updated)
            }
            showMessage(
                if (enabled) "Подписка «${sub.title}»: каскад через Auto-WARP включён"
                else "Подписка «${sub.title}»: каскад через Auto-WARP отключён"
            )
        }
    }

    private fun diagnoseProfileItem(item: ProfileCardItem) {
        val ctx = context ?: return
        val state = currentState
        val (server, port, sni) = if (item.isUriProfile) {
            val u = state.uriProfiles.firstOrNull { it.name == item.id }
            if (u != null) {
                Triple(u.server, u.port, ProxyUriParser.extractSni(u.yamlBlock))
            } else {
                showError("Не удалось определить адрес сервера для ${item.displayName}")
                return
            }
        } else {
            val ep = extractField(item.confContent, "Endpoint")
            val parsed = ep?.let { raw ->
                val lastColon = raw.lastIndexOf(':')
                if (lastColon > 0) {
                    val h = raw.substring(0, lastColon).trim().removeSurrounding("[", "]")
                    val p = raw.substring(lastColon + 1).trim().toIntOrNull() ?: 2408
                    h to p
                } else null
            }
            if (parsed != null) {
                Triple(parsed.first, parsed.second, null)
            } else {
                showError("Не удалось извлечь Endpoint для ${item.displayName}")
                return
            }
        }

        showMessage("Диагностика ${item.displayName}: DNS → TCP → TLS → GET...")
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val report = ServerDiagnostics.run(
                context = ctx,
                state = store.getState(),
                targetName = item.id,
                protocol = item.protocolTag,
                server = server,
                port = port,
                sni = sni,
            )
            if (!isAdded) return@launch
            val cascadeAction: (() -> Unit)? = if (item.isProton && !item.cascadeViaWarp) {
                { toggleProtonCascade(item, true) }
            } else {
                null
            }
            ServerDiagnostics.showReportDialog(requireContext(), report, cascadeAction)
        }
    }

    private fun diagnoseSubscriptionNode(sub: SubscriptionProfile, node: SubscriptionNode) {
        val ctx = context ?: return
        val sni = ProxyUriParser.extractSni(node.yamlBlock)
        showMessage("Диагностика ${node.name}: DNS → TCP → TLS → GET...")
        viewLifecycleOwner.lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val report = ServerDiagnostics.run(
                context = ctx,
                state = store.getState(),
                targetName = node.name,
                protocol = node.protocol,
                server = node.server,
                port = node.port,
                sni = sni,
            )
            if (!isAdded) return@launch
            val cascadeAction: (() -> Unit)? = if (!sub.cascadeViaWarpDme) {
                { toggleSubscriptionCascade(sub, true) }
            } else {
                null
            }
            ServerDiagnostics.showReportDialog(requireContext(), report, cascadeAction)
        }
    }

    private fun showMessage(msg: String) {
        view?.let {
            val sb = Snackbar.make(it, msg, Snackbar.LENGTH_SHORT)
            activity?.findViewById<View>(R.id.floatingNavCard)?.let { anchor -> sb.anchorView = anchor }
            sb.show()
        }
    }

    private fun showError(msg: String) {
        view?.let {
            val sb = Snackbar.make(it, msg, Snackbar.LENGTH_LONG)
            activity?.findViewById<View>(R.id.floatingNavCard)?.let { anchor -> sb.anchorView = anchor }
            sb.show()
        }
    }
}
