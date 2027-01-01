package top.goldbro.gemini4hyper.hooks;

import static top.goldbro.gemini4hyper.hooks.HookUtil.getField;
import static top.goldbro.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logError;
import static top.goldbro.gemini4hyper.hooks.HookUtil.logVerbose;

import android.content.Context;
import android.view.KeyEvent;

import top.goldbro.gemini4hyper.ModuleConfig;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Turns a power-key long press into Gemini by overriding HyperOS's own power-key rule. The system
 * gesture detector keeps handling key combinations, multi-press and release.
 */
public final class PowerKeyHook {

    private static final String POWER_KEY_RULE =
            "com.android.server.input.shortcut.singlekeyrule.PowerKeyRule";

    private static final AtomicReference<Object> PENDING_RELEASE = new AtomicReference<>();

    private PowerKeyHook() {}

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            Class<?> rule = Class.forName(POWER_KEY_RULE, false, cl);
            hook(module, rule, "getMiuiLongPressTimeoutMs",
                    chain -> ModuleConfig.isPowerKeyEnabled(module)
                            ? (Object) (long) ModuleConfig.getPowerLongPressMs(module)
                            : chain.proceed());
            boolean supportsRelease = hook(module, rule, "onMiuiLongPressKeyUp", chain -> {
                Object owner = chain.getThisObject();
                boolean pending = PENDING_RELEASE.compareAndSet(owner, null);
                KeyEvent event = (KeyEvent) chain.getArg(0);
                Object result = chain.proceed();
                if (pending && !event.isCanceled() && ModuleConfig.isPowerKeyEnabled(module)
                        && event.getEventTime() - event.getDownTime() < ModuleConfig.getPowerMenuMs(module)) {
                    GeminiLauncher.postLaunch(module, "POWER_LONG_PRESS", null);
                }
                return result;
            });
            hook(module, rule, "onMiuiLongPress", chain -> {
                if (!ModuleConfig.isPowerKeyEnabled(module)) return chain.proceed();
                onLongPress(module, chain.getThisObject(), chain.getArg(0), supportsRelease);
                return null;
            });
            // HyperOS only arms the very long press when a long-press function is assigned to the key.
            hook(module, rule, "miuiSupportVeryLongPress",
                    chain -> ModuleConfig.isPowerKeyEnabled(module) ? (Object) true : chain.proceed());
            hook(module, rule, "onMiuiVeryLongPress", chain -> {
                PENDING_RELEASE.set(null);
                if (!ModuleConfig.isPowerKeyEnabled(module)
                        || !onVeryLongPress(module, chain.getThisObject())) return chain.proceed();
                return null;
            });
            // PowerKeyRule inherits this one, so the hook also sees the rules of other keys.
            hook(module, rule.getSuperclass(), "getVeryLongPressTimeoutMs",
                    chain -> rule.isInstance(chain.getThisObject())
                            && ModuleConfig.isPowerKeyEnabled(module)
                            ? (Object) (long) ModuleConfig.getPowerMenuMs(module)
                            : chain.proceed());
        } catch (Throwable t) {
            logError(module, "power key hook failed", t);
        }
    }

    private static boolean hook(XposedModule module, Class<?> rule, String name, Hooker hooker) {
        for (Method m : rule.getDeclaredMethods()) {
            if (name.equals(m.getName())) {
                module.hook(m).intercept(hooker);
                log(module, rule.getSimpleName() + "." + name + " hooked");
                return true;
            }
        }
        log(module, rule.getSimpleName() + "." + name + " not found");
        return false;
    }

    private static void onLongPress(XposedModule module, Object rule, Object event, boolean supportsRelease) {
        PENDING_RELEASE.set(null);
        try {
            if (Boolean.FALSE.equals(getField(rule, "mIsKeyDown"))) return;
            // SingleKeyGestureEvent.wasInteractiveOnGestureStart() returns the opposite of its name.
            if (Boolean.TRUE.equals(getField(event, "mBeganFromNonInteractive"))) {
                logVerbose(module, "long press ignored: screen was off");
                return;
            }
            Context ctx = HookUtil.systemContext();
            if (GeminiLauncher.isKeyguardLocked(ctx) && !ModuleConfig.isAllowLockscreen(module)) {
                logVerbose(module, "long press ignored: device locked");
                return;
            }
            markPowerKeyHandled(rule);
            // An already-dispatched cold session can close the power menu even without a retry.
            int gap = ModuleConfig.getPowerMenuMs(module) - ModuleConfig.getPowerLongPressMs(module);
            if (supportsRelease && gap <= GeminiLauncher.COLD_START_CHECK_DELAY_MS) {
                PENDING_RELEASE.set(rule);
            } else {
                GeminiLauncher.postLaunch(module, "POWER_LONG_PRESS", null);
            }
        } catch (Throwable t) {
            logError(module, "power long press failed", t);
        }
    }

    private static boolean onVeryLongPress(XposedModule module, Object rule) {
        try {
            if (Boolean.FALSE.equals(getField(rule, "mIsKeyDown"))) return true;
            GeminiLauncher.cancelPendingLaunch();
            markPowerKeyHandled(rule);
            Object policy = getField(rule, "mWindowManagerPolicy");
            HookUtil.findMethod(policy.getClass(), "showGlobalActions").invoke(policy);
            return true;
        } catch (Throwable t) {
            logError(module, "power menu failed", t);
            return false;
        }
    }

    /** The original rule does this too, before it acts on a long press. */
    private static void markPowerKeyHandled(Object rule) throws ReflectiveOperationException {
        Object policy = getField(rule, "mWindowManagerPolicy");
        HookUtil.findMethod(policy.getClass(), "setPowerKeyHandled", boolean.class).invoke(policy, true);
    }
}
