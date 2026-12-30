package top.goldbro.gemini4hyper.hooks;

import static top.goldbro.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logError;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logVerbose;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.view.KeyEvent;

import top.goldbro.gemini4hyper.Constants;
import top.goldbro.gemini4hyper.ModuleConfig;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.Invoker;
import io.github.libxposed.api.XposedModule;

/**
 * Routes the entries that start XiaoAi's VoiceService (gestures, headset, wake word) to Gemini or
 * Circle to Search. This happens before the service starts: swallowing the intent inside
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
            module.hook(startService).intercept(chain -> takeOver(module, startService, chain)
                    ? new ComponentName(Constants.XIAOAI_PKG, Constants.XIAOAI_VOICE_SERVICE)
                    : chain.proceed());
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

    /**
     * Opens Gemini or Circle to Search on the worker thread, because the caller waits for this
     * binder call and may be the launcher or system_server itself.
     */
    private static boolean takeOver(XposedModule module, Method startService, Chain chain) {
        Intent intent = (Intent) chain.getArg(1);
        if (intent == null) return false;
        ComponentName component = intent.getComponent();
        String target = component != null ? component.getPackageName() : intent.getPackage();
        if (!Constants.XIAOAI_PKG.equals(target)) return false;
        try {
            // Checked first, so that extras of third-party apps are never unparcelled here.
            if (!isSystemCaller()) return false;
            String action = intent.getAction();
            String startFrom = intent.getStringExtra(Constants.EXTRA_XIAOAI_START_FROM);
            String function = intent.getStringExtra(Constants.EXTRA_XIAOAI_FUNCTION);
            HookPolicy.VoiceIntentRoute route = HookPolicy.classifyXiaoAiVoiceIntent(
                    action, startFrom, function,
                    ModuleConfig.getNavigationBarAction(module),
                    ModuleConfig.getTwoFingerAction(module),
                    ModuleConfig.isThreeFingerEnabled(module),
                    ModuleConfig.isVoiceEntriesEnabled(module));
            logVerbose(module, "XiaoAi service action=" + action + " from=" + startFrom
                    + " function=" + function + " -> " + route);
            if (route == HookPolicy.VoiceIntentRoute.PASSTHROUGH) return false;
            // One kind of AI key sends an intent for the press and another for the release.
            if (intent.getIntExtra(Constants.EXTRA_XIAOAI_KEY_ACTION, KeyEvent.ACTION_DOWN)
                    == KeyEvent.ACTION_UP) {
                return true;
            }

            long now = SystemClock.elapsedRealtime();
            synchronized (VoiceEntryHook.class) {
                if (now - sLastRoutedMs < DEBOUNCE_MS) return true;
                sLastRoutedMs = now;
            }
            Object activityManager = chain.getThisObject();
            Object[] args = chain.getArgs().toArray();
            long caller = Binder.clearCallingIdentity();
            Binder.restoreCallingIdentity(caller);
            Handler worker = HookUtil.worker();
            return worker.post(() -> {
                boolean opened = route == HookPolicy.VoiceIntentRoute.CIRCLE_TO_SEARCH
                        ? CircleToSearchHooker.trigger(module)
                        : GeminiLauncher.launch(module, "XIAOAI_" + action);
                if (!opened) startXiaoAi(module, startService, activityManager, args, caller);
            });
        } catch (Throwable t) {
            logError(module, "XiaoAi entry routing failed", t);
            return false;
        }
    }

    /** Runs the original request with the identity of its caller, after a failed takeover. */
    private static void startXiaoAi(XposedModule module, Method startService,
            Object activityManager, Object[] args, long caller) {
        long own = Binder.clearCallingIdentity();
        Binder.restoreCallingIdentity(caller);
        try {
            module.getInvoker(startService).setType(Invoker.Type.ORIGIN)
                    .invoke(activityManager, args);
            log(module, "takeover failed; XiaoAi started instead");
        } catch (Throwable t) {
            logError(module, "starting XiaoAi failed", t);
        } finally {
            Binder.restoreCallingIdentity(own);
        }
    }

    /** Third-party apps can start XiaoAi's exported service, but must not open Gemini with it. */
    private static boolean isSystemCaller() throws PackageManager.NameNotFoundException {
        int uid = Binder.getCallingUid();
        if (HookPolicy.appId(uid) < Process.FIRST_APPLICATION_UID) return true;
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
