package top.goldbro.gemini4hyper.hooks;

import static top.goldbro.gemini4hyper.hooks.HookUtil.findMethod;
import static top.goldbro.gemini4hyper.hooks.HookUtil.getField;
import static top.goldbro.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logError;
import static top.goldbro.gemini4hyper.hooks.HookUtil.setField;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import top.goldbro.gemini4hyper.AssistBridgeClient;
import top.goldbro.gemini4hyper.Constants;
import top.goldbro.gemini4hyper.ModuleConfig;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONException;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedModule;

/** Opens Gemini through the system voice interaction session. Runs inside system_server. */
public final class GeminiLauncher {

    private static final String VOICE_INTERACTION_STUB =
            "com.android.server.voiceinteraction.VoiceInteractionManagerService"
                    + "$VoiceInteractionManagerServiceStub";
    private static final String GREEZE_SERVICE = "com.miui.server.greeze.GreezeManagerService";
    private static final String GOOGLE_SEARCH_PROCESS = Constants.GSB_PKG + ":search";
    private static final ComponentName GEMINI_FLOATY = new ComponentName(Constants.GSB_PKG,
            "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.activity.FloatyActivity");

    private static final long VIS_RESET_TIMEOUT_MS = 800L;
    private static final long VIS_RESET_POLL_MS = 25L;
    // Gemini appears within 100 ms, or about 400 ms after a cold start. The Google App rejects a
    // second request that arrives too soon (seen at 158 ms, not at 435 ms), so leave a margin.
    private static final long CHECK_DELAY_MS = 500L;
    static final long COLD_START_CHECK_DELAY_MS = 1000L;
    private static final long CHECK_POLL_MS = 100L;
    // Invalidating callbacks alone misses launches still queued or inside the voice service.
    private static final AtomicLong LAUNCH_ID = new AtomicLong();

    private static ClassLoader sClassLoader;

    private GeminiLauncher() {}

    public static void install(XposedModule module, ClassLoader cl) {
        sClassLoader = cl;
        try {
            Class<?> stub = Class.forName(VOICE_INTERACTION_STUB, false, cl);
            for (Method m : stub.getDeclaredMethods()) {
                if (!"showSessionForActiveService".equals(m.getName())) continue;
                module.hook(m).intercept(chain -> {
                    prepareSession(module, chain.getThisObject());
                    return chain.proceed();
                });
                log(module, "showSessionForActiveService hooked");
                break;
            }
            Method onTransact = findMethod(
                    stub, "onTransact", int.class, Parcel.class, Parcel.class, int.class);
            module.hook(onTransact).intercept(chain -> {
                int code = (Integer) chain.getArg(0);
                if ((code != AssistBridgeClient.TRANSACTION_SELF_TEST
                        && code != AssistBridgeClient.TRANSACTION_SYNC_STATUS) || !isCalledByModule()) {
                    return chain.proceed();
                }
                int result = code == AssistBridgeClient.TRANSACTION_SYNC_STATUS
                        ? ConfigSync.syncStatus() : runSelfTest(module, chain) ? 1 : 0;
                Parcel reply = (Parcel) chain.getArg(2);
                reply.writeNoException();
                reply.writeInt(result);
                return true;
            });
        } catch (Throwable t) {
            logError(module, "voice interaction hook failed", t);
        }
    }

    static void cancelPendingLaunch() {
        LAUNCH_ID.incrementAndGet();
    }

    static boolean postLaunch(XposedModule module, String source, Runnable onFailure) {
        long id = LAUNCH_ID.incrementAndGet();
        return HookUtil.worker().post(() -> {
            if (!launch(module, source, id) && onFailure != null && id == LAUNCH_ID.get()) {
                onFailure.run();
            }
        });
    }

    /** Returns whether the system accepted the request. */
    static boolean launch(XposedModule module, String source) {
        return launch(module, source, LAUNCH_ID.incrementAndGet());
    }

    private static boolean launch(XposedModule module, String source, long id) {
        if (id != LAUNCH_ID.get() || !ModuleConfig.isGeminiEnabled(module)) return false;
        Context ctx = HookUtil.systemContext();
        long token = Binder.clearCallingIdentity();
        try {
            ensureGoogleAssistant(module, ctx);
            boolean locked = isKeyguardLocked(ctx);
            boolean coldStart = isGoogleSearchProcessDead(ctx);
            boolean screenWasOn = isScreenOn(ctx);
            if (id != LAUNCH_ID.get()) return false;
            if (!AssistBridgeClient.showVoiceInteractionSession(source, !locked)) {
                log(module, "Gemini session rejected (source=" + source + ")");
                return false;
            }
            log(module, "Gemini session requested (source=" + source
                    + (coldStart ? ", cold start" : "") + (locked ? ", keyguard" : "") + ")");
            if (id == LAUNCH_ID.get()) {
                scheduleCheck(module, ctx, id, screenWasOn,
                        coldStart ? COLD_START_CHECK_DELAY_MS : CHECK_DELAY_MS);
                vibrate(module, ctx);
            }
            return true;
        } catch (Throwable t) {
            logError(module, "Gemini launch failed (source=" + source + ")", t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    static boolean isKeyguardLocked(Context ctx) {
        return ctx.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private static void ensureGoogleAssistant(XposedModule module, Context ctx)
            throws IOException, JSONException {
        ContentResolver cr = ctx.getContentResolver();
        if (!Constants.GSB_ASSIST_SERVICE.equals(
                Settings.Secure.getString(cr, Constants.SECURE_VOICE_INTERACT))) {
            ConfigSync.useGoogleSettings(module, cr);
        }
    }

    // ---- session preparation ----

    /**
     * HyperOS freezes the Google App in the background. A frozen process never handles the oneway
     * show() call, although showSessionForActiveService still returns true.
     */
    private static void prepareSession(XposedModule module, Object serviceStub) {
        try {
            Context ctx = HookUtil.systemContext();
            if (!ModuleConfig.isGeminiEnabled(module)
                    || ctx.checkCallingOrSelfPermission("android.permission.ACCESS_VOICE_INTERACTION_SERVICE")
                            != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            // Rebinding the service and thawing need system identity.
            long token = Binder.clearCallingIdentity();
            try {
                if (!isVoiceInteractionReady(serviceStub)) {
                    resetVoiceInteraction(module, serviceStub);
                }
                thawGoogleApp(module, ctx);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        } catch (Throwable t) {
            logError(module, "session preparation failed", t);
        }
    }

    /**
     * Same call HyperOS makes when it starts an activity: delays the next freeze, thaws the uid
     * and releases its proxied binders. Runs on the greezer handler, so it does not block.
     */
    private static void thawGoogleApp(XposedModule module, Context ctx) {
        try {
            int uid = ctx.getPackageManager().getPackageUid(Constants.GSB_PKG, 0);
            Class<?> greeze = Class.forName(GREEZE_SERVICE, false, sClassLoader);
            Object service = greeze.getMethod("getService").invoke(null);
            greeze.getMethod("thawUidAsync", int.class, int.class, String.class)
                    .invoke(service, uid, Process.SYSTEM_UID, "activity_start");
        } catch (Throwable t) {
            logError(module, "thaw Google App failed", t);
        }
    }

    private static void resetVoiceInteraction(XposedModule module, Object serviceStub)
            throws InterruptedException {
        // The new implementation creates a Handler, which throws on a binder thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            rebindVoiceInteraction(module, serviceStub);
            return;
        }
        new Handler(Looper.getMainLooper()).post(() -> rebindVoiceInteraction(module, serviceStub));
        long deadline = SystemClock.uptimeMillis() + VIS_RESET_TIMEOUT_MS;
        do {
            Thread.sleep(VIS_RESET_POLL_MS);
        } while (!isVoiceInteractionReady(serviceStub) && SystemClock.uptimeMillis() < deadline);
    }

    private static void rebindVoiceInteraction(XposedModule module, Object serviceStub) {
        try {
            Method rebind = findMethod(
                    serviceStub.getClass(), "switchImplementationIfNeeded", boolean.class);
            try {
                rebind.invoke(serviceStub, true);
            } catch (InvocationTargetException e) {
                // An interrupted rebind leaves mImpl already shut down. Every later rebind then fails
                // shutting it down again, until a reboot. Drop it so a new one is created.
                log(module, "voice interaction rebind failed, recreating: " + e.getCause());
                // The service guards mImpl with its own lock.
                synchronized (serviceStub) {
                    setField(serviceStub, "mImpl", null);
                    rebind.invoke(serviceStub, true);
                }
            }
        } catch (Throwable t) {
            logError(module, "voice interaction rebind failed", t);
        }
    }

    private static boolean isVoiceInteractionReady(Object serviceStub) {
        synchronized (serviceStub) {
            Object impl = getField(serviceStub, "mImpl");
            if (impl == null || getField(impl, "mService") == null) return false;
            Object session = getField(impl, "mActiveSession");
            return session == null || getField(session, "mService") != null;
        }
    }

    // ---- missed requests ----

    private static boolean isGoogleSearchProcessDead(Context ctx) {
        for (ActivityManager.RunningAppProcessInfo process
                : ctx.getSystemService(ActivityManager.class).getRunningAppProcesses()) {
            if (GOOGLE_SEARCH_PROCESS.equals(process.processName)) return false;
        }
        return true;
    }

    /**
     * Requests the session once more if Gemini has not reached the foreground within the delay. The
     * Google App often drops a request while starting up, and was seen to drop one right after a
     * long freeze. Watches during the whole delay rather than looking once at its end, so that
     * Gemini does not come back after the user has already closed it or turned the screen off.
     */
    private static void scheduleCheck(XposedModule module, Context ctx, long id,
            boolean screenWasOn, long delayMs) {
        Handler worker = HookUtil.worker();
        long deadline = SystemClock.uptimeMillis() + delayMs;
        worker.postDelayed(new Runnable() {
            private boolean seenScreenOn = screenWasOn;

            @Override
            public void run() {
                try {
                    if (id != LAUNCH_ID.get() || isGeminiOnTop(ctx)) return;
                    if (isScreenOn(ctx)) seenScreenOn = true;
                    else if (seenScreenOn) return;
                    if (SystemClock.uptimeMillis() < deadline) {
                        worker.postDelayed(this, CHECK_POLL_MS);
                        return;
                    }
                    boolean locked = isKeyguardLocked(ctx);
                    if (!ModuleConfig.isGeminiEnabled(module) || id != LAUNCH_ID.get()) return;
                    boolean accepted = AssistBridgeClient.showVoiceInteractionSession("RETRY", !locked);
                    log(module, "Gemini did not appear; session requested again: " + accepted);
                } catch (Throwable t) {
                    logError(module, "Gemini check failed", t);
                }
            }
        }, CHECK_POLL_MS);
    }

    private static boolean isScreenOn(Context ctx) {
        return ctx.getSystemService(PowerManager.class).isInteractive();
    }

    @SuppressWarnings("deprecation")
    private static boolean isGeminiOnTop(Context ctx) {
        List<ActivityManager.RunningTaskInfo> tasks =
                ctx.getSystemService(ActivityManager.class).getRunningTasks(1);
        return !tasks.isEmpty() && GEMINI_FLOATY.equals(tasks.get(0).topActivity);
    }

    // Executes inside system_server using system_server's own Context (which holds VIBRATE).
    @SuppressLint("MissingPermission")
    private static void vibrate(XposedModule module, Context ctx) {
        if (ModuleConfig.isHapticEnabled(module)) {
            ctx.getSystemService(Vibrator.class).vibrate(
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
        }
    }

    // ---- settings bridge ----

    private static boolean isCalledByModule() {
        int uid = Binder.getCallingUid();
        long token = Binder.clearCallingIdentity();
        try {
            String[] packages = HookUtil.systemContext().getPackageManager().getPackagesForUid(uid);
            return packages != null && Arrays.asList(packages).contains(Constants.MODULE_PKG);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    /** Lets the settings screen open Gemini or Circle to Search without hidden APIs. */
    private static boolean runSelfTest(XposedModule module, Chain chain) {
        int action = ((Parcel) chain.getArg(1)).readInt();
        if (action == AssistBridgeClient.SELF_TEST_CIRCLE_TO_SEARCH) {
            cancelPendingLaunch();
            return CircleToSearchHooker.trigger(module);
        }
        return launch(module, "MODULE_SELF_TEST");
    }
}
