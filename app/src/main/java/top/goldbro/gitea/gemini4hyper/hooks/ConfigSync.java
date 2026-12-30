package top.goldbro.gitea.gemini4hyper.hooks;

import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logError;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.provider.Settings;
import android.util.AtomicFile;

import top.goldbro.gitea.gemini4hyper.AssistBridgeClient;
import top.goldbro.gitea.gemini4hyper.Constants;
import top.goldbro.gitea.gemini4hyper.ModuleConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import org.json.JSONException;
import org.json.JSONObject;

import io.github.libxposed.api.XposedModule;

/**
 * Applies configuration changes that reach beyond a hook: hands the system assistant settings to
 * Google and back, and restarts the Google App when its spoofed identity changes.
 */
public final class ConfigSync {

    private static final long APPLY_DELAY_MS = 200L;

    private static final Map<String, String> GOOGLE_SETTINGS = Map.of(
            Constants.SECURE_ASSISTANT, Constants.GSB_ASSIST_SERVICE,
            Constants.SECURE_VOICE_INTERACT, Constants.GSB_ASSIST_SERVICE,
            Constants.SECURE_VOICE_RECOG, Constants.GSB_RECOG_SERVICE,
            Constants.SECURE_ASSIST_STRUCTURE, "1",
            Constants.SECURE_ASSIST_SCREENSHOT, "1");

    /** Settings as they were before the module changed them; exists only while they are changed. */
    private static final AtomicFile BACKUP =
            new AtomicFile(new File("/data/system/geminimi_original_settings.json"));

    private static SharedPreferences sPrefs;
    // SharedPreferences keeps listeners weakly.
    private static SharedPreferences.OnSharedPreferenceChangeListener sListener;
    private static boolean sSpoofEnabled;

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
            Runnable apply = () -> apply(module);
            sPrefs = module.getRemotePreferences(Constants.PREFS_GROUP);
            sListener = (prefs, key) -> {
                HookUtil.worker().removeCallbacks(apply);
                HookUtil.worker().postDelayed(apply, APPLY_DELAY_MS);
            };
            sPrefs.registerOnSharedPreferenceChangeListener(sListener);
            HookUtil.worker().post(apply);
        } catch (Throwable t) {
            logError(module, "config sync failed to start", t);
        }
    }

    public static synchronized void stop() {
        if (sPrefs != null) {
            sPrefs.unregisterOnSharedPreferenceChangeListener(sListener);
            sPrefs = null;
            sListener = null;
        }
        HookUtil.stopWorker();
    }

    private static void apply(XposedModule module) {
        try {
            Context ctx = HookUtil.systemContext();
            if (ModuleConfig.isGeminiEnabled(module)) {
                useGoogleSettings(module, ctx.getContentResolver());
            } else {
                restoreSettings(module, ctx.getContentResolver());
            }
            boolean spoofEnabled = ModuleConfig.isSpoofEnabled(module);
            if (spoofEnabled != sSpoofEnabled) {
                sSpoofEnabled = spoofEnabled;
                restartGoogleApp(module, ctx);
            }
        } catch (Throwable t) {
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
                Settings.Secure.putString(cr, setting.getKey(), setting.getValue());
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
            String key = setting.getKey();
            // Leave a value alone if the user has changed it since.
            if (setting.getValue().equals(Settings.Secure.getString(cr, key))) {
                Settings.Secure.putString(cr, key, original.isNull(key) ? null : original.getString(key));
            }
        }
        BACKUP.delete();
        log(module, "original assistant settings restored: " + original);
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
