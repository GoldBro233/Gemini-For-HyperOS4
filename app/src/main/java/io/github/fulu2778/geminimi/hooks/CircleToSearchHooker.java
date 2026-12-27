package io.github.fulu2778.geminimi.hooks;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Android 15+ Circle to Search (Contextual Search) bridge for HyperOS 4.
 *
 * - XiaoAi process: intercepts white-bar ACTION_ASSIST on VoiceService.onStartCommand and
 *   redirects to IContextualSearchManager.startContextualSearch(1).
 * - system_server: enables CS service via deviceHasConfigString, authorizes allowlisted callers
 *   on ContextualSearchManagerStub.startContextualSearch*, and resolves provider to Google.
 * - Google App process: spoofs Build fields and ro.product/ro.build SystemProperties.
 */
public final class CircleToSearchHooker {

    private CircleToSearchHooker() {}

    private static final long REDIRECT_DEBOUNCE_MS = 1000L;

    private static final List<HookHandle> sSystemHandles = new ArrayList<>();
    private static final List<HookHandle> sXiaoAiHandles = new ArrayList<>();
    private static final List<HookHandle> sGoogleHandles = new ArrayList<>();
    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();

    private static volatile ClassLoader sSystemServerClassLoader;
    private static volatile long sLastRedirectMs;

    // ---- system_server ----

    public static synchronized void installSystemServer(XposedModule module, ClassLoader cl) {
        unhookAll(sSystemHandles);
        if (cl != null) sSystemServerClassLoader = cl;
        if (sSystemServerClassLoader == null) return;
        try {
            hookDeviceHasConfigString(module);
            hookContextualSearchManager(module);
            hookNativeLauncherTrigger(module);
            log(module, "CS system-server installed handles=" + sSystemHandles.size());
        } catch (Throwable t) {
            log(module, "CS installSystemServer failed: " + t);
        }
    }

    /** SystemServer.deviceHasConfigString(Context, int) -> true for CS package config. */
    private static void hookDeviceHasConfigString(XposedModule module) {
        try {
            Class<?> rString = Class.forName(
                    "com.android.internal.R$string", false, sSystemServerClassLoader);
            final int pkgResId = rString.getField(
                    "config_defaultContextualSearchPackageName").getInt(null);
            Class<?> ss = Class.forName("com.android.server.SystemServer",
                    false, sSystemServerClassLoader);
            for (Method m : ss.getDeclaredMethods()) {
                if (!"deviceHasConfigString".equals(m.getName())) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        Object arg1 = chain.getArg(1);
                        if (arg1 instanceof Integer
                                && (Integer) arg1 == pkgResId
                                && ModuleConfig.isCircleToSearchEnabled(module)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
            }
        } catch (Throwable t) {
            log(module, "deviceHasConfigString hook failed: " + t);
        }
    }

    /** Permission bypass (scoped to authorized BYPASS calls) + Google CS provider fallback. */
    private static void hookContextualSearchManager(XposedModule module) {
        try {
            Class<?> csms = Class.forName(
                    "com.android.server.contextualsearch.ContextualSearchManagerService",
                    false, sSystemServerClassLoader);
            for (Method m : csms.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] pts = m.getParameterTypes();
                boolean isEnforce = "enforcePermission".equals(name)
                        && pts.length == 1 && pts[0] == String.class;
                boolean isGetPkg = "getContextualSearchPackageName".equals(name)
                        && pts.length == 0;
                if (!isEnforce && !isGetPkg) continue;
                m.setAccessible(true);
                final boolean wantPkg = isGetPkg;
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (BYPASS.get() == Boolean.TRUE) {
                            return wantPkg ? Constants.GSB_PKG : null;
                        }
                        if (wantPkg && ModuleConfig.isCircleToSearchEnabled(module)) {
                            Object original = chain.proceed();
                            if (original instanceof String && !((String) original).isEmpty()) {
                                return original;
                            }
                            return Constants.GSB_PKG;
                        }
                        return chain.proceed();
                    }
                });
                sSystemHandles.add(h);
            }
        } catch (Throwable t) {
            log(module, "ContextualSearchManager hook failed: " + t);
        }
    }

    /**
     * Bridges startContextualSearch* ONLY for allowlisted callers (system / XiaoAi / MIUI Home /
     * SystemUI / Google App). Unauthorized third-party callers fall through to native permission checks.
     */
    private static void hookNativeLauncherTrigger(XposedModule module) {
        try {
            Class<?> stub = Class.forName(
                    "com.android.server.contextualsearch.ContextualSearchManagerService"
                            + "$ContextualSearchManagerStub", false, sSystemServerClassLoader);
            for (Method m : stub.getDeclaredMethods()) {
                String name = m.getName();
                if (!"startContextualSearch".equals(name)
                        && !"startContextualSearchForApp".equals(name)) continue;
                if (m.getReturnType() != Void.TYPE) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (!ModuleConfig.isCircleToSearchEnabled(module)) {
                            return chain.proceed();
                        }
                        int callingUid = Binder.getCallingUid();
                        String[] callerPackages = resolvePackagesForUid(chain.getThisObject(), callingUid);
                        if (!HookPolicy.isAllowedContextualSearchCaller(callingUid, callerPackages)) {
                            log(module, "Rejected unauthorized startContextualSearch from uid=" + callingUid);
                            return chain.proceed();
                        }
                        log(module, "startContextualSearch bridged (callerUid=" + callingUid + ")");
                        return withPermissionBypass(() -> {
                            long token = Binder.clearCallingIdentity();
                            try {
                                return chain.proceed();
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                        });
                    }
                });
                sSystemHandles.add(h);
            }
        } catch (Throwable t) {
            log(module, "native launcher trigger hook failed: " + t);
        }
    }

    private static String[] resolvePackagesForUid(Object stubObj, int uid) {
        Context ctx = resolveServiceContext(stubObj);
        if (ctx == null) return null;
        long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm != null ? pm.getPackagesForUid(uid) : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Context resolveServiceContext(Object stubObj) {
        if (stubObj != null) {
            try {
                Field outer = stubObj.getClass().getDeclaredField("this$0");
                outer.setAccessible(true);
                Object service = outer.get(stubObj);
                if (service != null) {
                    Method getContext = service.getClass().getMethod("getContext");
                    Object ctx = getContext.invoke(service);
                    if (ctx instanceof Context) {
                        return (Context) ctx;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Object ctx = thread.getClass().getMethod("getSystemContext").invoke(thread);
            if (ctx instanceof Context) {
                return (Context) ctx;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---- Google App process ----

    /** Spoofs Build fields and ro.product/ro.build SystemProperties so Google enables CS UI. */
    public static synchronized void installGoogleDeviceSpoof(XposedModule module, ClassLoader cl) {
        unhookAll(sGoogleHandles);
        if (cl == null) return;
        if (!ModuleConfig.isCircleToSearchEnabled(module) || !ModuleConfig.isSpoofEnabled(module)) {
            log(module, "CS device spoof disabled by config");
            return;
        }
        try {
            final ModuleConfig.DeviceProfile profile = ModuleConfig.getSpoofProfile(module);
            Class<?> build = Class.forName("android.os.Build", false, cl);
            int applied = 0;
            if (setStaticField(build, "MANUFACTURER", profile.manufacturer)) applied++;
            if (setStaticField(build, "BRAND", profile.brand)) applied++;
            if (setStaticField(build, "MODEL", profile.model)) applied++;
            if (setStaticField(build, "DEVICE", profile.device)) applied++;
            if (setStaticField(build, "PRODUCT", profile.product)) applied++;
            if (setStaticField(build, "HARDWARE", profile.hardware)) applied++;
            if (setStaticField(build, "FINGERPRINT", profile.fingerprint)) applied++;

            int sysPropHooks = hookSystemProperties(module, cl, profile);
            if (applied > 0 || sysPropHooks > 0) {
                log(module, "CS device spoof applied profile=" + profile.id
                        + " buildFields=" + applied + "/7 sysPropHooks=" + sysPropHooks);
            } else {
                log(module, "CS device spoof FAILED: no Build fields or SystemProperties hooked");
            }
        } catch (Throwable t) {
            log(module, "CS device spoof failed: " + t);
        }
    }

    private static int hookSystemProperties(
            final XposedModule module, ClassLoader cl, final ModuleConfig.DeviceProfile profile) {
        int hooked = 0;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties", false, cl);
            for (Method m : sp.getDeclaredMethods()) {
                if (!"get".equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                boolean isGet1 = pts.length == 1 && pts[0] == String.class;
                boolean isGet2 = pts.length == 2 && pts[0] == String.class && pts[1] == String.class;
                if (!isGet1 && !isGet2) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String) {
                                String spoofed = HookPolicy.resolveSpoofProperty((String) arg0, profile);
                                if (spoofed != null) {
                                    return spoofed;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }
                });
                sGoogleHandles.add(h);
                hooked++;
            }
        } catch (Throwable t) {
            log(module, "SystemProperties spoof hook failed: " + t);
        }
        return hooked;
    }

    // ---- XiaoAi process ----

    /** Redirects white-bar ACTION_ASSIST routed to VoiceService into Circle to Search. */
    public static synchronized void installXiaoAiVoiceRedirect(XposedModule module, ClassLoader cl) {
        unhookAll(sXiaoAiHandles);
        if (cl == null) return;
        try {
            Class<?> vs = Class.forName("com.xiaomi.voiceassistant.VoiceService", false, cl);
            for (Method m : vs.getDeclaredMethods()) {
                if (!"onStartCommand".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 3) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        if (!ModuleConfig.isCircleToSearchEnabled(module)) {
                            return chain.proceed();
                        }
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof Intent
                                    && Intent.ACTION_ASSIST.equals(((Intent) arg0).getAction())) {
                                long now = SystemClock.elapsedRealtime();
                                if (now - sLastRedirectMs < REDIRECT_DEBOUNCE_MS) {
                                    return Service.START_NOT_STICKY;
                                }
                                log(module, "white-bar ACTION_ASSIST -> Circle to Search");
                                if (triggerContextualSearch(module, 1)) {
                                    sLastRedirectMs = now;
                                    return Service.START_NOT_STICKY;
                                }
                                log(module, "CS trigger failed; falling back to original VoiceService");
                            }
                        } catch (Throwable t) {
                            log(module, "voice redirect err: " + t);
                        }
                        return chain.proceed();
                    }
                });
                sXiaoAiHandles.add(h);
                log(module, "VoiceService.onStartCommand hooked");
                return;
            }
            log(module, "VoiceService.onStartCommand not found");
        } catch (Throwable t) {
            log(module, "installXiaoAiVoiceRedirect failed: " + t);
        }
    }

    // ---- CS invocation ----

    private static boolean triggerContextualSearch(XposedModule module, int entryPoint) {
        try {
            IBinder cs = (IBinder) serviceManagerGet("contextual_search");
            if (cs == null) return false;
            Class<?> stub = Class.forName(
                    "android.app.contextualsearch.IContextualSearchManager$Stub");
            Object icsm = stub.getMethod("asInterface", IBinder.class).invoke(null, cs);
            Class<?> icsmClass = Class.forName(
                    "android.app.contextualsearch.IContextualSearchManager");
            Method start;
            try {
                start = icsmClass.getDeclaredMethod("startContextualSearch", int.class);
            } catch (NoSuchMethodException e) {
                Class<?> cfg = Class.forName("android.app.contextualsearch.ContextualSearchConfig");
                start = icsmClass.getDeclaredMethod("startContextualSearch", int.class, cfg);
            }
            start.setAccessible(true);
            Object[] args = start.getParameterTypes().length == 1
                    ? new Object[]{entryPoint}
                    : new Object[]{entryPoint, null};
            start.invoke(icsm, args);
            return true;
        } catch (Throwable t) {
            log(module, "triggerContextualSearch failed: " + t);
            return false;
        }
    }

    private static Object serviceManagerGet(String name) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return sm.getMethod("getService", String.class).invoke(null, name);
    }

    // ---- helpers ----

    private static <T> T withPermissionBypass(ThrowingSupplier<T> block) throws Throwable {
        Boolean prev = BYPASS.get();
        BYPASS.set(Boolean.TRUE);
        try {
            return block.get();
        } finally {
            if (prev == null) BYPASS.remove(); else BYPASS.set(prev);
        }
    }

    private static boolean setStaticField(Class<?> clazz, String name, Object value) {
        try {
            Field f = clazz.getDeclaredField(name);
            f.setAccessible(true);
            // Strategy 1: sun.misc.Unsafe bypasses static final and Android 17 hidden-API restrictions
            // on Field.accessFlags.
            if (putStaticFieldWithUnsafe(f, value)) {
                return Objects.equals(value, f.get(null));
            }
            // Strategy 2: fallback to clearing Modifier.FINAL on older Android versions.
            try {
                Field accessFlags = Field.class.getDeclaredField("accessFlags");
                accessFlags.setAccessible(true);
                accessFlags.setInt(f, f.getModifiers() & ~Modifier.FINAL);
            } catch (Throwable ignored) {
            }
            f.set(null, value);
            return Objects.equals(value, f.get(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean putStaticFieldWithUnsafe(Field field, Object value) {
        try {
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
                // Android ART stores static fields directly on the declaring Class<?> object
                // and exposes objectFieldOffset(Field) on sun.misc.Unsafe.
                Method objOffsetMethod = unsafeClass.getMethod("objectFieldOffset", Field.class);
                base = field.getDeclaringClass();
                offset = (Long) objOffsetMethod.invoke(unsafe, field);
            }
            Method putObject = unsafeClass.getMethod(
                    "putObject", Object.class, long.class, Object.class);
            putObject.invoke(unsafe, base, offset, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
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

    private static void log(XposedModule module, String msg) {
        try {
            if (module != null) {
                module.log(Log.INFO, Constants.TAG, msg);
            } else {
                Log.i(Constants.TAG, msg);
            }
        } catch (Throwable ignored) {
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Throwable;
    }
}
