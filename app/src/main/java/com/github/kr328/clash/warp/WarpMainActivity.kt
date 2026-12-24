package com.github.kr328.clash.warp

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.github.kr328.clash.R
import com.github.kr328.clash.warp.ui.AppleGlassPhysics
import com.github.kr328.clash.warp.ui.AppleLiquidTabBar
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class WarpMainActivity : AppCompatActivity() {

    private val homeFragment by lazy { HomeFragment() }
    private val routingFragment by lazy { RoutingFragment() }
    private val byeDpiFragment by lazy { ByeDpiFragment() }
    private val settingsFragment by lazy { SettingsFragment() }

    private var activeTag = TAG_HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        val store = WarpPreferencesStore(applicationContext)
        val initialState = runCatching { runBlocking { store.getState() } }
            .getOrDefault(WarpAppState())
        AppLogger.setEnabled(initialState.loggingEnabled)
        if (initialState.tgProxyEnabled) {
            LocalTgProxyServer.start()
        }
        applyThemeMode(initialState.appThemeMode)

        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_warp_main)
        SubscriptionUpdateWorker.schedulePeriodic(applicationContext)

        val isDark = AppleGlassPhysics.isNightMode(this)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        val ambientGlowView: View = findViewById(R.id.ambientGlowView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ambientGlowView.setRenderEffect(
                RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP)
            )
        }

        val liquidTabBar: AppleLiquidTabBar = findViewById(R.id.floatingNavCard)
        val fragmentContainer: View = findViewById(R.id.fragmentContainer)
        ViewCompat.setOnApplyWindowInsetsListener(fragmentContainer) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, 0)
            val params = liquidTabBar.layoutParams as? android.widget.FrameLayout.LayoutParams
            if (params != null) {
                val baseMargin = (12 * resources.displayMetrics.density).toInt()
                params.bottomMargin = baseMargin + sysBars.bottom
                liquidTabBar.layoutParams = params
            }
            insets
        }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, TAG_SETTINGS).hide(settingsFragment)
                .add(R.id.fragmentContainer, byeDpiFragment, TAG_BYEDPI).hide(byeDpiFragment)
                .add(R.id.fragmentContainer, routingFragment, TAG_ROUTING).hide(routingFragment)
                .add(R.id.fragmentContainer, homeFragment, TAG_HOME)
                .commit()
        } else {
            activeTag = savedInstanceState.getString(STATE_ACTIVE_TAG, TAG_HOME)
        }

        val initialIndex = when (activeTag) {
            TAG_ROUTING -> 1
            TAG_BYEDPI -> 2
            TAG_SETTINGS -> 3
            else -> 0
        }

        liquidTabBar.setTabs(
            items = listOf(
                AppleLiquidTabBar.TabItem(R.id.nav_home, "Главная", R.drawable.ic_nav_home),
                AppleLiquidTabBar.TabItem(R.id.nav_routing, "Маршруты", R.drawable.ic_nav_routing),
                AppleLiquidTabBar.TabItem(R.id.nav_byedpi, "ByeByeDPI", R.drawable.ic_bolt_byedpi),
                AppleLiquidTabBar.TabItem(R.id.nav_settings, "Настройки", R.drawable.ic_nav_settings),
            ),
            initialIndex = initialIndex,
        ) { itemId ->
            val targetTag = when (itemId) {
                R.id.nav_home -> TAG_HOME
                R.id.nav_routing -> TAG_ROUTING
                R.id.nav_byedpi -> TAG_BYEDPI
                R.id.nav_settings -> TAG_SETTINGS
                else -> TAG_HOME
            }
            switchTab(targetTag)
        }

        if (savedInstanceState == null) {
            checkForUpdatesInBackground()
        }
    }

    private fun checkForUpdatesInBackground() {
        lifecycleScope.launch(AppLogger.uiExceptionHandler) {
            val result = AppUpdateChecker.checkForUpdate(this@WarpMainActivity, force = false)
            if (result is AppUpdateChecker.CheckResult.UpdateAvailable && !isFinishing && !isDestroyed) {
                val store = WarpPreferencesStore(this@WarpMainActivity)
                AppUpdateChecker.showUpdateDialog(this@WarpMainActivity, result.info) {
                    lifecycleScope.launch {
                        store.saveDismissedUpdateVersion(result.info.latestVersion)
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_TAG, activeTag)
    }

    private fun switchTab(targetTag: String) {
        if (targetTag == activeTag) return
        AppLogger.ui("Переход на вкладку: $activeTag -> $targetTag")
        val fm = supportFragmentManager
        val current: Fragment? = fm.findFragmentByTag(activeTag)
        val target: Fragment? = fm.findFragmentByTag(targetTag)
        val tx = fm.beginTransaction()
        if (!AppleGlassPhysics.isReducedMotion(this)) {
            tx.setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
        }
        if (current != null) tx.hide(current)
        if (target != null) tx.show(target)
        tx.commit()
        activeTag = targetTag
    }

    fun navigateToRouting() {
        findViewById<AppleLiquidTabBar>(R.id.floatingNavCard)?.selectIndex(1, notify = true)
    }

    companion object {
        private const val TAG_HOME = "tab_home"
        private const val TAG_ROUTING = "tab_routing"
        private const val TAG_BYEDPI = "tab_byedpi"
        private const val TAG_SETTINGS = "tab_settings"
        private const val STATE_ACTIVE_TAG = "active_tag"

        fun applyThemeMode(mode: String) {
            val nightMode = when (mode) {
                WarpAppState.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                WarpAppState.THEME_SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
            if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
                AppCompatDelegate.setDefaultNightMode(nightMode)
            }
        }
    }
}
