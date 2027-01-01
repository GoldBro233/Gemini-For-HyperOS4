package top.goldbro.gemini4hyper.hooks;

import static top.goldbro.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logError;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Binder;
import android.os.Handler;
import android.os.Process;
import android.provider.Settings;
import android.util.AtomicFile;

import top.goldbro.gemini4hyper.AssistBridgeClient;
import top.goldbro.gemini4hyper.Constants;
import top.goldbro.gemini4hyper.GestureAvailability;
import top.goldbro.gemini4hyper.ModuleConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.json.JSONException;
import org.json.JSONObject;

import io.github.libxposed.api.XposedModule;

/**
 * Applies configuration changes that reach beyond a hook: hands the system assistant settings to
 * Google and back, and restarts the Google App when its spoofed identity changes.
 */
public final class ConfigSync {

    private static final long APPLY_DELAY_MS = 200L;
    private static final Set<String> ENTRY_KEYS = Set.of(
            ModuleConfig.KEY_MODULE_ENABLED, ModuleConfig.KEY_POWER_KEY_ENABLED,
            ModuleConfig.KEY_VOICE_ENTRIES_ENABLED, ModuleConfig.KEY_NAVIGATION_BAR_ACTION,
            ModuleConfig.KEY_TWO_FINGER_ACTION, ModuleConfig.KEY_THREE_FINGER_ENABLED);

    private static final Map<String, String> GOOGLE_SETTINGS = Map.of(
            Constants.SECURE_ASSISTANT, Constants.GSB_ASSIST_SERVICE,
            Constants.SECURE_VOICE_INTERACT, Constants.GSB_ASSIST_SERVICE,
            Constants.SECURE_VOICE_RECOG, Constants.GSB_RECOG_SERVICE);

    /** Settings as they were before the module changed them; exists only while they are changed. */
    private static final AtomicFile BACKUP =
            new AtomicFile(new File("/data/system/geminimi_original_settings.json"));

    private static SharedPreferences sPrefs;
    // SharedPreferences keeps listeners weakly.
    private static SharedPreferences.OnSharedPreferenceChangeListener sListener;
    private static boolean sSpoofEnabled;
    private static Boolean sAppliedGemini;
    private static ContentResolver sResolver;
    private static ContentObserver sGestureObserver;
    private static volatile int sStatus = AssistBridgeClient.SYNC_PENDING;

    static int syncStatus() {
        return sStatus;
    }

    private ConfigSync() {}

    public static void installAtBoot(XposedModule module, ClassLoader cl) {
        try {
            Class<?> systemServer = Class.forName("com.android.server.SystemServer", false, cl);
            for (Method m : systemServer.getDeclaredMethods()) {
                if (!"startOtherServices".equals(m.getName())) continue;
                module.hook(m).intercept(chain -> {
                    Object result = chain.proceed();
                    start(module);
                    return result;
                });
            }
        } catch (Throwable t) {
            logError(module, "SystemServer hook failed", t);
        }
    }

    public static synchronized void start(XposedModule module) {
        installSettingsGuard(module);
        try {
            sSpoofEnabled = ModuleConfig.isSpoofEnabled(module);
            Handler worker = HookUtil.worker();
            Runnable apply = () -> apply(module);
            sResolver = HookUtil.systemContext().getContentResolver();
            sGestureObserver = new ContentObserver(worker) {
                @Override public void onChange(boolean selfChange) {
                    worker.removeCallbacks(apply);
                    apply.run();
                }
            };
            // LSPosed hot reload arrives via a oneway Binder call (PID 0). ContentService
            // silently ignores observers registered under that caller rather than system_server.
            long token = Binder.clearCallingIdentity();
            try {
                GestureAvailability.observe(sResolver, sGestureObserver);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
            sPrefs = module.getRemotePreferences(Constants.PREFS_GROUP);
            sListener = (prefs, key) -> {
                if (key == null || ENTRY_KEYS.contains(key)) {
                    GeminiLauncher.cancelPendingLaunch();
                } else if (!ModuleConfig.KEY_SPOOF_ENABLED.equals(key)) {
                    return;
                }
                sStatus = AssistBridgeClient.SYNC_PENDING;
                worker.removeCallbacks(apply);
                worker.postDelayed(apply, APPLY_DELAY_MS);
            };
            sPrefs.registerOnSharedPreferenceChangeListener(sListener);
            worker.post(apply);
        } catch (Throwable t) {
            sStatus = AssistBridgeClient.SYNC_FAILED;
            logError(module, "config sync failed to start", t);
        }
    }

    public static synchronized void stop() {
        if (sGestureObserver != null) {
            sResolver.unregisterContentObserver(sGestureObserver);
            sGestureObserver = null;
        }
        if (sPrefs != null) {
            sPrefs.unregisterOnSharedPreferenceChangeListener(sListener);
            sPrefs = null;
            sListener = null;
        }
        HookUtil.stopWorker();
    }

    private static void apply(XposedModule module) {
        sStatus = AssistBridgeClient.SYNC_PENDING;
        try {
            Context ctx = HookUtil.systemContext();
            ModuleConfig.updateGestures(GestureAvailability.read(sResolver));
            boolean gemini = ModuleConfig.isGeminiEnabled(module);
            if (sAppliedGemini == null || sAppliedGemini != gemini) {
                if (gemini) {
                    useGoogleSettings(module, sResolver);
                } else {
                    GeminiLauncher.cancelPendingLaunch();
                    restoreSettings(module, sResolver);
                }
                sAppliedGemini = gemini;
            }
            boolean spoofEnabled = ModuleConfig.isSpoofEnabled(module);
            if (spoofEnabled != sSpoofEnabled) {
                sSpoofEnabled = spoofEnabled;
                restartGoogleApp(module, ctx);
            }
            sStatus = AssistBridgeClient.SYNC_OK;
        } catch (Throwable t) {
            sAppliedGemini = null;
            sStatus = AssistBridgeClient.SYNC_FAILED;
            logError(module, "config sync failed", t);
        }
    }

    /** Points the assistant to Google, after saving the original settings. */
    static synchronized void useGoogleSettings(XposedModule module, ContentResolver cr)
            throws IOException, JSONException {
        if (!BACKUP.getBaseFile().exists()) {
            JSONObject original = new JSONObject();
            for (String key : GOOGLE_SETTINGS.keySet()) {
                String value = Settings.Secure.getString(cr, key);
                original.put(key, value != null ? value : JSONObject.NULL);
            }
            writeBackup(original);
            log(module, "original assistant settings saved: " + original);
        }
        for (Map.Entry<String, String> setting : GOOGLE_SETTINGS.entrySet()) {
            if (!setting.getValue().equals(Settings.Secure.getString(cr, setting.getKey()))) {
                writeSetting(cr, setting.getKey(), setting.getValue());
                log(module, setting.getKey() + " set to " + setting.getValue());
            }
        }
    }

    private static synchronized void restoreSettings(XposedModule module, ContentResolver cr)
            throws IOException, JSONException {
        if (!BACKUP.getBaseFile().exists()) return;
        JSONObject original = new JSONObject(
                new String(BACKUP.readFully(), StandardCharsets.UTF_8));
        for (Map.Entry<String, String> setting : GOOGLE_SETTINGS.entrySet()) {
            restoreSetting(cr, original, setting.getKey(), setting.getValue());
        }
        // Earlier releases also managed these two privacy preferences. New installs never do.
        for (String key : new String[]{Constants.SECURE_ASSIST_STRUCTURE, Constants.SECURE_ASSIST_SCREENSHOT}) {
            if (original.has(key)) restoreSetting(cr, original, key, "1");
        }
        BACKUP.delete();
        if (BACKUP.getBaseFile().exists()) throw new IOException("Could not remove assistant backup");
        log(module, "original assistant settings restored: " + original);
    }

    private static void restoreSetting(ContentResolver cr, JSONObject original, String key, String ours)
            throws IOException, JSONException {
        if (!original.has(key)) throw new JSONException("Missing assistant backup entry: " + key);
        // Retry only values still owned by the module, never a user's subsequent selection.
        if (ours.equals(Settings.Secure.getString(cr, key))) {
            writeSetting(cr, key, original.isNull(key) ? null : original.getString(key));
        }
    }

    private static void writeSetting(ContentResolver cr, String key, String value) throws IOException {
        if (!Settings.Secure.putString(cr, key, value)
                || !Objects.equals(value, Settings.Secure.getString(cr, key))) {
            throw new IOException("Could not write " + key);
        }
    }

    private static void writeBackup(JSONObject original) throws IOException {
        FileOutputStream out = BACKUP.startWrite();
        try {
            out.write(original.toString().getBytes(StandardCharsets.UTF_8));
            BACKUP.finishWrite(out);
        } catch (IOException e) {
            BACKUP.failWrite(out);
            throw e;
        }
    }

    /** Build fields are read once per process, so a new identity needs new processes. */
    private static void restartGoogleApp(XposedModule module, Context ctx) {
        for (ActivityManager.RunningAppProcessInfo process
                : ctx.getSystemService(ActivityManager.class).getRunningAppProcesses()) {
            if (Arrays.asList(process.pkgList).contains(Constants.GSB_PKG)) {
                Process.killProcess(process.pid);
            }
        }
        log(module, "Google App restarted for spoof=" + sSpoofEnabled);
    }

    /** Keeps HyperOS and XiaoAi from taking the assistant settings back while Gemini is in use. */
    private static void installSettingsGuard(XposedModule module) {
        try {
            // SettingsProvider has its own class loader; its binder service lives in this process.
            ClassLoader cl = AssistBridgeClient.serviceManagerGet("settings")
                    .getClass().getClassLoader();
            Class<?> provider = Class.forName(
                    "com.android.providers.settings.SettingsProvider", false, cl);
            for (Method m : provider.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (!"mutateSecureSetting".equals(m.getName())
                        || params.length < 2 || params[0] != String.class || params[1] != String.class) {
                    continue;
                }
                module.hook(m).intercept(chain -> {
                    String key = (String) chain.getArg(0);
                    String value = (String) chain.getArg(1);
                    String replacement = HookPolicy.rewriteProtectedSecureSetting(key, value);
                    // Without a backup, this value may be the original that is still to be saved.
                    if (replacement == null || !ModuleConfig.isGeminiEnabled(module)
                            || !BACKUP.getBaseFile().exists()) {
                        return chain.proceed();
                    }
                    log(module, "kept " + key + " on Google instead of " + value);
                    Object[] args = chain.getArgs().toArray();
                    args[1] = replacement;
                    return chain.proceed(args);
                });
                log(module, "settings guard installed");
            }
        } catch (Throwable t) {
            logError(module, "settings guard failed", t);
        }
    }
}
