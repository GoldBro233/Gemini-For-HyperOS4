package top.goldbro.gemini4hyper.ui

import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import top.goldbro.gemini4hyper.AssistBridgeClient
import top.goldbro.gemini4hyper.Constants
import top.goldbro.gemini4hyper.ModuleConfig
import top.goldbro.gemini4hyper.ModuleConfig.GestureAction
import top.goldbro.gemini4hyper.R
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.XposedService
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.window.WindowDialog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Native HyperOS MIUIX Compose settings screen backed by libxposed API 102 RemotePreferences.
 */
class SettingsActivity : ComponentActivity() {

    companion object {
        private const val HOT_RELOAD_TIMEOUT_MS = 3000L
        private const val LAUNCHER_ALIAS_CLASS =
            "top.goldbro.gemini4hyper.ui.SettingsLauncherAlias"
        /** Key and gesture functions that HyperOS runs by starting XiaoAi. */
        private val XIAOAI_FUNCTIONS =
            setOf("launch_voice_assistant", "launch_xiaoai_screen_identification", "launch_ai_memory")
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
                SettingsApp(activity = this, isDark = isDark)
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

    /** Everything that keeps Gemini or Circle to Search from working, empty when all is well. */
    internal fun findProblems(service: XposedService, needsGoogleAssistant: Boolean): List<String> {
        val problems = mutableListOf<String>()
        val missing = Constants.REQUIRED_SCOPE.toSet() - service.scope.toSet()
        val loaded = runsInSystemServer(service)
        if (missing.isNotEmpty()) {
            problems += getString(R.string.problem_scope, missing.joinToString("\n"))
        } else if (!loaded) {
            problems += getString(R.string.problem_not_loaded)
        }
        if (googleAppVersion() == null) {
            problems += getString(R.string.problem_no_google_app)
        }
        // system_server is what switches the assistant, so before it loads the module this is no news.
        if (needsGoogleAssistant && loaded) {
            val assistant = Settings.Secure.getString(contentResolver, Constants.SECURE_VOICE_INTERACT)
            if (assistant != Constants.GSB_ASSIST_SERVICE) {
                problems += getString(R.string.problem_assistant)
            }
        }
        return problems
    }

    /** False from installing the module until the restart that loads it into system_server. */
    private fun runsInSystemServer(service: XposedService): Boolean =
        service.runningTargets.any {
            it.uid == Process.SYSTEM_UID &&
                (it.state == HookedTarget.State.UP_TO_DATE || it.state == HookedTarget.State.RELOADING)
        }

    /** Whether the phone uses gestures, with a gesture line, rather than navigation buttons. */
    internal fun usesGestureNavigation(): Boolean =
        Settings.Global.getInt(contentResolver, "force_fsg_nav_bar", 0) != 0

    /**
     * Why HyperOS does not hand a long press of the gesture line or home button to XiaoAi, or null
     * if it does. The module can only take over what XiaoAi would receive.
     */
    @StringRes
    internal fun findNavigationBarProblem(): Int? {
        if (!usesGestureNavigation()) {
            return R.string.home_key_long_press_off.takeUnless { startsXiaoAi("long_press_home_key") }
        }
        val longPress = Settings.Secure.getString(contentResolver, "NavLongPress")
        return when {
            Settings.Global.getInt(contentResolver, "hide_gesture_line", 0) != 0 ->
                R.string.navigation_bar_hidden
            // Unset means the default, which is XiaoAi. Its functions are all named VoiceAssistant*.
            longPress != null && !longPress.startsWith("VoiceAssistant") ->
                R.string.navigation_bar_long_press_off
            else -> null
        }
    }

    @StringRes
    internal fun findTwoFingerProblem(): Int? =
        R.string.two_finger_off.takeUnless { startsXiaoAi("two_gesture_long_press") }

    @StringRes
    internal fun findThreeFingerProblem(): Int? =
        R.string.three_finger_off.takeUnless { startsXiaoAi("three_gesture_up") }

    private fun startsXiaoAi(gesture: String): Boolean =
        Settings.System.getString(contentResolver, gesture) in XIAOAI_FUNCTIONS

    internal fun googleAppVersion(): String? = try {
        packageManager.getPackageInfo(Constants.GSB_PKG, 0).versionName.orEmpty().substringBefore(".ve")
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    internal fun triggerHotReloadAll(service: XposedService, onBusyChanged: (Boolean) -> Unit) {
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

    internal fun triggerSelfTest(circleToSearch: Boolean, onBusyChanged: (Boolean) -> Unit) {
        onBusyChanged(true)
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
            runOnUiThread { onBusyChanged(false) }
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

internal data class SettingsUiState(
    val moduleEnabled: Boolean = ModuleConfig.DEFAULT_MODULE_ENABLED,
    val powerKeyEnabled: Boolean = ModuleConfig.DEFAULT_POWER_KEY_ENABLED,
    val allowLockscreen: Boolean = ModuleConfig.DEFAULT_ALLOW_LOCKSCREEN,
    val longPressMs: Int = ModuleConfig.DEFAULT_POWER_LONG_PRESS_MS,
    val powerMenuMs: Int = ModuleConfig.DEFAULT_POWER_MENU_MS,
    val hapticEnabled: Boolean = ModuleConfig.DEFAULT_HAPTIC_ENABLED,
    val voiceEntriesEnabled: Boolean = ModuleConfig.DEFAULT_VOICE_ENTRIES_ENABLED,
    val navigationBarAction: GestureAction = ModuleConfig.DEFAULT_NAVIGATION_BAR_ACTION,
    val twoFingerAction: GestureAction = ModuleConfig.DEFAULT_TWO_FINGER_ACTION,
    val threeFingerEnabled: Boolean = ModuleConfig.DEFAULT_THREE_FINGER_ENABLED,
    val spoofEnabled: Boolean = ModuleConfig.DEFAULT_SPOOF_ENABLED,
    val verboseLogging: Boolean = ModuleConfig.DEFAULT_VERBOSE_LOGGING
) {
    val geminiEnabled
        get() = moduleEnabled && (powerKeyEnabled || voiceEntriesEnabled || threeFingerEnabled ||
            navigationBarAction == GestureAction.GEMINI || twoFingerAction == GestureAction.GEMINI)

    val circleToSearchEnabled
        get() = moduleEnabled && (navigationBarAction == GestureAction.CIRCLE_TO_SEARCH ||
            twoFingerAction == GestureAction.CIRCLE_TO_SEARCH)

    companion object {
        fun readFrom(prefs: SharedPreferences) = SettingsUiState(
            moduleEnabled = prefs.getBoolean(
                ModuleConfig.KEY_MODULE_ENABLED, ModuleConfig.DEFAULT_MODULE_ENABLED
            ),
            powerKeyEnabled = prefs.getBoolean(
                ModuleConfig.KEY_POWER_KEY_ENABLED, ModuleConfig.DEFAULT_POWER_KEY_ENABLED
            ),
            allowLockscreen = prefs.getBoolean(
                ModuleConfig.KEY_ALLOW_LOCKSCREEN, ModuleConfig.DEFAULT_ALLOW_LOCKSCREEN
            ),
            longPressMs = ModuleConfig.readPowerLongPressMs(prefs),
            powerMenuMs = ModuleConfig.readPowerMenuMs(prefs),
            hapticEnabled = prefs.getBoolean(
                ModuleConfig.KEY_HAPTIC_ENABLED, ModuleConfig.DEFAULT_HAPTIC_ENABLED
            ),
            voiceEntriesEnabled = prefs.getBoolean(
                ModuleConfig.KEY_VOICE_ENTRIES_ENABLED, ModuleConfig.DEFAULT_VOICE_ENTRIES_ENABLED
            ),
            navigationBarAction = ModuleConfig.readGestureAction(
                prefs, ModuleConfig.KEY_NAVIGATION_BAR_ACTION, ModuleConfig.DEFAULT_NAVIGATION_BAR_ACTION
            ),
            twoFingerAction = ModuleConfig.readGestureAction(
                prefs, ModuleConfig.KEY_TWO_FINGER_ACTION, ModuleConfig.DEFAULT_TWO_FINGER_ACTION
            ),
            threeFingerEnabled = prefs.getBoolean(
                ModuleConfig.KEY_THREE_FINGER_ENABLED, ModuleConfig.DEFAULT_THREE_FINGER_ENABLED
            ),
            spoofEnabled = prefs.getBoolean(
                ModuleConfig.KEY_SPOOF_ENABLED, ModuleConfig.DEFAULT_SPOOF_ENABLED
            ),
            verboseLogging = prefs.getBoolean(
                ModuleConfig.KEY_VERBOSE_LOGGING, ModuleConfig.DEFAULT_VERBOSE_LOGGING
            )
        )
    }
}

@Composable
private fun SettingsApp(activity: SettingsActivity, isDark: Boolean) {
    var service by remember { mutableStateOf<XposedService?>(null) }
    var prefs by remember { mutableStateOf<SharedPreferences?>(null) }
    var prefsError by remember { mutableStateOf<String?>(null) }
    var config by remember { mutableStateOf(SettingsUiState()) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    // Kept here because leaving the advanced screen does not end a test or reload.
    var busy by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val listener = XposedServiceBridge.Listener { bound ->
            activity.runOnUiThread {
                val result = bound?.let {
                    runCatching { it.getRemotePreferences(Constants.PREFS_GROUP) }
                }
                service = bound
                prefs = result?.getOrNull()
                prefsError = result?.exceptionOrNull()?.toString()
                prefs?.let { config = SettingsUiState.readFrom(it) }
            }
        }
        XposedServiceBridge.addListener(listener)
        onDispose { XposedServiceBridge.removeListener(listener) }
    }

    val edit: (SharedPreferences.Editor.() -> Unit) -> Unit = { change ->
        prefs?.let {
            it.edit().apply(change).apply()
            config = SettingsUiState.readFrom(it)
        }
    }

    if (showAdvanced) {
        BackHandler { showAdvanced = false }
        AdvancedScreen(
            activity = activity,
            service = service.takeIf { prefs != null },
            busy = busy,
            onBusyChanged = { busy = it },
            config = config,
            edit = edit,
            onReset = {
                prefs?.let {
                    ModuleConfig.resetToDefaults(it)
                    config = SettingsUiState.readFrom(it)
                }
            },
            onBack = { showAdvanced = false }
        )
    } else {
        MainScreen(
            activity = activity,
            isDark = isDark,
            service = service,
            prefsError = prefsError,
            connected = prefs != null,
            config = config,
            edit = edit,
            onOpenAdvanced = { showAdvanced = true }
        )
    }
}

@Composable
private fun MainScreen(
    activity: SettingsActivity,
    isDark: Boolean,
    service: XposedService?,
    prefsError: String?,
    connected: Boolean,
    config: SettingsUiState,
    edit: (SharedPreferences.Editor.() -> Unit) -> Unit,
    onOpenAdvanced: () -> Unit
) {
    val moduleOn = connected && config.moduleEnabled
    val powerKeyOn = moduleOn && config.powerKeyEnabled
    val resumeCount = rememberResumeCount()
    val gestureNavigation = remember(resumeCount) { activity.usesGestureNavigation() }
    val navigationBarProblem = remember(resumeCount) { activity.findNavigationBarProblem() }
    val twoFingerProblem = remember(resumeCount) { activity.findTwoFingerProblem() }
    val threeFingerProblem = remember(resumeCount) { activity.findThreeFingerProblem() }

    SettingsPage(title = stringResource(R.string.app_name)) {
        StatusCard(activity, isDark, service, prefsError, config)
        Spacer(modifier = Modifier.height(12.dp))
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.pref_module_enabled),
                summary = stringResource(R.string.pref_module_enabled_desc),
                checked = config.moduleEnabled,
                enabled = connected,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_MODULE_ENABLED, it) } }
            )
        }

        SmallTitle(text = stringResource(R.string.section_power_key))
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.pref_power_key_enabled),
                summary = stringResource(R.string.pref_power_key_enabled_desc),
                checked = config.powerKeyEnabled,
                enabled = moduleOn,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_POWER_KEY_ENABLED, it) } }
            )
            DurationSlider(
                title = stringResource(R.string.pref_long_press_ms),
                valueMs = config.longPressMs,
                minMs = ModuleConfig.MIN_POWER_LONG_PRESS_MS,
                maxMs = ModuleConfig.MAX_POWER_LONG_PRESS_MS,
                stepMs = 50,
                enabled = powerKeyOn,
                onValueCommitted = { edit { putInt(ModuleConfig.KEY_POWER_LONG_PRESS_MS, it) } }
            )
            DurationSlider(
                title = stringResource(R.string.pref_power_menu_ms),
                valueMs = config.powerMenuMs,
                minMs = ModuleConfig.MIN_POWER_MENU_MS,
                maxMs = ModuleConfig.MAX_POWER_MENU_MS,
                stepMs = 100,
                enabled = powerKeyOn,
                onValueCommitted = { edit { putInt(ModuleConfig.KEY_POWER_MENU_MS, it) } }
            )
            SwitchPreference(
                title = stringResource(R.string.pref_allow_lockscreen),
                summary = stringResource(R.string.pref_allow_lockscreen_summary),
                checked = config.allowLockscreen,
                enabled = powerKeyOn,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_ALLOW_LOCKSCREEN, it) } }
            )
        }

        SmallTitle(text = stringResource(R.string.section_other_entries))
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.pref_voice_entries),
                summary = stringResource(R.string.pref_voice_entries_desc),
                checked = config.voiceEntriesEnabled,
                enabled = moduleOn,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_VOICE_ENTRIES_ENABLED, it) } }
            )
            GesturePreference(
                title = if (gestureNavigation) R.string.pref_navigation_bar else R.string.pref_home_key,
                action = config.navigationBarAction,
                problem = navigationBarProblem,
                enabled = moduleOn,
                onSelected = { edit { putString(ModuleConfig.KEY_NAVIGATION_BAR_ACTION, it.name) } }
            )
            GesturePreference(
                title = R.string.pref_two_finger,
                action = config.twoFingerAction,
                problem = twoFingerProblem,
                enabled = moduleOn,
                onSelected = { edit { putString(ModuleConfig.KEY_TWO_FINGER_ACTION, it.name) } }
            )
            SwitchPreference(
                title = stringResource(R.string.pref_three_finger),
                summary = stringResource(threeFingerProblem ?: R.string.pref_three_finger_desc),
                checked = config.threeFingerEnabled,
                enabled = moduleOn && threeFingerProblem == null,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_THREE_FINGER_ENABLED, it) } }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.pref_haptic_enabled),
                checked = config.hapticEnabled,
                enabled = connected && config.geminiEnabled,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_HAPTIC_ENABLED, it) } }
            )
            ArrowPreference(
                title = stringResource(R.string.section_advanced),
                onClick = onOpenAdvanced
            )
        }
    }
}

/** Chooses what a gesture opens, or shows the [problem] that keeps it from reaching the module. */
@Composable
private fun GesturePreference(
    @StringRes title: Int,
    action: GestureAction,
    @StringRes problem: Int?,
    enabled: Boolean,
    onSelected: (GestureAction) -> Unit
) {
    WindowDropdownPreference(
        // In the order of GestureAction.
        items = listOf(
            stringResource(R.string.gesture_gemini),
            stringResource(R.string.gesture_cs),
            stringResource(R.string.gesture_system)
        ),
        selectedIndex = action.ordinal,
        title = stringResource(title),
        summary = problem?.let { stringResource(it) },
        enabled = enabled && problem == null,
        onSelectedIndexChange = { onSelected(GestureAction.entries[it]) }
    )
}

@Composable
private fun AdvancedScreen(
    activity: SettingsActivity,
    service: XposedService?,
    busy: Boolean,
    onBusyChanged: (Boolean) -> Unit,
    config: SettingsUiState,
    edit: (SharedPreferences.Editor.() -> Unit) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit
) {
    var hideIcon by remember { mutableStateOf(activity.isLauncherIconHidden()) }
    var confirmReset by remember { mutableStateOf(false) }
    val connected = service != null

    SettingsPage(title = stringResource(R.string.section_advanced), onBack = onBack) {
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.pref_spoof_enabled),
                summary = stringResource(R.string.pref_spoof_enabled_desc),
                checked = config.spoofEnabled,
                enabled = connected && config.moduleEnabled,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_SPOOF_ENABLED, it) } }
            )
            SwitchPreference(
                title = stringResource(R.string.pref_hide_launcher_icon),
                summary = stringResource(R.string.pref_hide_launcher_icon_desc),
                checked = hideIcon,
                onCheckedChange = {
                    activity.setLauncherIconHidden(it)
                    hideIcon = activity.isLauncherIconHidden()
                }
            )
        }

        SmallTitle(text = stringResource(R.string.section_troubleshooting))
        SettingsCard {
            ArrowPreference(
                title = stringResource(R.string.action_test_gemini),
                enabled = connected && !busy && config.geminiEnabled,
                onClick = { activity.triggerSelfTest(circleToSearch = false, onBusyChanged) }
            )
            ArrowPreference(
                title = stringResource(R.string.action_test_cs),
                enabled = connected && !busy && config.circleToSearchEnabled,
                onClick = { activity.triggerSelfTest(circleToSearch = true, onBusyChanged) }
            )
            ArrowPreference(
                title = stringResource(R.string.action_hot_reload),
                summary = stringResource(R.string.action_hot_reload_desc),
                enabled = connected && !busy,
                onClick = { service?.let { activity.triggerHotReloadAll(it, onBusyChanged) } }
            )
            SwitchPreference(
                title = stringResource(R.string.pref_verbose_logging),
                summary = stringResource(R.string.pref_verbose_logging_desc),
                checked = config.verboseLogging,
                enabled = connected,
                onCheckedChange = { edit { putBoolean(ModuleConfig.KEY_VERBOSE_LOGGING, it) } }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        SettingsCard {
            ArrowPreference(
                title = stringResource(R.string.action_reset_defaults),
                enabled = connected,
                onClick = { confirmReset = true }
            )
        }
    }

    WindowDialog(
        show = confirmReset,
        title = stringResource(R.string.action_reset_defaults),
        summary = stringResource(R.string.reset_confirm),
        onDismissRequest = { confirmReset = false }
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                text = stringResource(android.R.string.cancel),
                onClick = { confirmReset = false },
                modifier = Modifier.weight(1f)
            )
            TextButton(
                text = stringResource(R.string.action_reset),
                onClick = {
                    confirmReset = false
                    onReset()
                    Toast.makeText(activity, R.string.toast_reset_done, Toast.LENGTH_SHORT).show()
                },
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Changes on every resume, to read again what may change while this screen is in the background. */
@Composable
private fun rememberResumeCount(): Int {
    var count by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        count++
        onPauseOrDispose {}
    }
    return count
}

/** Changes whenever the system assistant does, which system_server also does on its own. */
@Composable
private fun rememberAssistantChangeCount(activity: SettingsActivity): Int {
    var count by remember { mutableIntStateOf(0) }
    DisposableEffect(activity) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                count++
            }
        }
        activity.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Constants.SECURE_VOICE_INTERACT), false, observer
        )
        onDispose { activity.contentResolver.unregisterContentObserver(observer) }
    }
    return count
}

private class ModuleStatus(val framework: String, val problems: List<String>)

/** How long system_server gets to switch the assistant before a wrong one counts as a problem. */
private const val ASSISTANT_SWITCH_MS = 1000L

@Composable
private fun StatusCard(
    activity: SettingsActivity,
    isDark: Boolean,
    service: XposedService?,
    prefsError: String?,
    config: SettingsUiState
) {
    val resumeCount = rememberResumeCount()
    val assistantChangeCount = rememberAssistantChangeCount(activity)
    // Off takes effect at once, so that turning it back on right away waits again.
    val geminiSettled by produceState(config.geminiEnabled, config.geminiEnabled) {
        if (config.geminiEnabled) delay(ASSISTANT_SWITCH_MS)
        value = config.geminiEnabled
    }
    val needsGoogleAssistant = config.geminiEnabled && geminiSettled
    val status = remember(service, needsGoogleAssistant, resumeCount, assistantChangeCount) {
        try {
            service?.let {
                ModuleStatus(
                    "${it.frameworkName} ${it.frameworkVersion}",
                    activity.findProblems(it, needsGoogleAssistant)
                )
            }
        } catch (_: XposedService.ServiceException) {
            // LSPosed went away before onServiceDied reported it.
            null
        }
    }

    val ok = if (isDark) Color(0xFF36D167) else Color(0xFF26A44E)
    val warning = if (isDark) Color(0xFFFFB21D) else Color(0xFFC38000)
    val (color, title, detail) = when {
        status == null -> Triple(
            warning,
            stringResource(R.string.status_inactive),
            stringResource(R.string.status_inactive_desc)
        )
        prefsError != null -> Triple(warning, stringResource(R.string.status_prefs_error), prefsError)
        !config.moduleEnabled -> Triple(
            MiuixTheme.colorScheme.onSurfaceVariantSummary,
            stringResource(R.string.status_disabled),
            stringResource(R.string.status_disabled_desc)
        )
        status.problems.isNotEmpty() -> Triple(
            warning, stringResource(R.string.status_problem), status.problems.joinToString("\n")
        )
        else -> Triple(
            ok,
            stringResource(R.string.status_ok),
            stringResource(
                R.string.status_ok_desc,
                status.framework,
                activity.googleAppVersion().orEmpty()
            )
        )
    }

    SettingsCard {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(color))
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.headline1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface
                )
                Text(
                    text = detail,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

@Composable
private fun SettingsPage(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                                contentDescription = stringResource(R.string.action_back),
                                tint = MiuixTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(
                    PaddingValues(
                        top = innerPadding.calculateTopPadding() + 8.dp,
                        bottom = innerPadding.calculateBottomPadding() + 28.dp
                    )
                ),
            content = content
        )
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        content = content
    )
}

/** Shows the value while dragging and saves it once when released. */
@Composable
private fun DurationSlider(
    title: String,
    valueMs: Int,
    minMs: Int,
    maxMs: Int,
    stepMs: Int,
    enabled: Boolean,
    onValueCommitted: (Int) -> Unit
) {
    var dragged by remember(valueMs) { mutableFloatStateOf(valueMs.toFloat()) }
    // Read from the state on every call: a tap changes and commits before recomposition.
    fun snapped() = (dragged / stepMs).roundToInt() * stepMs
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.headline1,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    MiuixTheme.colorScheme.onSurface
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                },
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.value_seconds, snapped() / 1000f),
                style = MiuixTheme.textStyles.body2,
                color = if (enabled) {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                }
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Slider(
            value = dragged,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                // Snapping back to the saved value does not reset the state by itself.
                dragged = snapped().toFloat()
                onValueCommitted(snapped())
            },
            valueRange = minMs.toFloat()..maxMs.toFloat(),
            enabled = enabled
        )
    }
}
