package io.github.fulu2778.geminimi.ui

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.fulu2778.geminimi.AssistBridgeClient
import io.github.fulu2778.geminimi.Constants
import io.github.fulu2778.geminimi.ModuleConfig
import io.github.fulu2778.geminimi.R
import io.github.libxposed.service.XposedService
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Native HyperOS MIUIX Compose settings screen backed by libxposed API 102 RemotePreferences.
 */
class SettingsActivity : ComponentActivity() {

    companion object {
        private const val STEP_LONG_PRESS_MS = 50
        private const val STEP_POWER_MENU_MS = 250
        private const val STEP_FLOATY_DELAY_MS = 10
        private const val HOT_RELOAD_TIMEOUT_MS = 3000L
        private const val LAUNCHER_ALIAS_CLASS =
            "io.github.fulu2778.geminimi.ui.SettingsLauncherAlias"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.enableEdgeToEdge(window)
        setContent {
            val isDark = isSystemInDarkTheme()
            DisposableEffect(isDark) {
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.isAppearanceLightStatusBars = !isDark
                insetsController.isAppearanceLightNavigationBars = !isDark
                onDispose {}
            }
            val controller = remember(isDark) {
                ThemeController(
                    colorSchemeMode = if (isDark) ColorSchemeMode.Dark else ColorSchemeMode.Light,
                    isDark = isDark
                )
            }
            MiuixTheme(controller = controller) {
                GeminiSettingsScreen(activity = this, isDark = isDark)
            }
        }
    }

    internal fun isLauncherIconHidden(): Boolean = runCatching {
        val cn = ComponentName(this, LAUNCHER_ALIAS_CLASS)
        packageManager.getComponentEnabledSetting(cn) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }.getOrDefault(false)

    internal fun setLauncherIconHidden(hide: Boolean) {
        runCatching {
            val cn = ComponentName(this, LAUNCHER_ALIAS_CLASS)
            val state = if (hide) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
            packageManager.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
        }.onFailure { err ->
            Toast.makeText(this, err.message ?: err.toString(), Toast.LENGTH_SHORT).show()
        }
    }

    internal fun buildDiagnosticsLines(service: XposedService?): List<String> {
        val lines = mutableListOf<String>()
        if (service != null) {
            try {
                val scope = service.scope.toSet()
                val missing = Constants.REQUIRED_SCOPE.filter { it !in scope }
                if (missing.isEmpty()) {
                    lines += getString(
                        R.string.diag_scope_ok,
                        Constants.REQUIRED_SCOPE.size,
                        Constants.REQUIRED_SCOPE.size
                    )
                } else {
                    lines += getString(R.string.diag_scope_missing, missing.joinToString(", "))
                }
            } catch (_: Throwable) {
            }
            try {
                val count = service.runningTargets.size
                lines += getString(R.string.diag_targets, count)
            } catch (_: Throwable) {
            }
        }
        try {
            val vis = Settings.Secure.getString(contentResolver, Constants.SECURE_VOICE_INTERACT)
            lines += if (Constants.GSB_ASSIST_SERVICE == vis) {
                getString(R.string.diag_assistant_google)
            } else {
                getString(R.string.diag_assistant_other, vis ?: "null")
            }
        } catch (_: Throwable) {
        }
        try {
            val pi = packageManager.getPackageInfo(Constants.GSB_PKG, 0)
            lines += getString(
                R.string.diag_gsa_installed,
                pi.versionName ?: pi.longVersionCode.toString()
            )
        } catch (_: Throwable) {
            lines += getString(R.string.diag_gsa_missing)
        }
        return lines
    }

    internal fun triggerHotReloadAll(
        service: XposedService?,
        onBusyChanged: (Boolean) -> Unit,
        onFinished: () -> Unit
    ) {
        if (service == null) return
        val targets = runCatching { service.runningTargets }.getOrNull()
        if (targets.isNullOrEmpty()) {
            Toast.makeText(this, R.string.toast_hot_reload_none, Toast.LENGTH_SHORT).show()
            return
        }
        onBusyChanged(true)
        val total = targets.size
        val completed = AtomicInteger(0)
        val succeeded = AtomicInteger(0)
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())

        val finishAction = Runnable {
            if (!finished.compareAndSet(false, true)) return@Runnable
            if (isFinishing || isDestroyed) return@Runnable
            onBusyChanged(false)
            onFinished()
            val done = completed.get()
            val ok = succeeded.get()
            val msg = if (done < total) {
                getString(R.string.toast_hot_reload_partial, ok, total, total - done)
            } else {
                getString(R.string.toast_hot_reload_result, ok, total)
            }
            Toast.makeText(
                this,
                msg,
                if (done < total) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            ).show()
        }
        mainHandler.postDelayed(finishAction, HOT_RELOAD_TIMEOUT_MS)

        for (target in targets) {
            try {
                service.hotReloadModule(target, null) { _, result ->
                    if (result.status() == io.github.libxposed.service.HotReloadResult.Status.SUCCEEDED) {
                        succeeded.incrementAndGet()
                    }
                    if (completed.incrementAndGet() >= total) {
                        mainHandler.removeCallbacks(finishAction)
                        runOnUiThread(finishAction)
                    }
                }
            } catch (_: Throwable) {
                if (completed.incrementAndGet() >= total) {
                    mainHandler.removeCallbacks(finishAction)
                    runOnUiThread(finishAction)
                }
            }
        }
    }

    internal fun triggerSelfTest(circleToSearch: Boolean) {
        Thread({
            try {
                val action = if (circleToSearch) {
                    AssistBridgeClient.SELF_TEST_CIRCLE_TO_SEARCH
                } else {
                    AssistBridgeClient.SELF_TEST_GEMINI
                }
                val ok = AssistBridgeClient.invokeSelfTestViaBinder(action)
                if (!ok) {
                    showToast(getString(R.string.toast_test_failed, "returned false"))
                }
            } catch (t: Throwable) {
                showToast(getString(R.string.toast_test_failed, t.message ?: t.toString()))
            }
        }, "GeminiMi-SelfTest").start()
    }

    private fun showToast(msg: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private data class SettingsUiState(
    val powerKeyEnabled: Boolean = ModuleConfig.DEFAULT_POWER_KEY_ENABLED,
    val allowLockscreen: Boolean = ModuleConfig.DEFAULT_ALLOW_LOCKSCREEN,
    val longPressMs: Int = ModuleConfig.DEFAULT_POWER_LONG_PRESS_MS,
    val powerMenuDelayMs: Int = ModuleConfig.DEFAULT_POWER_MENU_DELAY_MS,
    val launchMode: String = ModuleConfig.DEFAULT_FLOATY_LAUNCH_MODE,
    val floatyDelayMs: Int = ModuleConfig.DEFAULT_FLOATY_DELAY_MS,
    val hapticEnabled: Boolean = ModuleConfig.DEFAULT_HAPTIC_ENABLED,
    val takeoverAllShortcuts: Boolean = ModuleConfig.DEFAULT_TAKEOVER_ALL_SHORTCUTS,
    val takeoverBtVoice: Boolean = ModuleConfig.DEFAULT_TAKEOVER_BT_VOICE,
    val guardXiaoAiKeys: Boolean = ModuleConfig.DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS,
    val visWarmupEnabled: Boolean = ModuleConfig.DEFAULT_VIS_WARMUP_ENABLED,
    val csEnabled: Boolean = ModuleConfig.DEFAULT_CS_ENABLED,
    val spoofEnabled: Boolean = ModuleConfig.DEFAULT_SPOOF_ENABLED,
    val spoofProfileId: String = ModuleConfig.DEFAULT_SPOOF_PROFILE,
    val pixelFeaturesEnabled: Boolean = ModuleConfig.DEFAULT_PIXEL_FEATURES_ENABLED,
    val verboseLogging: Boolean = ModuleConfig.DEFAULT_VERBOSE_LOGGING
) {
    companion object {
        fun readFrom(prefs: SharedPreferences): SettingsUiState {
            val longPress = ModuleConfig.clampLongPressMs(
                prefs.getInt(
                    ModuleConfig.KEY_POWER_LONG_PRESS_MS,
                    ModuleConfig.DEFAULT_POWER_LONG_PRESS_MS
                )
            )
            val powerMenu = ModuleConfig.clampPowerMenuDelayMs(
                prefs.getInt(
                    ModuleConfig.KEY_POWER_MENU_DELAY_MS,
                    ModuleConfig.DEFAULT_POWER_MENU_DELAY_MS
                ),
                longPress
            )
            return SettingsUiState(
                powerKeyEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_POWER_KEY_ENABLED,
                    ModuleConfig.DEFAULT_POWER_KEY_ENABLED
                ),
                allowLockscreen = prefs.getBoolean(
                    ModuleConfig.KEY_ALLOW_LOCKSCREEN,
                    ModuleConfig.DEFAULT_ALLOW_LOCKSCREEN
                ),
                longPressMs = longPress,
                powerMenuDelayMs = powerMenu,
                launchMode = ModuleConfig.normalizeLaunchMode(
                    prefs.getString(
                        ModuleConfig.KEY_FLOATY_LAUNCH_MODE,
                        ModuleConfig.DEFAULT_FLOATY_LAUNCH_MODE
                    )
                ),
                floatyDelayMs = ModuleConfig.clampFloatyDelayMs(
                    prefs.getInt(
                        ModuleConfig.KEY_FLOATY_DELAY_MS,
                        ModuleConfig.DEFAULT_FLOATY_DELAY_MS
                    )
                ),
                hapticEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_HAPTIC_ENABLED,
                    ModuleConfig.DEFAULT_HAPTIC_ENABLED
                ),
                takeoverAllShortcuts = prefs.getBoolean(
                    ModuleConfig.KEY_TAKEOVER_ALL_SHORTCUTS,
                    ModuleConfig.DEFAULT_TAKEOVER_ALL_SHORTCUTS
                ),
                takeoverBtVoice = prefs.getBoolean(
                    ModuleConfig.KEY_TAKEOVER_BT_VOICE,
                    ModuleConfig.DEFAULT_TAKEOVER_BT_VOICE
                ),
                guardXiaoAiKeys = prefs.getBoolean(
                    ModuleConfig.KEY_GUARD_XIAOAI_SYSTEM_KEYS,
                    ModuleConfig.DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS
                ),
                visWarmupEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_VIS_WARMUP_ENABLED,
                    ModuleConfig.DEFAULT_VIS_WARMUP_ENABLED
                ),
                csEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_CS_ENABLED,
                    ModuleConfig.DEFAULT_CS_ENABLED
                ),
                spoofEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_SPOOF_ENABLED,
                    ModuleConfig.DEFAULT_SPOOF_ENABLED
                ),
                spoofProfileId = ModuleConfig.resolveProfile(
                    prefs.getString(
                        ModuleConfig.KEY_SPOOF_PROFILE,
                        ModuleConfig.DEFAULT_SPOOF_PROFILE
                    )
                ).id,
                pixelFeaturesEnabled = prefs.getBoolean(
                    ModuleConfig.KEY_PIXEL_FEATURES_ENABLED,
                    ModuleConfig.DEFAULT_PIXEL_FEATURES_ENABLED
                ),
                verboseLogging = prefs.getBoolean(
                    ModuleConfig.KEY_VERBOSE_LOGGING,
                    ModuleConfig.DEFAULT_VERBOSE_LOGGING
                )
            )
        }
    }
}

@Composable
private fun GeminiSettingsScreen(activity: SettingsActivity, isDark: Boolean) {
    var service by remember { mutableStateOf(XposedServiceBridge.getService()) }
    var remotePrefs by remember { mutableStateOf<SharedPreferences?>(null) }
    var prefsError by remember { mutableStateOf<String?>(null) }
    var uiState by remember { mutableStateOf(SettingsUiState()) }
    var hideIcon by remember { mutableStateOf(activity.isLauncherIconHidden()) }
    var hotReloadBusy by remember { mutableStateOf(false) }
    var diagRefreshKey by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        val listener = XposedServiceBridge.Listener { bound ->
            activity.runOnUiThread {
                service = bound
                if (bound == null) {
                    remotePrefs = null
                    prefsError = null
                } else {
                    runCatching { bound.getRemotePreferences(Constants.PREFS_GROUP) }
                        .onSuccess { p ->
                            remotePrefs = p
                            prefsError = null
                            uiState = SettingsUiState.readFrom(p)
                        }
                        .onFailure { e ->
                            remotePrefs = null
                            prefsError = e.message ?: e.toString()
                        }
                }
                diagRefreshKey++
            }
        }
        XposedServiceBridge.addListener(listener)
        onDispose { XposedServiceBridge.removeListener(listener) }
    }

    val connected = remotePrefs != null
    val diagLines = remember(service, diagRefreshKey) {
        activity.buildDiagnosticsLines(service)
    }

    val scrollBehavior = MiuixScrollBehavior()
    val barState = scrollBehavior.state
    val onOverscrollOffset: (Float) -> Unit = remember(barState) {
        { offset -> barState.overscrollOffset = offset }
    }

    val launchModeLabels = listOf(
        stringResource(R.string.launch_mode_vis_plus_floaty),
        stringResource(R.string.launch_mode_vis_only)
    )
    val profileLabels = remember {
        ModuleConfig.DEVICE_PROFILES.map { it.displayName }
    }

    fun editBool(key: String, value: Boolean, update: (SettingsUiState) -> SettingsUiState) {
        val p = remotePrefs ?: return
        uiState = update(uiState)
        p.edit().putBoolean(key, value).apply()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = stringResource(R.string.app_name),
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical(onOffsetChanged = onOverscrollOffset)
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 28.dp
            )
        ) {
            // Card 1: Dashboard & Self-Check
            item(key = "dashboard") {
                val statusColor = when {
                    connected -> if (isDark) Color(0xFF36D167) else Color(0xFF26A44E)
                    else -> if (isDark) Color(0xFFFFB21D) else Color(0xFFC38000)
                }
                val statusTitle = when {
                    service != null && prefsError == null -> stringResource(
                        R.string.status_active,
                        service!!.frameworkName,
                        service!!.frameworkVersion,
                        service!!.apiVersion
                    )
                    prefsError != null -> stringResource(R.string.status_prefs_error, prefsError!!)
                    else -> stringResource(R.string.status_inactive)
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = statusTitle,
                                style = MiuixTheme.textStyles.headline1,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                        }

                        if (diagLines.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            diagLines.forEach { line ->
                                Text(
                                    text = line,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(
                                text = stringResource(R.string.action_hot_reload),
                                onClick = {
                                    activity.triggerHotReloadAll(
                                        service = service,
                                        onBusyChanged = { hotReloadBusy = it },
                                        onFinished = { diagRefreshKey++ }
                                    )
                                },
                                enabled = connected && !hotReloadBusy,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 42.dp,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                text = stringResource(R.string.action_test_gemini),
                                onClick = { activity.triggerSelfTest(circleToSearch = false) },
                                enabled = connected,
                                minHeight = 42.dp,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                text = stringResource(R.string.action_test_cs),
                                onClick = { activity.triggerSelfTest(circleToSearch = true) },
                                enabled = connected,
                                minHeight = 42.dp,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Section 2: Power Key & Gemini Overlay
            item(key = "sec_power_title") {
                SmallTitle(text = stringResource(R.string.section_power_key))
            }
            item(key = "sec_power_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.pref_power_key_enabled),
                        checked = uiState.powerKeyEnabled,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_POWER_KEY_ENABLED, checked) {
                                it.copy(powerKeyEnabled = checked)
                            }
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_allow_lockscreen),
                        summary = stringResource(R.string.pref_allow_lockscreen_desc),
                        checked = uiState.allowLockscreen,
                        enabled = connected && uiState.powerKeyEnabled,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_ALLOW_LOCKSCREEN, checked) {
                                it.copy(allowLockscreen = checked)
                            }
                        }
                    )
                    MiuixSliderPreferenceItem(
                        title = stringResource(R.string.pref_long_press_ms),
                        valueText = stringResource(R.string.value_ms, uiState.longPressMs),
                        value = uiState.longPressMs.toFloat(),
                        valueRange = ModuleConfig.MIN_POWER_LONG_PRESS_MS.toFloat()..
                            ModuleConfig.MAX_POWER_LONG_PRESS_MS.toFloat(),
                        step = 50,
                        enabled = connected && uiState.powerKeyEnabled,
                        onValueChange = { snapped ->
                            val p = remotePrefs ?: return@MiuixSliderPreferenceItem
                            val clampedLong = ModuleConfig.clampLongPressMs(snapped)
                            val clampedMenu = ModuleConfig.clampPowerMenuDelayMs(
                                uiState.powerMenuDelayMs, clampedLong
                            )
                            uiState = uiState.copy(
                                longPressMs = clampedLong,
                                powerMenuDelayMs = clampedMenu
                            )
                            p.edit()
                                .putInt(ModuleConfig.KEY_POWER_LONG_PRESS_MS, clampedLong)
                                .putInt(ModuleConfig.KEY_POWER_MENU_DELAY_MS, clampedMenu)
                                .apply()
                        }
                    )
                    MiuixSliderPreferenceItem(
                        title = stringResource(R.string.pref_power_menu_delay_ms),
                        valueText = stringResource(R.string.value_ms, uiState.powerMenuDelayMs),
                        value = uiState.powerMenuDelayMs.toFloat(),
                        valueRange = ModuleConfig.MIN_POWER_MENU_DELAY_MS.toFloat()..
                            ModuleConfig.MAX_POWER_MENU_DELAY_MS.toFloat(),
                        step = 250,
                        enabled = connected && uiState.powerKeyEnabled,
                        onValueChange = { snapped ->
                            val p = remotePrefs ?: return@MiuixSliderPreferenceItem
                            val clampedMenu = ModuleConfig.clampPowerMenuDelayMs(
                                snapped, uiState.longPressMs
                            )
                            uiState = uiState.copy(powerMenuDelayMs = clampedMenu)
                            p.edit().putInt(ModuleConfig.KEY_POWER_MENU_DELAY_MS, clampedMenu).apply()
                        }
                    )
                    WindowDropdownPreference(
                        title = stringResource(R.string.pref_launch_mode),
                        items = launchModeLabels,
                        selectedIndex = if (uiState.launchMode == ModuleConfig.LAUNCH_MODE_VIS_ONLY) 1 else 0,
                        enabled = connected && uiState.powerKeyEnabled,
                        onSelectedIndexChange = { index ->
                            val p = remotePrefs ?: return@WindowDropdownPreference
                            val mode = if (index == 1) {
                                ModuleConfig.LAUNCH_MODE_VIS_ONLY
                            } else {
                                ModuleConfig.LAUNCH_MODE_VIS_PLUS_FLOATY
                            }
                            uiState = uiState.copy(launchMode = mode)
                            p.edit().putString(ModuleConfig.KEY_FLOATY_LAUNCH_MODE, mode).apply()
                        }
                    )
                    MiuixSliderPreferenceItem(
                        title = stringResource(R.string.pref_floaty_delay_ms),
                        summary = stringResource(R.string.pref_floaty_delay_desc),
                        valueText = stringResource(R.string.value_ms, uiState.floatyDelayMs),
                        value = uiState.floatyDelayMs.toFloat(),
                        valueRange = ModuleConfig.MIN_FLOATY_DELAY_MS.toFloat()..
                            ModuleConfig.MAX_FLOATY_DELAY_MS.toFloat(),
                        step = 10,
                        enabled = connected && uiState.powerKeyEnabled &&
                            uiState.launchMode != ModuleConfig.LAUNCH_MODE_VIS_ONLY,
                        onValueChange = { snapped ->
                            val p = remotePrefs ?: return@MiuixSliderPreferenceItem
                            val clamped = ModuleConfig.clampFloatyDelayMs(snapped)
                            uiState = uiState.copy(floatyDelayMs = clamped)
                            p.edit().putInt(ModuleConfig.KEY_FLOATY_DELAY_MS, clamped).apply()
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_haptic_enabled),
                        checked = uiState.hapticEnabled,
                        enabled = connected && uiState.powerKeyEnabled,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_HAPTIC_ENABLED, checked) {
                                it.copy(hapticEnabled = checked)
                            }
                        }
                    )
                }
            }

            // Section 3: Complete XiaoAi Replacement
            item(key = "sec_takeover_title") {
                SmallTitle(text = stringResource(R.string.section_takeover))
            }
            item(key = "sec_takeover_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.pref_takeover_all_shortcuts),
                        summary = stringResource(R.string.pref_takeover_all_shortcuts_desc),
                        checked = uiState.takeoverAllShortcuts,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_TAKEOVER_ALL_SHORTCUTS, checked) {
                                it.copy(takeoverAllShortcuts = checked)
                            }
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_takeover_bt_voice),
                        summary = stringResource(R.string.pref_takeover_bt_voice_desc),
                        checked = uiState.takeoverBtVoice,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_TAKEOVER_BT_VOICE, checked) {
                                it.copy(takeoverBtVoice = checked)
                            }
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_guard_xiaoai_keys),
                        checked = uiState.guardXiaoAiKeys,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_GUARD_XIAOAI_SYSTEM_KEYS, checked) {
                                it.copy(guardXiaoAiKeys = checked)
                            }
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_vis_warmup),
                        checked = uiState.visWarmupEnabled,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_VIS_WARMUP_ENABLED, checked) {
                                it.copy(visWarmupEnabled = checked)
                            }
                        }
                    )
                }
            }

            // Section 4: Circle to Search & Pixel Experience
            item(key = "sec_cs_title") {
                SmallTitle(text = stringResource(R.string.section_circle_to_search))
            }
            item(key = "sec_cs_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.pref_cs_enabled),
                        checked = uiState.csEnabled,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_CS_ENABLED, checked) {
                                it.copy(csEnabled = checked)
                            }
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_spoof_enabled),
                        summary = stringResource(R.string.pref_spoof_enabled_desc),
                        checked = uiState.spoofEnabled,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_SPOOF_ENABLED, checked) {
                                it.copy(spoofEnabled = checked)
                            }
                        }
                    )
                    WindowDropdownPreference(
                        title = stringResource(R.string.pref_spoof_profile),
                        items = profileLabels,
                        selectedIndex = ModuleConfig.profileIndex(uiState.spoofProfileId),
                        enabled = connected && uiState.spoofEnabled,
                        onSelectedIndexChange = { index ->
                            val p = remotePrefs ?: return@WindowDropdownPreference
                            val id = ModuleConfig.DEVICE_PROFILES
                                .getOrElse(index) { ModuleConfig.DEVICE_PROFILES[0] }.id
                            uiState = uiState.copy(spoofProfileId = id)
                            p.edit().putString(ModuleConfig.KEY_SPOOF_PROFILE, id).apply()
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_pixel_features_enabled),
                        summary = stringResource(R.string.pref_pixel_features_desc),
                        checked = uiState.pixelFeaturesEnabled,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_PIXEL_FEATURES_ENABLED, checked) {
                                it.copy(pixelFeaturesEnabled = checked)
                            }
                        }
                    )
                }
                Text(
                    text = stringResource(R.string.note_spoof_restart),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp)
                )
            }

            // Section 5: App & Maintenance
            item(key = "sec_maint_title") {
                SmallTitle(text = stringResource(R.string.section_diagnostics))
            }
            item(key = "sec_maint_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.pref_hide_launcher_icon),
                        summary = stringResource(R.string.pref_hide_launcher_icon_desc),
                        checked = hideIcon,
                        onCheckedChange = { checked ->
                            hideIcon = checked
                            activity.setLauncherIconHidden(checked)
                        }
                    )
                    SwitchPreference(
                        title = stringResource(R.string.pref_verbose_logging),
                        checked = uiState.verboseLogging,
                        enabled = connected,
                        onCheckedChange = { checked ->
                            editBool(ModuleConfig.KEY_VERBOSE_LOGGING, checked) {
                                it.copy(verboseLogging = checked)
                            }
                        }
                    )
                    ArrowPreference(
                        title = stringResource(R.string.action_reset_defaults),
                        enabled = connected,
                        onClick = {
                            val p = remotePrefs ?: return@ArrowPreference
                            ModuleConfig.resetToDefaults(p)
                            uiState = SettingsUiState.readFrom(p)
                            Toast.makeText(
                                activity as Context,
                                R.string.toast_reset_done,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixSliderPreferenceItem(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Int,
    enabled: Boolean,
    summary: String? = null,
    onValueChange: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.headline1,
                color = if (enabled) {
                    MiuixTheme.colorScheme.onSurface
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                },
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueText,
                style = MiuixTheme.textStyles.body2,
                color = if (enabled) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                }
            )
        }
        if (!summary.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = summary,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = { raw ->
                val snapped = ((raw / step).roundToInt() * step)
                    .coerceIn(valueRange.start.roundToInt(), valueRange.endInclusive.roundToInt())
                onValueChange(snapped)
            },
            valueRange = valueRange,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
