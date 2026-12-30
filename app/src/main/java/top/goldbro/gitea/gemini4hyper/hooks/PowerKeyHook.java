package top.goldbro.gitea.gemini4hyper.hooks;

import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.getField;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logError;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logVerbose;

import android.content.Context;

import top.goldbro.gitea.gemini4hyper.ModuleConfig;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Turns a power-key long press into Gemini by overriding HyperOS's own power-key rule. The system
 * gesture detector keeps handling key combinations, multi-press and release.
 */
public final class PowerKeyHook {

    private static final String POWER_KEY_RULE =
            "com.android.server.input.shortcut.singlekeyrule.PowerKeyRule";

    private PowerKeyHook() {}

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            Class<?> rule = Class.forName(POWER_KEY_RULE, false, cl);
            hook(module, rule, "getMiuiLongPressTimeoutMs",
                    chain -> ModuleConfig.isPowerKeyEnabled(module)
                            ? (Object) (long) ModuleConfig.getPowerLongPressMs(module)
                            : chain.proceed());
            hook(module, rule, "onMiuiLongPress", chain -> {
                if (!ModuleConfig.isPowerKeyEnabled(module)) return chain.proceed();
                onLongPress(module, chain.getThisObject(), chain.getArg(0));
                return null;
            });
            // HyperOS only arms the very long press when a long-press function is assigned to the key.
            hook(module, rule, "miuiSupportVeryLongPress",
                    chain -> ModuleConfig.isPowerKeyEnabled(module) ? (Object) true : chain.proceed());
            hook(module, rule, "onMiuiVeryLongPress", chain -> {
                if (!ModuleConfig.isPowerKeyEnabled(module)) return chain.proceed();
                onVeryLongPress(module, chain.getThisObject());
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

    private static void hook(XposedModule module, Class<?> rule, String name, Hooker hooker) {
        for (Method m : rule.getDeclaredMethods()) {
            if (name.equals(m.getName())) {
                module.hook(m).intercept(hooker);
                log(module, rule.getSimpleName() + "." + name + " hooked");
                return;
            }
        }
        log(module, rule.getSimpleName() + "." + name + " not found");
    }

    private static void onLongPress(XposedModule module, Object rule, Object event) {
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
            HookUtil.worker().post(() -> GeminiLauncher.launch(module, "POWER_LONG_PRESS"));
        } catch (Throwable t) {
            logError(module, "power long press failed", t);
        }
    }

    private static void onVeryLongPress(XposedModule module, Object rule) {
        try {
            if (Boolean.FALSE.equals(getField(rule, "mIsKeyDown"))) return;
            markPowerKeyHandled(rule);
            Object policy = getField(rule, "mWindowManagerPolicy");
            HookUtil.findMethod(policy.getClass(), "showGlobalActions").invoke(policy);
        } catch (Throwable t) {
            logError(module, "power menu failed", t);
        }
    }

    /** Keeps the release of the key from turning the screen off. */
    private static void markPowerKeyHandled(Object rule) throws ReflectiveOperationException {
        Object policy = getField(rule, "mWindowManagerPolicy");
        HookUtil.findMethod(policy.getClass(), "setPowerKeyHandled", boolean.class).invoke(policy, true);
    }
}
