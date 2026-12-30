package top.goldbro.gitea.gemini4hyper.hooks;

import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logError;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logVerbose;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Process;
import android.os.SystemClock;

import top.goldbro.gitea.gemini4hyper.Constants;
import top.goldbro.gitea.gemini4hyper.ModuleConfig;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * Routes the entries that start XiaoAi's VoiceService (navigation bar, headset, wake word) to
 * Gemini or Circle to Search. This happens before the service starts: swallowing the intent inside
 * XiaoAi leaves a foreground service without its notification, which crashes XiaoAi 30 s later.
 */
public final class VoiceEntryHook {

    private static final long DEBOUNCE_MS = 1000L;

    private static long sLastRoutedMs;

    private VoiceEntryHook() {}

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            Method startService = findStartService(
                    Class.forName("com.android.server.am.ActivityManagerService", false, cl));
            module.hook(startService).intercept(chain -> {
                Intent intent = (Intent) chain.getArg(1);
                return intent != null && route(module, intent)
                        ? new ComponentName(Constants.XIAOAI_PKG, Constants.XIAOAI_VOICE_SERVICE)
                        : chain.proceed();
            });
            log(module, "startService hooked");
        } catch (Throwable t) {
            logError(module, "startService hook failed", t);
        }
    }

    /** The binder entry point is the overload with the fewest parameters; others are internal. */
    private static Method findStartService(Class<?> ams) throws NoSuchMethodException {
        Method found = null;
        for (Method m : ams.getDeclaredMethods()) {
            if ("startService".equals(m.getName())
                    && m.getReturnType() == ComponentName.class
                    && (found == null || m.getParameterCount() < found.getParameterCount())) {
                found = m;
            }
        }
        if (found == null) throw new NoSuchMethodException("ActivityManagerService.startService");
        return found;
    }

    private static boolean route(XposedModule module, Intent intent) {
        ComponentName component = intent.getComponent();
        String target = component != null ? component.getPackageName() : intent.getPackage();
        if (!Constants.XIAOAI_PKG.equals(target)) return false;
        try {
            String action = intent.getAction();
            String startFrom = intent.getStringExtra(Constants.EXTRA_XIAOAI_START_FROM);
            HookPolicy.VoiceIntentRoute route = HookPolicy.classifyXiaoAiVoiceIntent(
                    action, startFrom,
                    ModuleConfig.getNavigationBarAction(module),
                    ModuleConfig.isVoiceEntriesEnabled(module));
            logVerbose(module, "XiaoAi service action=" + action + " from=" + startFrom + " -> " + route);
            if (route == HookPolicy.VoiceIntentRoute.PASSTHROUGH || !isSystemCaller()) return false;

            long now = SystemClock.elapsedRealtime();
            synchronized (VoiceEntryHook.class) {
                if (now - sLastRoutedMs < DEBOUNCE_MS) return true;
                sLastRoutedMs = now;
            }
            return route == HookPolicy.VoiceIntentRoute.CIRCLE_TO_SEARCH
                    ? CircleToSearchHooker.trigger(module)
                    : GeminiLauncher.launch(module, "XIAOAI_" + action);
        } catch (Throwable t) {
            logError(module, "XiaoAi entry routing failed", t);
            return false;
        }
    }

    /** Third-party apps can start XiaoAi's exported service, but must not open Gemini with it. */
    private static boolean isSystemCaller() throws PackageManager.NameNotFoundException {
        int uid = Binder.getCallingUid();
        if (uid < Process.FIRST_APPLICATION_UID) return true;
        Context ctx = HookUtil.systemContext();
        long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = ctx.getPackageManager();
            String[] packages = pm.getPackagesForUid(uid);
            return packages != null && (pm.getApplicationInfo(packages[0], 0).flags
                    & ApplicationInfo.FLAG_SYSTEM) != 0;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }
}
