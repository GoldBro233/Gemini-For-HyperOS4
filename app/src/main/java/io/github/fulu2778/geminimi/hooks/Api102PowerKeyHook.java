package io.github.fulu2778.geminimi.hooks;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.view.KeyEvent;

import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * libxposed API 102 hook for the HyperOS 4 power-key -> Gemini Overlay route.
 * Hot-reload safe: uses dedicated worker thread, cleans up timers/handles on reinstall.
 */
public final class Api102PowerKeyHook {

    private static final String TAG = Constants.TAG;
    private static final String PWM = "com.android.server.policy.PhoneWindowManager";
    private static final String MIUI_SHORTCUT_ACTIONS =
            "com.miui.server.input.util.ShortCutActionsUtils";
    private static final String FLOATY_ACTIVITY =
            "com.google.android.googlequicksearchbox/"
                    + "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.activity.FloatyActivity";
    private static final String MIUI_POWER_KEY_RULE =
            "com.android.server.input.shortcut.singlekeyrule.PowerKeyRule";
    private static final String SETTINGS_PROVIDER =
            "com.android.providers.settings.SettingsProvider";

    private static final int SHOW_WITH_ASSIST = 1;
    private static final int SHOW_WITH_SCREENSHOT = 1 << 1;
    private static final int SHOW_SOURCE_PUSH_TO_TALK = 1 << 4;
    private static final int SHOW_POWER_ASSIST_WITH_SCREENSHOT =
            SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT | SHOW_SOURCE_PUSH_TO_TALK;

    private static final int FLOATY_ACTIVITY_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_CLEAR_TASK;

    private static final long FLOATY_LAUNCH_DELAY_MS = 60L;
    private static final long SEND_ASSIST_DEBOUNCE_MS = 800L;
    private static final long VIS_RESET_TIMEOUT_MS = 800L;
    private static final long VIS_RESET_POLL_MS = 25L;

    private static final List<HookHandle> sSystemHandles = new ArrayList<>();
    private static final List<HookHandle> sSettingsProviderHandles = new ArrayList<>();
    private static final List<HookHandle> sXiaoAiHandles = new ArrayList<>();
    private static final Object POWER_LOCK = new Object();

    private static volatile ClassLoader sSystemServerClassLoader;
    private static HandlerThread sPowerWorkerThread;
    private static Handler sPowerWorkerHandler;
    private static Handler sMainHandler;

    private static boolean sPowerKeyDown;
    private static boolean sTimerFired;
    private static boolean sPowerKeyConsumedByGemini;
    private static boolean sVibrated;
    private static long sLastAssistLaunchMs;
    private static long sPressGeneration;
    private static Object sPwmObject;
    private static Runnable sPowerTimer;
    private static Runnable sPowerMenuTimer;

    private Api102PowerKeyHook() {}

    public static synchronized void cleanupBeforeHotReload() {
        cancelPowerTimersLocked();
        synchronized (POWER_LOCK) {
            sPowerKeyDown = false;
            sTimerFired = false;
            sPowerKeyConsumedByGemini = false;
            sVibrated = false;
            sPwmObject = null;
            if (sPowerWorkerThread != null) {
                try {
                    sPowerWorkerThread.quitSafely();
                } catch (Throwable ignored) {
                }
                sPowerWorkerThread = null;
                sPowerWorkerHandler = null;
            }
        }
    }

    public static synchronized void install(XposedModule module, ClassLoader cl) {
        unhookAll(sSystemHandles);
        cancelPowerTimersLocked();
        if (cl != null) {
            sSystemServerClassLoader = cl;
        }
        if (sSystemServerClassLoader == null) {
            return;
        }

        hookMiuiShortcutLaunchVoiceAssistant(module);
        hookPhoneWindowManagerAssistMethods(module);
        hookSystemServerSettings(module);
        hookSettingsRewriteBlock(module);
        hookVoiceInteractionSessionReset(module);
        hookMiuiPowerKeyRule(module);
        hookPowerKeyDown(module);
        hookPowerKeyUp(module);

        log(module, "API102 PowerKeyOverlay installed handles=" + sSystemHandles.size());
    }

    private static void hookMiuiShortcutLaunchVoiceAssistant(XposedModule module) {
        try {
            Class<?> utils = Class.forName(MIUI_SHORTCUT_ACTIONS, false, sSystemServerClassLoader);
            Method m = utils.getDeclaredMethod("launchVoiceAssistant", String.class, Bundle.class);
            m.setAccessible(true);
            HookHandle h = module.hook(m).intercept(new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    if (!ModuleConfig.isPowerKeyEnabled(module)) {
                        return chain.proceed();
                    }
                    try {
                        Object arg0 = chain.getArg(0);
                        String shortcut = arg0 instanceof String ? (String) arg0 : null;
                        if (HookPolicy.isPowerLongPressShortcut(shortcut)) {
                            if (consumeTimerFired()) {
                                return skipResult(m);
                            }
                            Object thisObj = chain.getThisObject();
                            Context ctx = thisObj != null ? (Context) getField(thisObj, "mContext") : null;
                            if (ctx == null) {
                                ctx = getSystemContext();
                            }
                            if (ctx != null && sendAssist(module, ctx)) {
                                return skipResult(m);
                            }
                        }
                    } catch (Throwable t) {
                        log(module, "ShortCutActionsUtils#launchVoiceAssistant failed: " + t);
                    }
                    return chain.proceed();
                }
            });
            sSystemHandles.add(h);
        } catch (Throwable t) {
            log(module, "ShortCutActionsUtils hook failed: " + t);
        }
    }

    private static void hookPhoneWindowManagerAssistMethods(XposedModule module) {
        try {
            Class<?> pwm = Class.forName(PWM, false, sSystemServerClassLoader);
            for (Method m : pwm.getDeclaredMethods()) {
                if (HookPolicy.shouldHookPowerMethod(m)) {
                    hookOne(module, m, "PhoneWindowManager#" + m.getName());
                }
            }
        } catch (Throwable t) {
            log(module, "PhoneWindowManager scan failed: " + t);
        }
    }

    private static void hookPowerKeyUp(XposedModule module) {
        try {
            Class<?> pwm = Class.forName(PWM, false, sSystemServerClassLoader);
            for (Method m : pwm.getDeclaredMethods()) {
                if (!"interceptPowerKeyUp".equals(m.getName())) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        boolean consumedByGemini = false;
                        try {
                            synchronized (POWER_LOCK) {
                                sPowerKeyDown = false;
                                sVibrated = false;
                                consumedByGemini = sPowerKeyConsumedByGemini;
                                sPowerKeyConsumedByGemini = false;
                                cancelPowerTimersAlreadyLocked();
                            }
                            if (consumedByGemini) {
                                markPowerKeyHandled(chain.getThisObject());
                            }
                        } catch (Throwable t) {
                            log(module, "hookPowerKeyUp failed: " + t);
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
                break;
            }
        } catch (Throwable t) {
            log(module, "hookPowerKeyUp failed: " + t);
        }
    }

    private static void hookPowerKeyDown(XposedModule module) {
        try {
            Class<?> pwm = Class.forName(PWM, false, sSystemServerClassLoader);
            for (Method m : pwm.getDeclaredMethods()) {
                if (!"interceptPowerKeyDown".equals(m.getName())) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (ModuleConfig.isPowerKeyEnabled(module)) {
                            try {
                                handlePowerKeyDown(module, chain);
                            } catch (Throwable t) {
                                log(module, "hookPowerKeyDown callback failed: " + t);
                            }
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
                break;
            }
        } catch (Throwable t) {
            log(module, "hookPowerKeyDown failed: " + t);
        }
    }

    private static void handlePowerKeyDown(XposedModule module, Chain chain) {
        if (!(chain.getArg(0) instanceof KeyEvent)) {
            return;
        }
        KeyEvent event = (KeyEvent) chain.getArg(0);
        if (event.getAction() != KeyEvent.ACTION_DOWN
                || event.getRepeatCount() != 0
                || event.isCanceled()) {
            return;
        }
        Object pwmObj = chain.getThisObject();
        Context ctx = pwmObj != null ? (Context) getField(pwmObj, "mContext") : null;
        if (ctx == null) {
            return;
        }
        if (!isInteractivePowerPress(chain, ctx)) {
            logVerbose(module, "skip power timer: screen not interactive");
            return;
        }
        if (isPowerComboActive(pwmObj)) {
            logVerbose(module, "skip power timer: key combination active");
            return;
        }
        synchronized (POWER_LOCK) {
            if (!sPowerKeyDown) {
                sPowerKeyDown = true;
                sTimerFired = false;
                sPowerKeyConsumedByGemini = false;
                sVibrated = false;
                sPwmObject = pwmObj;
                long gen = ++sPressGeneration;
                schedulePowerTimerLocked(module, ctx, pwmObj, gen);
            }
        }
    }

    private static boolean isInteractivePowerPress(Chain chain, Context ctx) {
        try {
            List<Object> args = chain.getArgs();
            if (args.size() >= 2 && args.get(1) instanceof Boolean) {
                return (Boolean) args.get(1);
            }
            PowerManager pm = ctx.getSystemService(PowerManager.class);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isPowerComboActive(Object pwmObj) {
        if (pwmObj == null) return false;
        try {
            if (Boolean.TRUE.equals(getField(pwmObj, "mVolumeDownKeyTriggered"))
                    || Boolean.TRUE.equals(getField(pwmObj, "mVolumeUpKeyTriggered"))
                    || Boolean.TRUE.equals(getField(pwmObj, "mScreenshotChordVolumeDownKeyTriggered"))) {
                return true;
            }
            Object comboMgr = getField(pwmObj, "mKeyCombinationManager");
            if (comboMgr != null) {
                Method isActive = findMethod(comboMgr.getClass(), "isKeyCombinationActive");
                if (isActive != null) {
                    isActive.setAccessible(true);
                    Object active = isActive.invoke(comboMgr);
                    if (Boolean.TRUE.equals(active)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void markPowerKeyHandled(Object pwmObj) {
        if (pwmObj == null) return;
        try {
            setField(pwmObj, "mPowerKeyHandled", true);
        } catch (Throwable ignored) {
        }
        try {
            Object detector = getField(pwmObj, "mSingleKeyGestureDetector");
            if (detector != null) {
                Method reset = findMethod(detector.getClass(), "reset");
                if (reset != null) {
                    reset.setAccessible(true);
                    reset.invoke(detector);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Handler ensurePowerWorkerHandlerLocked() {
        if (sPowerWorkerHandler == null) {
            sPowerWorkerThread = new HandlerThread("GeminiMi-PowerKey");
            sPowerWorkerThread.start();
            sPowerWorkerHandler = new Handler(sPowerWorkerThread.getLooper());
        }
        return sPowerWorkerHandler;
    }

    private static Handler ensureMainHandlerLocked() {
        if (sMainHandler == null) {
            sMainHandler = new Handler(Looper.getMainLooper());
        }
        return sMainHandler;
    }

    private static void cancelPowerTimersLocked() {
        synchronized (POWER_LOCK) {
            cancelPowerTimersAlreadyLocked();
        }
    }

    private static void cancelPowerTimersAlreadyLocked() {
        if (sPowerWorkerHandler != null) {
            if (sPowerTimer != null) {
                sPowerWorkerHandler.removeCallbacks(sPowerTimer);
                sPowerTimer = null;
            }
            if (sPowerMenuTimer != null) {
                sPowerWorkerHandler.removeCallbacks(sPowerMenuTimer);
                sPowerMenuTimer = null;
            }
        }
    }

    private static void schedulePowerTimerLocked(
            final XposedModule module, final Context ctx, final Object pwmObj, final long gen) {
        Handler worker = ensurePowerWorkerHandlerLocked();
        final Handler mainHandler = ensureMainHandlerLocked();
        cancelPowerTimersAlreadyLocked();

        final int longPressMs = ModuleConfig.getPowerLongPressMs(module);
        final int powerMenuMs = ModuleConfig.getPowerMenuDelayMs(module);

        sPowerTimer = new Runnable() {
            @Override
            public void run() {
                synchronized (POWER_LOCK) {
                    sPowerTimer = null;
                    if (!sPowerKeyDown || sPressGeneration != gen) return;
                }
                if (!ModuleConfig.isPowerKeyEnabled(module) || isPowerComboActive(pwmObj)) {
                    return;
                }
                synchronized (POWER_LOCK) {
                    if (!sPowerKeyDown || sPressGeneration != gen) return;
                    sTimerFired = true;
                }
                boolean launched = sendAssist(module, ctx);
                if (launched) {
                    synchronized (POWER_LOCK) {
                        if (sPressGeneration == gen) {
                            sPowerKeyConsumedByGemini = true;
                        }
                    }
                    markPowerKeyHandled(pwmObj);
                }
            }
        };
        worker.postDelayed(sPowerTimer, longPressMs);

        sPowerMenuTimer = new Runnable() {
            @Override
            public void run() {
                final Object pwm;
                synchronized (POWER_LOCK) {
                    sPowerMenuTimer = null;
                    if (!sPowerKeyDown || sPressGeneration != gen) return;
                    sPowerKeyConsumedByGemini = true;
                    pwm = sPwmObject;
                }
                if (pwm == null) return;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Method m = findMethod(pwm.getClass(), "showGlobalActions");
                            if (m != null) {
                                m.setAccessible(true);
                                m.invoke(pwm);
                            }
                        } catch (Throwable t) {
                            log(module, "power menu fallback failed: " + t);
                        }
                    }
                });
            }
        };
        worker.postDelayed(sPowerMenuTimer, powerMenuMs);
    }

    private static boolean consumeTimerFired() {
        synchronized (POWER_LOCK) {
            if (sTimerFired) {
                sTimerFired = false;
                return true;
            }
            return false;
        }
    }

    private static void hookMiuiPowerKeyRule(XposedModule module) {
        try {
            Class<?> rule = Class.forName(MIUI_POWER_KEY_RULE, false, sSystemServerClassLoader);
            for (Method m : rule.getDeclaredMethods()) {
                if (!"onMiuiLongPress".equals(m.getName())) continue;
                if (m.getParameterTypes().length < 1) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (!ModuleConfig.isPowerKeyEnabled(module)) {
                            return chain.proceed();
                        }
                        try {
                            Object thisObj = chain.getThisObject();
                            if (thisObj != null) {
                                if (consumeTimerFired()) {
                                    return null;
                                }
                                Context ctx = (Context) getField(thisObj, "mContext");
                                if (ctx != null && sendAssist(module, ctx)) {
                                    synchronized (POWER_LOCK) {
                                        sPowerKeyConsumedByGemini = true;
                                    }
                                    return null;
                                }
                            }
                        } catch (Throwable t) {
                            log(module, "PowerKeyRule.onMiuiLongPress failed: " + t);
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
            }
        } catch (Throwable t) {
            log(module, "hookMiuiPowerKeyRule failed: " + t);
        }
    }

    private static void hookVoiceInteractionSessionReset(XposedModule module) {
        try {
            Class<?> stub = Class.forName(
                    "com.android.server.voiceinteraction.VoiceInteractionManagerService"
                            + "$VoiceInteractionManagerServiceStub", false, sSystemServerClassLoader);
            for (Method m : stub.getDeclaredMethods()) {
                if (!"showSessionForActiveService".equals(m.getName())) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        try {
                            Object serviceStub = chain.getThisObject();
                            if (serviceStub != null) {
                                clearStaleVoiceInteractionSession(module, serviceStub);
                            }
                        } catch (Throwable t) {
                            log(module, "clearStaleVoiceInteractionSession failed: " + t);
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
                break;
            }
        } catch (Throwable t) {
            log(module, "hookVoiceInteractionSessionReset failed: " + t);
        }
    }

    private static void clearStaleVoiceInteractionSession(XposedModule module, Object serviceStub) {
        try {
            if (isVoiceInteractionReady(serviceStub)) {
                return;
            }

            Method switchImpl = findMethod(serviceStub.getClass(),
                    "switchImplementationIfNeeded", boolean.class);
            if (switchImpl == null) {
                switchImpl = findMethod(serviceStub.getClass(),
                        "switchImplementationIfNeededLocked", boolean.class);
            }
            if (switchImpl == null) return;
            switchImpl.setAccessible(true);

            // Trigger async rebind without ever blocking system_server's main thread.
            switchImpl.invoke(serviceStub, true);

            if (Looper.myLooper() == Looper.getMainLooper()) {
                log(module, "voice interaction session reset scheduled asynchronously");
                return;
            }

            long deadline = SystemClock.uptimeMillis() + VIS_RESET_TIMEOUT_MS;
            while (SystemClock.uptimeMillis() < deadline) {
                if (isVoiceInteractionServiceBound(serviceStub)) {
                    log(module, "voice interaction session reset done");
                    return;
                }
                try {
                    Thread.sleep(VIS_RESET_POLL_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } catch (Throwable t) {
            log(module, "clearStaleVoiceInteractionSession error: " + t);
        }
    }

    private static boolean isVoiceInteractionReady(Object serviceStub) {
        synchronized (serviceStub) {
            Object impl = getField(serviceStub, "mImpl");
            if (impl == null) return true;
            Object active = getField(impl, "mActiveSession");
            Object service = getField(impl, "mService");
            if (active != null) {
                Object sessionService = getField(active, "mService");
                if (sessionService != null) {
                    return true;
                }
            }
            return active == null && service != null;
        }
    }

    private static boolean isVoiceInteractionServiceBound(Object serviceStub) {
        synchronized (serviceStub) {
            Object current = getField(serviceStub, "mImpl");
            if (current == null) return false;
            Object currentActive = getField(current, "mActiveSession");
            Object currentService = getField(current, "mService");
            return currentActive == null && currentService != null;
        }
    }

    private static void hookSystemServerSettings(XposedModule module) {
        try {
            Class<?> sys = Class.forName("com.android.server.SystemServer", false, sSystemServerClassLoader);
            for (Method m : sys.getDeclaredMethods()) {
                if ("startOtherServices".equals(m.getName())) {
                    m.setAccessible(true);
                    HookHandle h = module.hook(m).intercept(new Hooker() {
                        @Override
                        public Object intercept(Chain chain) throws Throwable {
                            Object result = chain.proceed();
                            try {
                                if (ModuleConfig.isPowerKeyEnabled(module)) {
                                    writeAllSettings(module);
                                }
                            } catch (Throwable t) {
                                log(module, "writeAllSettings after startOtherServices failed: " + t);
                            }
                            return result;
                        }
                    });
                    sSystemHandles.add(h);
                }
            }
        } catch (Throwable t) {
            log(module, "hookSystemServerSettings failed: " + t);
        }
    }

    private static void writeAllSettings(XposedModule module) {
        Context ctx = getSystemContext();
        if (ctx == null) return;
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            Settings.Secure.putString(cr, Constants.SECURE_ASSISTANT, Constants.GSB_ASSIST_SERVICE);
            Settings.Secure.putString(cr, Constants.SECURE_VOICE_INTERACT, Constants.GSB_ASSIST_SERVICE);
            Settings.Secure.putString(cr, Constants.SECURE_VOICE_RECOG, Constants.GSB_RECOG_SERVICE);
            Settings.Secure.putInt(cr, Constants.SECURE_ASSIST_STRUCTURE, 1);
            Settings.Secure.putInt(cr, Constants.SECURE_ASSIST_SCREENSHOT, 1);
            Settings.Global.putInt(cr, Constants.GLOBAL_POWER_LONG_PRESS, Constants.LONG_PRESS_POWER_ASSIST);
            log(module, "assistant settings written");
        } catch (Throwable t) {
            log(module, "writeAllSettings failed: " + t);
        }
    }

    /**
     * Server-side SettingsProvider hooks installed when com.android.providers.settings is loaded
     * into system_server's child ClassLoader. Intercepts cross-process rewrites from MIUI/XiaoAi.
     */
    public static synchronized void installSettingsProviderHooks(
            XposedModule module, ClassLoader spClassLoader) {
        unhookAll(sSettingsProviderHandles);
        if (spClassLoader == null) return;
        try {
            Class<?> provider = Class.forName(SETTINGS_PROVIDER, false, spClassLoader);
            for (Method m : provider.getDeclaredMethods()) {
                String methodName = m.getName();
                Class<?>[] pts = m.getParameterTypes();
                if ("mutateSecureSetting".equals(methodName)
                        && pts.length >= 2 && pts[0] == String.class && pts[1] == String.class) {
                    m.setAccessible(true);
                    HookHandle h = module.hook(m).intercept(new Hooker() {
                        @Override
                        public Object intercept(Chain chain) throws Throwable {
                            Object[] modifiedArgs = null;
                            if (ModuleConfig.isPowerKeyEnabled(module)) {
                                try {
                                    Object[] args = chain.getArgs().toArray();
                                    if (args.length >= 2
                                            && args[0] instanceof String && args[1] instanceof String) {
                                        String key = (String) args[0];
                                        String val = (String) args[1];
                                        String replacement = HookPolicy.rewriteProtectedSecureSetting(key, val);
                                        if (replacement != null) {
                                            args[1] = replacement;
                                            log(module, "SettingsProvider rewrote " + key + "=" + val + " -> Google");
                                            modifiedArgs = args;
                                        }
                                    }
                                } catch (Throwable t) {
                                    log(module, "SettingsProvider mutateSecureSetting hook error: " + t);
                                }
                            }
                            return modifiedArgs != null ? chain.proceed(modifiedArgs) : chain.proceed();
                        }
                    });
                    sSettingsProviderHandles.add(h);
                } else if ("mutateGlobalSetting".equals(methodName)
                        && pts.length >= 2 && pts[0] == String.class && pts[1] == String.class) {
                    m.setAccessible(true);
                    HookHandle h = module.hook(m).intercept(new Hooker() {
                        @Override
                        public Object intercept(Chain chain) throws Throwable {
                            Object[] modifiedArgs = null;
                            if (ModuleConfig.isPowerKeyEnabled(module)) {
                                try {
                                    Object[] args = chain.getArgs().toArray();
                                    if (args.length >= 2
                                            && Constants.GLOBAL_POWER_LONG_PRESS.equals(args[0])
                                            && args[1] instanceof String
                                            && !String.valueOf(Constants.LONG_PRESS_POWER_ASSIST).equals(args[1])) {
                                        log(module, "SettingsProvider rewrote power_button_long_press="
                                                + args[1] + " -> " + Constants.LONG_PRESS_POWER_ASSIST);
                                        args[1] = String.valueOf(Constants.LONG_PRESS_POWER_ASSIST);
                                        modifiedArgs = args;
                                    }
                                } catch (Throwable t) {
                                    log(module, "SettingsProvider mutateGlobalSetting hook error: " + t);
                                }
                            }
                            return modifiedArgs != null ? chain.proceed(modifiedArgs) : chain.proceed();
                        }
                    });
                    sSettingsProviderHandles.add(h);
                }
            }
            if (!sSettingsProviderHandles.isEmpty()) {
                log(module, "SettingsProvider guard installed handles=" + sSettingsProviderHandles.size());
            }
        } catch (Throwable t) {
            log(module, "SettingsProvider hook failed: " + t);
        }
    }

    /**
     * Client-side Settings$Secure.putStringForUser guard inside system_server.
     */
    private static void hookSettingsRewriteBlock(XposedModule module) {
        try {
            Class<?> secure = Class.forName(
                    "android.provider.Settings$Secure", false, sSystemServerClassLoader);
            for (Method m : secure.getDeclaredMethods()) {
                if (!"putStringForUser".equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length < 3 || pts[1] != String.class || pts[2] != String.class) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        Object[] modifiedArgs = null;
                        if (ModuleConfig.isPowerKeyEnabled(module)) {
                            try {
                                Object[] args = chain.getArgs().toArray();
                                if (args.length >= 3
                                        && args[1] instanceof String && args[2] instanceof String) {
                                    String key = (String) args[1];
                                    String val = (String) args[2];
                                    String replacement = HookPolicy.rewriteProtectedSecureSetting(key, val);
                                    if (replacement != null) {
                                        args[2] = replacement;
                                        log(module, "rewrote " + key + "=" + val + " -> Google");
                                        modifiedArgs = args;
                                    }
                                }
                            } catch (Throwable t) {
                                log(module, "hookSettingsRewriteBlock error: " + t);
                            }
                        }
                        return modifiedArgs != null ? chain.proceed(modifiedArgs) : chain.proceed();
                    }
                });
                sSystemHandles.add(h);
            }
        } catch (Throwable t) {
            log(module, "hookSettingsRewriteBlock failed: " + t);
        }
    }

    /**
     * Installed in com.miui.voiceassist: keeps XiaoAi from re-enabling power_wakeup.
     */
    public static synchronized void installXiaoAiHooks(XposedModule module, ClassLoader cl) {
        unhookAll(sXiaoAiHandles);
        try {
            if (cl == null) return;
            Class<?> editor = Class.forName(
                    "android.app.SharedPreferencesImpl$EditorImpl", false, cl);
            for (Method m : editor.getDeclaredMethods()) {
                if (!"putBoolean".equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != 2 || pts[0] != String.class || pts[1] != boolean.class) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        Object[] modifiedArgs = null;
                        if (ModuleConfig.isPowerKeyEnabled(module)) {
                            try {
                                Object[] args = chain.getArgs().toArray();
                                if (args.length >= 2 && args[0] instanceof String
                                        && HookPolicy.isPowerWakeupKey((String) args[0])) {
                                    args[1] = false;
                                    modifiedArgs = args;
                                }
                            } catch (Throwable t) {
                                log(module, "xiaomi putBoolean hook error: " + t);
                            }
                        }
                        return modifiedArgs != null ? chain.proceed(modifiedArgs) : chain.proceed();
                    }
                });
                sXiaoAiHandles.add(h);
                break;
            }
            Class<?> prefs = Class.forName(
                    "android.app.SharedPreferencesImpl", false, cl);
            for (Method m : prefs.getDeclaredMethods()) {
                if (!"getBoolean".equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != 2 || pts[0] != String.class || pts[1] != boolean.class) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (ModuleConfig.isPowerKeyEnabled(module)) {
                            try {
                                Object arg0 = chain.getArg(0);
                                if (arg0 instanceof String
                                        && HookPolicy.isPowerWakeupKey((String) arg0)) {
                                    return false;
                                }
                            } catch (Throwable t) {
                                log(module, "xiaomi getBoolean hook error: " + t);
                            }
                        }
                        return chain.proceed();
                    }
                });
                sXiaoAiHandles.add(h);
                break;
            }
        } catch (Throwable t) {
            log(module, "installXiaoAiHooks failed: " + t);
        }
    }

    private static Context getSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            return (Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void hookOne(XposedModule module, Method m, String desc) {
        try {
            m.setAccessible(true);
            HookHandle h = module.hook(m).intercept(new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    if (!ModuleConfig.isPowerKeyEnabled(module)) {
                        return chain.proceed();
                    }
                    try {
                        if (consumeTimerFired()) {
                            return skipResult(m);
                        }
                        Object thisObj = chain.getThisObject();
                        if (thisObj != null) {
                            Context ctx = (Context) getField(thisObj, "mContext");
                            if (ctx != null && sendAssist(module, ctx)) {
                                return skipResult(m);
                            }
                        }
                    } catch (Throwable t) {
                        log(module, desc + " callback failed: " + t);
                    }
                    return chain.proceed();
                }
            });
            sSystemHandles.add(h);
        } catch (Throwable t) {
            log(module, "hookOne failed " + desc + ": " + t);
        }
    }

    private static Object skipResult(Method m) {
        Class<?> rt = m.getReturnType();
        if (rt == Void.TYPE) return null;
        if (rt == Boolean.TYPE) return true;
        if (rt == Integer.TYPE) return 0;
        return null;
    }

    private static boolean sendAssist(final XposedModule module, final Context ctx) {
        long now = SystemClock.elapsedRealtime();
        synchronized (POWER_LOCK) {
            if (now - sLastAssistLaunchMs < SEND_ASSIST_DEBOUNCE_MS) {
                logVerbose(module, "sendAssist debounced (" + (now - sLastAssistLaunchMs) + "ms)");
                return true;
            }
            sLastAssistLaunchMs = now;
            sTimerFired = true;
        }

        ensureGoogleVis(module, ctx);

        if (showSessionForActiveService(module)) {
            scheduleFloatyActivityLaunch(module, ctx);
            log(module, "Gemini overlay launched");
            vibrate(module, ctx);
            return true;
        }
        synchronized (POWER_LOCK) {
            // Allow immediate fallback retry if launch failed.
            if (sLastAssistLaunchMs == now) {
                sLastAssistLaunchMs = 0L;
            }
        }
        log(module, "overlay launch failed; fallback to original");
        return false;
    }

    /**
     * Post FloatyActivity slightly after showSessionForActiveService so VoiceInteractionSession
     * has time to snapshot the top activity before the overlay activity covers it.
     */
    private static void scheduleFloatyActivityLaunch(final XposedModule module, final Context ctx) {
        Handler worker;
        synchronized (POWER_LOCK) {
            worker = ensurePowerWorkerHandlerLocked();
        }
        worker.postDelayed(new Runnable() {
            @Override
            public void run() {
                startFloatyActivity(module, ctx);
            }
        }, FLOATY_LAUNCH_DELAY_MS);
    }

    // Executes inside system_server using system_server's own Context (which holds VIBRATE).
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private static void vibrate(XposedModule module, Context ctx) {
        if (!ModuleConfig.isHapticEnabled(module)) {
            return;
        }
        synchronized (POWER_LOCK) {
            if (sVibrated) return;
            sVibrated = true;
        }
        try {
            Vibrator vibrator = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = ctx.getSystemService(VibratorManager.class);
                if (vm != null) {
                    vibrator = vm.getDefaultVibrator();
                }
            } else {
                Object svc = ctx.getSystemService(Context.VIBRATOR_SERVICE);
                if (svc instanceof Vibrator) {
                    vibrator = (Vibrator) svc;
                }
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean startFloatyActivity(XposedModule module, Context ctx) {
        long token = Binder.clearCallingIdentity();
        try {
            Intent intent = new Intent();
            intent.setComponent(ComponentName.unflattenFromString(FLOATY_ACTIVITY));
            intent.addFlags(FLOATY_ACTIVITY_FLAGS);
            if (startActivityForCurrentUser(ctx, intent)) {
                return true;
            }
            ctx.startActivity(intent);
            return true;
        } catch (Throwable t) {
            log(module, "startFloatyActivity failed: " + t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean startActivityForCurrentUser(Context ctx, Intent intent) {
        try {
            Field currentField = UserHandle.class.getDeclaredField("CURRENT");
            currentField.setAccessible(true);
            UserHandle currentUser = (UserHandle) currentField.get(null);
            Method startAsUser = ctx.getClass().getMethod(
                    "startActivityAsUser", Intent.class, UserHandle.class);
            startAsUser.invoke(ctx, intent, currentUser);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureGoogleVis(XposedModule module, Context ctx) {
        try {
            String cur = Settings.Secure.getString(ctx.getContentResolver(),
                    Constants.SECURE_VOICE_INTERACT);
            if (!Constants.GSB_ASSIST_SERVICE.equals(cur)) {
                Settings.Secure.putString(ctx.getContentResolver(),
                        Constants.SECURE_VOICE_INTERACT, Constants.GSB_ASSIST_SERVICE);
                log(module, "forced voice_interaction_service to Google");
            }
        } catch (Throwable t) {
            log(module, "ensureGoogleVis failed: " + t);
        }
    }

    private static boolean showSessionForActiveService(XposedModule module) {
        try {
            Object svc = getVoiceInteractionService();
            if (svc == null) return false;
            Method m = null;
            for (Method cand : svc.getClass().getMethods()) {
                if (!"showSessionForActiveService".equals(cand.getName())) continue;
                if (isShowSessionSignature(cand.getParameterTypes())) {
                    m = cand;
                    break;
                }
            }
            if (m == null) {
                for (Method cand : svc.getClass().getDeclaredMethods()) {
                    if ("showSessionForActiveService".equals(cand.getName())
                            && isShowSessionSignature(cand.getParameterTypes())) {
                        m = cand;
                        break;
                    }
                }
            }
            if (m == null) return false;
            m.setAccessible(true);
            Object[] args = buildShowSessionArgs(m.getParameterTypes());
            Object result = m.invoke(svc, args);
            return !(result instanceof Boolean) || (Boolean) result;
        } catch (Throwable t) {
            log(module, "showSessionForActiveService failed: " + t);
            return false;
        }
    }

    private static boolean isShowSessionSignature(Class<?>[] pts) {
        boolean hasBundle = false;
        boolean hasFlags = false;
        for (Class<?> pt : pts) {
            if (pt == Bundle.class) {
                hasBundle = true;
            } else if (pt == int.class || pt == Integer.class) {
                hasFlags = true;
            } else if (pt == String.class
                    || pt == boolean.class
                    || pt == Boolean.class
                    || pt == IBinder.class
                    || (pt.isInterface() && pt.getSimpleName().endsWith("Callback"))) {
                // accepted optional parameter
            } else {
                return false;
            }
        }
        return hasBundle && hasFlags;
    }

    private static Object[] buildShowSessionArgs(Class<?>[] pts) {
        Object[] args = new Object[pts.length];
        for (int i = 0; i < pts.length; i++) {
            Class<?> pt = pts[i];
            if (pt == Bundle.class) {
                args[i] = assistArgs();
            } else if (pt == int.class || pt == Integer.class) {
                args[i] = SHOW_POWER_ASSIST_WITH_SCREENSHOT;
            } else if (pt == boolean.class || pt == Boolean.class) {
                args[i] = true;
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    private static Bundle assistArgs() {
        Bundle args = new Bundle();
        args.putInt("invocation_type", 7);
        args.putString("invocation_source", "POWER_LONG_PRESS");
        args.putBoolean("request_assist_structure", true);
        args.putBoolean("request_assist_screenshot", true);
        return args;
    }

    private static Object getVoiceInteractionService() throws Exception {
        Object binder = serviceManagerGet("voiceinteraction");
        if (binder == null) return null;
        Class<?> stub = Class.forName("com.android.internal.app.IVoiceInteractionManagerService$Stub");
        return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
    }

    private static Object serviceManagerGet(String name) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return sm.getMethod("getService", String.class).invoke(null, name);
    }

    private static void unhookAll(List<HookHandle> handles) {
        for (HookHandle h : handles) {
            try {
                h.unhook();
            } catch (Throwable ignored) {
            }
        }
        handles.clear();
    }

    private static Method findMethod(Class<?> clazz, String name, Class<?>... pts) {
        try {
            return clazz.getMethod(name, pts);
        } catch (Throwable ignored) {
        }
        try {
            return clazz.getDeclaredMethod(name, pts);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object getField(Object owner, String name) {
        Class<?> c = owner.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(owner);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static void setField(Object owner, String name, Object value) {
        Class<?> c = owner.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(owner, value);
                return;
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
    }

    private static void logVerbose(XposedModule module, String msg) {
        if (ModuleConfig.isVerboseLogging(module)) {
            log(module, msg);
        }
    }

    private static void log(XposedModule module, String msg) {
        try {
            if (module != null) {
                module.log(android.util.Log.INFO, TAG, msg);
            } else {
                android.util.Log.i(TAG, msg);
            }
        } catch (Throwable ignored) {
        }
    }
}
