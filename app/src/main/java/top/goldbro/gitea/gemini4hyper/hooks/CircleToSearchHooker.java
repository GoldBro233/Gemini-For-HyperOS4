package top.goldbro.gitea.gemini4hyper.hooks;

import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.findMethod;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.log;
import static top.goldbro.gitea.gemini4hyper.hooks.HookUtil.logError;

import android.annotation.SuppressLint;
import android.os.Binder;
import android.os.IBinder;

import top.goldbro.gitea.gemini4hyper.AssistBridgeClient;
import top.goldbro.gitea.gemini4hyper.Constants;
import top.goldbro.gitea.gemini4hyper.ModuleConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Enables Circle to Search (Contextual Search) in system_server, and the Pixel identity the Google
 * App requires for it.
 */
public final class CircleToSearchHooker {

    private CircleToSearchHooker() {}

    private static final int ENTRY_POINT_LONG_PRESS_NAV_HANDLE = 1;

    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();

    // ---- system_server ----

    public static void installSystemServer(XposedModule module, ClassLoader cl) {
        hookDeviceHasConfigString(module, cl);
        hookContextualSearchManager(module, cl);
        hookContextualSearchCallers(module, cl);
    }

    /**
     * Makes system_server start the contextual search service, which it skips without a configured
     * package. This is decided once at boot, so it must not depend on the switch.
     */
    private static void hookDeviceHasConfigString(XposedModule module, ClassLoader cl) {
        try {
            int packageResId = Class.forName("com.android.internal.R$string", false, cl)
                    .getField("config_defaultContextualSearchPackageName").getInt(null);
            for (Method m : Class.forName("com.android.server.SystemServer", false, cl)
                    .getDeclaredMethods()) {
                if (!"deviceHasConfigString".equals(m.getName())) continue;
                module.hook(m).intercept(chain ->
                        Objects.equals(chain.getArg(1), packageResId) ? (Object) true : chain.proceed());
            }
        } catch (Throwable t) {
            logError(module, "deviceHasConfigString hook failed", t);
        }
    }

    /** Permission bypass (scoped to authorized BYPASS calls) + Google as the search provider. */
    private static void hookContextualSearchManager(XposedModule module, ClassLoader cl) {
        try {
            Class<?> service = Class.forName(
                    "com.android.server.contextualsearch.ContextualSearchManagerService", false, cl);
            Method enforce = findMethod(service, "enforcePermission", String.class);
            module.hook(enforce).intercept(
                    chain -> BYPASS.get() == Boolean.TRUE ? null : chain.proceed());
            Method getPackage = findMethod(service, "getContextualSearchPackageName");
            module.hook(getPackage).intercept(chain -> {
                if (BYPASS.get() == Boolean.TRUE) return Constants.GSB_PKG;
                String original = (String) chain.proceed();
                return (original == null || original.isEmpty())
                        && ModuleConfig.isCircleToSearchEnabled(module) ? Constants.GSB_PKG : original;
            });
        } catch (Throwable t) {
            logError(module, "ContextualSearchManager hook failed", t);
        }
    }

    /** Lets allowlisted callers start contextual search; others hit the native permission checks. */
    private static void hookContextualSearchCallers(XposedModule module, ClassLoader cl) {
        try {
            Class<?> stub = Class.forName(
                    "com.android.server.contextualsearch.ContextualSearchManagerService"
                            + "$ContextualSearchManagerStub", false, cl);
            for (Method m : stub.getDeclaredMethods()) {
                String name = m.getName();
                if (!"startContextualSearch".equals(name)
                        && !"startContextualSearchForApp".equals(name)) continue;
                module.hook(m).intercept(chain -> {
                    int uid = Binder.getCallingUid();
                    if (!ModuleConfig.isCircleToSearchEnabled(module)
                            || !HookPolicy.isAllowedContextualSearchCaller(uid, packagesForUid(uid))) {
                        return chain.proceed();
                    }
                    log(module, "startContextualSearch bridged (callerUid=" + uid + ")");
                    return withPermissionBypass(chain::proceed);
                });
            }
            log(module, "contextual search hooked");
        } catch (Throwable t) {
            logError(module, "contextual search caller hook failed", t);
        }
    }

    private static String[] packagesForUid(int uid) {
        long token = Binder.clearCallingIdentity();
        try {
            return HookUtil.systemContext().getPackageManager().getPackagesForUid(uid);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    /** Opens Circle to Search. Runs inside system_server. */
    static boolean trigger(XposedModule module) {
        if (!ModuleConfig.isCircleToSearchEnabled(module)) return false;
        try {
            return withPermissionBypass(() -> startContextualSearch(module));
        } catch (Throwable t) {
            logError(module, "Circle to Search failed", t);
            return false;
        }
    }

    private static boolean startContextualSearch(XposedModule module) throws Exception {
        IBinder binder = (IBinder) AssistBridgeClient.serviceManagerGet("contextual_search");
        if (binder == null) {
            log(module, "contextual_search service is not running");
            return false;
        }
        Object service = Class.forName("android.app.contextualsearch.IContextualSearchManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
        for (Method m : service.getClass().getDeclaredMethods()) {
            if (!"startContextualSearch".equals(m.getName())) continue;
            m.setAccessible(true);
            // Newer releases add an optional ContextualSearchConfig.
            Object[] args = new Object[m.getParameterCount()];
            args[0] = ENTRY_POINT_LONG_PRESS_NAV_HANDLE;
            m.invoke(service, args);
            log(module, "Circle to Search requested");
            return true;
        }
        log(module, "startContextualSearch not found");
        return false;
    }

    // ---- Google App process ----

    /**
     * Spoofs Build fields, SystemProperties, and Pixel Experience system features
     * exclusively inside the Google App process.
     */
    public static void installGoogleDeviceSpoof(XposedModule module, ClassLoader cl) {
        if (!ModuleConfig.isSpoofEnabled(module)) {
            log(module, "Pixel spoof disabled");
            return;
        }
        try {
            Class<?> build = Class.forName("android.os.Build", false, cl);
            int applied = 0;
            for (Map.Entry<String, String> field : HookPolicy.SPOOFED_BUILD_FIELDS.entrySet()) {
                if (setStaticField(module, build, field.getKey(), field.getValue())) applied++;
            }
            hookStringQuery(module, Class.forName("android.os.SystemProperties", false, cl), "get",
                    HookPolicy::resolveSpoofProperty);
            hookStringQuery(module, Class.forName("android.app.ApplicationPackageManager", false, cl),
                    "hasSystemFeature", name -> HookPolicy.isSpoofedPixelFeature(name) ? true : null);
            log(module, "Pixel spoof applied buildFields=" + applied + "/"
                    + HookPolicy.SPOOFED_BUILD_FIELDS.size());
        } catch (Throwable t) {
            logError(module, "Pixel spoof failed", t);
        }
    }

    /** Overrides every overload that looks up its first argument, unless the answer is null. */
    private static void hookStringQuery(XposedModule module, Class<?> owner, String method,
            Function<String, Object> answer) {
        Hooker hooker = chain -> {
            Object spoofed = answer.apply((String) chain.getArg(0));
            return spoofed != null ? spoofed : chain.proceed();
        };
        for (Method m : owner.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (method.equals(m.getName()) && params.length > 0 && params[0] == String.class) {
                module.hook(m).intercept(hooker);
            }
        }
    }

    // ---- helpers ----

    private static <T> T withPermissionBypass(ThrowingSupplier<T> block) throws Throwable {
        Boolean previous = BYPASS.get();
        long token = Binder.clearCallingIdentity();
        BYPASS.set(Boolean.TRUE);
        try {
            return block.get();
        } finally {
            if (previous == null) BYPASS.remove(); else BYPASS.set(previous);
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean setStaticField(
            XposedModule module, Class<?> clazz, String name, Object value) {
        try {
            Field f = clazz.getDeclaredField(name);
            f.setAccessible(true);
            return putStaticFieldWithUnsafe(f, value) && Objects.equals(value, f.get(null));
        } catch (Throwable t) {
            logError(module, "Build." + name + " spoof failed", t);
            return false;
        }
    }

    private static boolean putStaticFieldWithUnsafe(Field field, Object value) throws Throwable {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafeField = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafeField.setAccessible(true);
        Object unsafe = theUnsafeField.get(null);
        if (unsafe == null) return false;

        Object base;
        long offset;
        try {
            Method baseMethod = unsafeClass.getMethod("staticFieldBase", Field.class);
            Method offsetMethod = unsafeClass.getMethod("staticFieldOffset", Field.class);
            base = baseMethod.invoke(unsafe, field);
            offset = (Long) offsetMethod.invoke(unsafe, field);
        } catch (NoSuchMethodException artFallback) {
            // Android ART stores static fields directly on the declaring Class<?> object.
            // Unsafe.objectFieldOffset rejects static fields, so read Field.offset (an instance field
            // of java.lang.reflect.Field) or Field.getOffset() to obtain the exact slot offset.
            base = field.getDeclaringClass();
            offset = resolveArtFieldOffset(unsafeClass, unsafe, field);
            if (offset <= 0) return false;
        }
        Method putObject = unsafeClass.getMethod(
                "putObject", Object.class, long.class, Object.class);
        putObject.invoke(unsafe, base, offset, value);
        return true;
    }

    @SuppressLint({"SoonBlockedPrivateApi", "DiscouragedPrivateApi"})
    private static long resolveArtFieldOffset(
            Class<?> unsafeClass, Object unsafe, Field targetField) throws Throwable {
        try {
            Method getOffset = Field.class.getDeclaredMethod("getOffset");
            getOffset.setAccessible(true);
            Object off = getOffset.invoke(targetField);
            if (off instanceof Integer) {
                return ((Integer) off).longValue();
            }
        } catch (Throwable ignored) {
        }
        Field offsetField = Field.class.getDeclaredField("offset");
        Method objOffset = unsafeClass.getMethod("objectFieldOffset", Field.class);
        long metaOffset = (Long) objOffset.invoke(unsafe, offsetField);
        Method getInt = unsafeClass.getMethod("getInt", Object.class, long.class);
        return ((Integer) getInt.invoke(unsafe, targetField, metaOffset)).longValue();
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Throwable;
    }
}
