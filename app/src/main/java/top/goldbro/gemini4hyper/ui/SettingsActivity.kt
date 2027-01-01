package top.goldbro.gemini4hyper.ui

import android.app.Application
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import top.goldbro.gemini4hyper.AssistBridgeClient
import top.goldbro.gemini4hyper.Constants
import top.goldbro.gemini4hyper.GestureAvailability
import top.goldbro.gemini4hyper.ModuleConfig
import top.goldbro.gemini4hyper.ModuleConfig.GestureAction
import top.goldbro.gemini4hyper.R
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Native HyperOS MIUIX Compose settings screen backed by libxposed API 102 RemotePreferences.
 */
class SettingsActivity : ComponentActivity() {

    companion object {
        private const val LAUNCHER_ALIAS_CLASS =
            "top.goldbro.gemini4hyper.ui.SettingsLauncherAlias"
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

    internal fun setLauncherIconHidden(hide: Boolean): Boolean = runCatching {
        val cn = ComponentName(this, LAUNCHER_ALIAS_CLASS)
        val state = if (hide) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        packageManager.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
    }.onFailure { err ->
        Toast.makeText(this, err.message ?: err.toString(), Toast.LENGTH_SHORT).show()
    }.isSuccess
}

/** A test or reload belongs to the settings task, not to one instance of the activity. */
internal class SettingsTasks(private val app: Application) : AndroidViewModel(app) {
    var busy by mutableStateOf(false)
        private set

    private fun runTask(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                action()
            } finally {
                busy = false
            }
        }
    }

    fun triggerHotReloadAll(service: XposedService) = runTask {
        val targets = withContext(Dispatchers.IO) {
            try {
                service.runningTargets
            } catch (_: UnsupportedOperationException) {
                null
            } catch (_: XposedService.ServiceException) {
                emptyList()
            }
        }
        if (targets == null) {
            Toast.makeText(app, R.string.problem_framework_version, Toast.LENGTH_LONG).show()
            return@runTask
        }
        if (targets.isEmpty()) {
            Toast.makeText(app, R.string.toast_hot_reload_none, Toast.LENGTH_SHORT).show()
            return@runTask
        }
        val total = targets.size
        val results = Channel<Boolean>(total)
        var done = 0
        var ok = 0
        withTimeoutOrNull(3000L) {
            withContext(Dispatchers.IO) {
                for (target in targets) {
                    try {
                        service.hotReloadModule(target, null) { _, result ->
                            results.trySend(result.status() == HotReloadResult.Status.SUCCEEDED)
                        }
                    } catch (_: RuntimeException) {
                        // The framework can reject a target that exited after the snapshot.
                        results.trySend(false)
                    }
                }
            }
            repeat(total) {
                if (results.receive()) ok++
                done++
            }
        }
        val msg = if (done < total) {
            app.getString(R.string.toast_hot_reload_partial, ok, total, total - done)
        } else {
            app.getString(R.string.toast_hot_reload_result, ok, total)
        }
        Toast.makeText(app, msg, if (done < total) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    fun triggerSelfTest(action: Int) = runTask {
        val error = withContext(Dispatchers.IO) {
            try {
                if (AssistBridgeClient.invokeSelfTestViaBinder(action)) null else "returned false"
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }
        if (error != null) {
            Toast.makeText(app, app.getString(R.string.toast_test_failed, error), Toast.LENGTH_SHORT).show()
        }
    }
}

internal data class SettingsUiState(
    val gestures: GestureAvailability,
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
    // Keep the selected actions intact when HyperOS temporarily stops sending a gesture.
    private fun hasGesture(action: GestureAction) =
        (gestures.navigation && navigationBarAction == action) ||
            (gestures.twoFinger && twoFingerAction == action)

    val geminiEnabled
        get() = moduleEnabled && (powerKeyEnabled || voiceEntriesEnabled ||
            (gestures.threeFinger && threeFingerEnabled) || hasGesture(GestureAction.GEMINI))

    val circleToSearchEnabled
        get() = moduleEnabled && hasGesture(GestureAction.CIRCLE_TO_SEARCH)

    companion object {
        fun readFrom(prefs: SharedPreferences, gestures: GestureAvailability) = SettingsUiState(
            gestures = gestures,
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
    val resolver = activity.application.contentResolver
    var config by remember { mutableStateOf(SettingsUiState(GestureAvailability.read(resolver))) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    val tasks = remember(activity) { ViewModelProvider(activity)[SettingsTasks::class.java] }
    val scope = rememberCoroutineScope()

    LifecycleResumeEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                config = config.copy(gestures = GestureAvailability.read(resolver))
            }
        }
        GestureAvailability.observe(resolver, observer)
        observer.onChange(false)
        onPauseOrDispose { resolver.unregisterContentObserver(observer) }
    }

    DisposableEffect(Unit) {
        val listener = XposedServiceBridge.Listener { bound ->
            scope.launch(Dispatchers.Main.immediate) {
                val result = bound?.let {
                    runCatching { it.getRemotePreferences(Constants.PREFS_GROUP) }
                }
                service = bound
                prefs = result?.getOrNull()
                prefsError = result?.exceptionOrNull()?.toString()
                prefs?.let { config = SettingsUiState.readFrom(it, config.gestures) }
            }
        }
        XposedServiceBridge.addListener(listener)
        onDispose { XposedServiceBridge.removeListener(listener) }
    }

    val edit: (SharedPreferences.Editor.() -> Unit) -> Unit = { change ->
        prefs?.let {
            it.edit().apply(change).apply()
            config = SettingsUiState.readFrom(it, config.gestures)
        }
    }

    if (showAdvanced) {
        BackHandler { showAdvanced = false }
        AdvancedScreen(
            activity = activity,
            service = service.takeIf { prefs != null },
            tasks = tasks,
            config = config,
            edit = edit,
            onReset = {
                prefs?.let {
                    ModuleConfig.resetToDefaults(it)
                    config = SettingsUiState.readFrom(it, config.gestures)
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
            busy = tasks.busy,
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
    busy: Boolean,
    config: SettingsUiState,
    edit: (SharedPreferences.Editor.() -> Unit) -> Unit,
    onOpenAdvanced: () -> Unit
) {
    val moduleOn = connected && config.moduleEnabled
    val powerKeyOn = moduleOn && config.powerKeyEnabled
    val gestures = config.gestures
    val navigationBarProblem = when {
        gestures.navigation -> null
        !gestures.gestureNavigation -> R.string.home_key_long_press_off
        gestures.lineHidden -> R.string.navigation_bar_hidden
        else -> R.string.navigation_bar_long_press_off
    }

    SettingsPage(title = stringResource(R.string.app_name)) {
        StatusCard(activity.application, isDark, service, prefsError, config, busy)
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
                title = if (gestures.gestureNavigation) R.string.pref_navigation_bar else R.string.pref_home_key,
                action = config.navigationBarAction,
                problem = navigationBarProblem,
                enabled = moduleOn,
                onSelected = { edit { putString(ModuleConfig.KEY_NAVIGATION_BAR_ACTION, it.name) } }
            )
            GesturePreference(
                title = R.string.pref_two_finger,
                action = config.twoFingerAction,
                problem = R.string.two_finger_off.takeUnless { gestures.twoFinger },
                enabled = moduleOn,
                onSelected = { edit { putString(ModuleConfig.KEY_TWO_FINGER_ACTION, it.name) } }
            )
            SwitchPreference(
                title = stringResource(R.string.pref_three_finger),
                summary = stringResource(
                    if (gestures.threeFinger) R.string.pref_three_finger_desc else R.string.three_finger_off
                ),
                checked = config.threeFingerEnabled,
                enabled = moduleOn && gestures.threeFinger,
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
    tasks: SettingsTasks,
    config: SettingsUiState,
    edit: (SharedPreferences.Editor.() -> Unit) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit
) {
    var hideIcon by remember { mutableStateOf(activity.isLauncherIconHidden()) }
    var confirmReset by remember { mutableStateOf(false) }
    val connected = service != null
    val busy = tasks.busy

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
                    if (activity.setLauncherIconHidden(it)) hideIcon = it
                }
            )
        }

        SmallTitle(text = stringResource(R.string.section_troubleshooting))
        SettingsCard {
            ArrowPreference(
                title = stringResource(R.string.action_test_gemini),
                enabled = connected && !busy && config.geminiEnabled,
                onClick = { tasks.triggerSelfTest(AssistBridgeClient.SELF_TEST_GEMINI) }
            )
            ArrowPreference(
                title = stringResource(R.string.action_test_cs),
                enabled = connected && !busy && config.circleToSearchEnabled,
                onClick = { tasks.triggerSelfTest(AssistBridgeClient.SELF_TEST_CIRCLE_TO_SEARCH) }
            )
            ArrowPreference(
                title = stringResource(R.string.action_hot_reload),
                summary = stringResource(R.string.action_hot_reload_desc),
                enabled = connected && !busy,
                onClick = { service?.let(tasks::triggerHotReloadAll) }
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
                    if (connected) {
                        onReset()
                        if (activity.setLauncherIconHidden(false)) {
                            hideIcon = false
                            Toast.makeText(activity, R.string.toast_reset_done, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private class ModuleStatus(@StringRes val title: Int, val detail: String)

private const val SYNC_POLL_MS = 250L
private const val SYNC_TIMEOUT_MS = 3000L
private const val ASSISTANT_SWITCH_MS = 1000L

/** Allow the remote preference notification to arrive, then wait for an actual apply result. */
private suspend fun syncProblem(app: Application, service: XposedService, needsAssistant: Boolean): Int? {
    for (elapsed in SYNC_POLL_MS..SYNC_TIMEOUT_MS step SYNC_POLL_MS) {
        delay(SYNC_POLL_MS)
        val targets = service.runningTargets
        if (targets.none { it.uid == Process.SYSTEM_UID && it.state == HookedTarget.State.UP_TO_DATE }) {
            if (targets.any { it.uid == Process.SYSTEM_UID && it.state == HookedTarget.State.RELOADING }) {
                continue
            }
            return R.string.problem_not_loaded
        }
        val sync = try {
            AssistBridgeClient.getSyncStatus()
        } catch (_: Exception) {
            return R.string.problem_sync_unknown
        }
        when (sync) {
            AssistBridgeClient.SYNC_PENDING -> continue
            AssistBridgeClient.SYNC_FAILED -> return R.string.problem_sync_failed
            AssistBridgeClient.SYNC_OK -> {
                if (!needsAssistant) return null
                val assistant = Settings.Secure.getString(app.contentResolver, Constants.SECURE_VOICE_INTERACT)
                if (assistant == Constants.GSB_ASSIST_SERVICE) return null
                // A previous OK can race a new request to switch the assistant to Google.
                if (elapsed >= ASSISTANT_SWITCH_MS) return R.string.problem_assistant
            }
            else -> return R.string.problem_sync_unknown
        }
    }
    return R.string.problem_sync_unknown
}

private suspend fun readStatus(
    app: Application,
    service: XposedService,
    config: SettingsUiState
): ModuleStatus {
    val problems = mutableListOf<String>()
    val missing = Constants.REQUIRED_SCOPE.filterNot(service.scope::contains)
    if (missing.isNotEmpty()) {
        problems += app.getString(R.string.problem_scope, missing.joinToString("\n"))
    }
    syncProblem(app, service, config.geminiEnabled)?.let { problems += app.getString(it) }
    var version = ""
    if (config.moduleEnabled) {
        try {
            val google = app.packageManager.getPackageInfo(Constants.GSB_PKG, 0)
            if (google.applicationInfo?.enabled != true) {
                problems += app.getString(R.string.problem_google_app_disabled)
            }
            version = google.versionName.orEmpty().substringBefore(".ve")
        } catch (_: PackageManager.NameNotFoundException) {
            problems += app.getString(R.string.problem_no_google_app)
        }
        if (config.circleToSearchEnabled && !config.spoofEnabled) {
            problems += app.getString(R.string.problem_spoof_disabled)
        }
    }
    return when {
        problems.isNotEmpty() -> ModuleStatus(R.string.status_problem, problems.joinToString("\n"))
        !config.moduleEnabled -> ModuleStatus(R.string.status_disabled, app.getString(R.string.status_disabled_desc))
        else -> ModuleStatus(
            R.string.status_ok,
            app.getString(R.string.status_ok_desc, "${service.frameworkName} ${service.frameworkVersion}", version)
        )
    }
}

@Composable
private fun StatusCard(
    app: Application,
    isDark: Boolean,
    service: XposedService?,
    prefsError: String?,
    config: SettingsUiState,
    busy: Boolean
) {
    var revision by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(app) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                revision++
            }
        }
        app.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Constants.SECURE_VOICE_INTERACT), false, observer
        )
        revision++
        onPauseOrDispose { app.contentResolver.unregisterContentObserver(observer) }
    }

    // Replace the previous result immediately: neither success nor a warning carries over to a new config.
    val status = when {
        service == null -> ModuleStatus(R.string.status_inactive, stringResource(R.string.status_inactive_desc))
        prefsError != null -> ModuleStatus(R.string.status_prefs_error, prefsError)
        busy -> null
        else -> key(service, config, revision) {
            val result by produceState<ModuleStatus?>(null) {
                value = withContext(Dispatchers.IO) {
                    try {
                        readStatus(app, service, config)
                    } catch (_: UnsupportedOperationException) {
                        ModuleStatus(R.string.status_problem, app.getString(R.string.problem_framework_version))
                    } catch (_: XposedService.ServiceException) {
                        ModuleStatus(R.string.status_inactive, app.getString(R.string.status_inactive_desc))
                    }
                }
            }
            result
        }
    }
    val title = stringResource(status?.title ?: R.string.status_checking)
    val detail = status?.detail ?: stringResource(R.string.status_checking_desc)
    val color = when (status?.title) {
        null, R.string.status_disabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        R.string.status_ok -> if (isDark) Color(0xFF36D167) else Color(0xFF26A44E)
        else -> if (isDark) Color(0xFFFFB21D) else Color(0xFFC38000)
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
