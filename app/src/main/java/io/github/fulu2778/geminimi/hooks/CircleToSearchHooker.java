package io.github.fulu2778.geminimi.hooks;

import android.annotation.SuppressLint;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.SystemClock;
import android.util.Log;

import io.github.fulu2778.geminimi.AssistBridgeClient;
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
 * Android 15+ Circle to Search (Contextual Search), XiaoAi full voice redirect,
 * and Google App Pixel Experience spoofing for HyperOS 4.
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
     * SystemUI / Google App / module self-test). Unauthorized callers hit native permission checks.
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

    /**
     * Triggers Circle to Search directly from inside system_server (used by module self-test)
     * with BYPASS active and full exception unwrapping.
     */
    public static boolean triggerFromSystemServer(XposedModule module, int entryPoint) {
        if (!ModuleConfig.isCircleToSearchEnabled(module)) {
            log(module, "triggerFromSystemServer skipped: Circle to Search disabled by config");
            return false;
        }
        try {
            return withPermissionBypass(() -> {
                long token = Binder.clearCallingIdentity();
                try {
                    return invokeContextualSearchDirect(module, entryPoint);
                } finally {
                    Binder.restoreCallingIdentity(token);
                }
            });
        } catch (Throwable t) {
            Throwable root = (t instanceof java.lang.reflect.InvocationTargetException
                    && t.getCause() != null) ? t.getCause() : t;
            log(module, "triggerFromSystemServer failed: " + root);
            return false;
        }
    }

    private static boolean invokeContextualSearchDirect(XposedModule module, int entryPoint)
            throws Throwable {
        android.os.IBinder cs = (android.os.IBinder)
                AssistBridgeClient.serviceManagerGet("contextual_search");
        if (cs == null) {
            log(module, "contextual_search service is null");
            return false;
        }
        Class<?> stubClass = Class.forName(
                "android.app.contextualsearch.IContextualSearchManager$Stub",
                false, sSystemServerClassLoader);
        Object icsm = stubClass.getMethod("asInterface", android.os.IBinder.class)
                .invoke(null, cs);
        if (icsm == null) return false;

        // Try concrete stub methods first so we match exact Android 15/16/17 signatures.
        Method m1 = findDeclaredMethod(icsm.getClass(), "startContextualSearch", int.class);
        if (m1 != null) {
            m1.setAccessible(true);
            m1.invoke(icsm, entryPoint);
            log(module, "startContextualSearch self-test triggered (1-arg)");
            return true;
        }
        for (Method m : icsm.getClass().getDeclaredMethods()) {
            if (!"startContextualSearch".equals(m.getName())) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 2 && pts[0] == int.class) {
                m.setAccessible(true);
                Object cfg = buildEmptyContextualSearchConfig(pts[1]);
                m.invoke(icsm, entryPoint, cfg);
                log(module, "startContextualSearch self-test triggered (2-arg)");
                return true;
            }
        }
        return AssistBridgeClient.triggerContextualSearch(entryPoint);
    }

    private static Method findDeclaredMethod(Class<?> clazz, String name, Class<?>... pts) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, pts);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Object buildEmptyContextualSearchConfig(Class<?> cfgClass) {
        try {
            Class<?> builderClass = Class.forName(
                    cfgClass.getName() + "$Builder", false, cfgClass.getClassLoader());
            Object builder = builderClass.getDeclaredConstructor().newInstance();
            Method build = builderClass.getMethod("build");
            return build.invoke(builder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---- Google App process ----

    /**
     * Spoofs Build fields, SystemProperties, and Pixel Experience system features
     * exclusively inside the Google App process.
     */
    public static synchronized void installGoogleDeviceSpoof(XposedModule module, ClassLoader cl) {
        unhookAll(sGoogleHandles);
        if (cl == null) return;

        boolean spoofDevice = ModuleConfig.isSpoofEnabled(module);
        boolean spoofFeatures = ModuleConfig.isPixelFeaturesEnabled(module);
        if (!spoofDevice && !spoofFeatures) {
            log(module, "Google App spoof & Pixel features both disabled by config");
            return;
        }

        int appliedBuild = 0;
        int sysPropHooks = 0;
        int featureHooks = 0;
        String profileId = "disabled";

        if (spoofDevice) {
            try {
                final ModuleConfig.DeviceProfile profile = ModuleConfig.getSpoofProfile(module);
                profileId = profile.id;
                Class<?> build = Class.forName("android.os.Build", false, cl);
                if (setStaticField(module, build, "MANUFACTURER", profile.manufacturer)) appliedBuild++;
                if (setStaticField(module, build, "BRAND", profile.brand)) appliedBuild++;
                if (setStaticField(module, build, "MODEL", profile.model)) appliedBuild++;
                if (setStaticField(module, build, "DEVICE", profile.device)) appliedBuild++;
                if (setStaticField(module, build, "PRODUCT", profile.product)) appliedBuild++;
                if (setStaticField(module, build, "HARDWARE", profile.hardware)) appliedBuild++;
                if (setStaticField(module, build, "FINGERPRINT", profile.fingerprint)) appliedBuild++;
                sysPropHooks = hookSystemProperties(module, cl, profile);
            } catch (Throwable t) {
                log(module, "CS device spoof failed: " + t);
            }
        }

        if (spoofFeatures) {
            featureHooks = hookPixelSystemFeatures(module, cl);
        }

        log(module, "Google spoof applied profile=" + profileId
                + " buildFields=" + appliedBuild + "/7"
                + " sysPropHooks=" + sysPropHooks
                + " pixelFeatureHooks=" + featureHooks);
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

    /**
     * Injects Pixel Experience & Next-Generation Assistant system features inside Google App
     * so Pixel-exclusive Gemini UI & capabilities unlock without affecting other apps.
     */
    private static int hookPixelSystemFeatures(final XposedModule module, ClassLoader cl) {
        int hooked = 0;
        try {
            Class<?> apm = Class.forName("android.app.ApplicationPackageManager", false, cl);
            for (Method m : apm.getDeclaredMethods()) {
                if (!"hasSystemFeature".equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                boolean isOneArg = pts.length == 1 && pts[0] == String.class;
                boolean isTwoArg = pts.length == 2 && pts[0] == String.class && pts[1] == int.class;
                if (!isOneArg && !isTwoArg) continue;
                m.setAccessible(true);
                HookHandle h = module.hook(m).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String
                                    && HookPolicy.isSpoofedPixelFeature((String) arg0)) {
                                return Boolean.TRUE;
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
            log(module, "Pixel system features hook failed: " + t);
        }
        return hooked;
    }

    // ---- XiaoAi process ----

    /**
     * Intercepts XiaoAi VoiceService.onStartCommand:
     * - White-bar ACTION_ASSIST -> Circle to Search
     * - Bluetooth headset / wired VOICE_COMMAND / voice trigger -> Gemini Overlay
     */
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
                        boolean csEnabled = ModuleConfig.isCircleToSearchEnabled(module);
                        boolean takeoverBtVoice = ModuleConfig.isTakeoverBluetoothAndVoice(module);
                        if (!csEnabled && !takeoverBtVoice) {
                            return chain.proceed();
                        }
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof Intent) {
                                Intent intent = (Intent) arg0;
                                String action = intent.getAction();
                                String startFrom = intent.getStringExtra(Constants.EXTRA_XIAOAI_START_FROM);
                                if (ModuleConfig.isVerboseLogging(module)) {
                                    log(module, "VoiceService intent action=" + action
                                            + " startFrom=" + startFrom);
                                }
                                HookPolicy.VoiceIntentRoute route = HookPolicy.classifyXiaoAiVoiceIntent(
                                        action, startFrom, csEnabled, takeoverBtVoice);
                                if (route == HookPolicy.VoiceIntentRoute.CIRCLE_TO_SEARCH) {
                                    long now = SystemClock.elapsedRealtime();
                                    if (now - sLastRedirectMs < REDIRECT_DEBOUNCE_MS) {
                                        return Service.START_NOT_STICKY;
                                    }
                                    log(module, "white-bar ACTION_ASSIST -> Circle to Search");
                                    if (AssistBridgeClient.triggerContextualSearch(1)) {
                                        sLastRedirectMs = now;
                                        return Service.START_NOT_STICKY;
                                    }
                                    log(module, "CS trigger failed; falling back to original VoiceService");
                                } else if (route == HookPolicy.VoiceIntentRoute.GEMINI_OVERLAY) {
                                    long now = SystemClock.elapsedRealtime();
                                    if (now - sLastRedirectMs < REDIRECT_DEBOUNCE_MS) {
                                        return Service.START_NOT_STICKY;
                                    }
                                    log(module, "XiaoAi intent (" + action + ") -> Gemini Overlay");
                                    if (AssistBridgeClient.showVoiceInteractionSession(
                                            "XIAOAI_" + action, true)) {
                                        sLastRedirectMs = now;
                                        return Service.START_NOT_STICKY;
                                    }
                                    log(module, "Gemini bridge failed; falling back to original VoiceService");
                                }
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

    private static boolean setStaticField(
            XposedModule module, Class<?> clazz, String name, Object value) {
        Throwable unsafeErr = null;
        try {
            Field f = clazz.getDeclaredField(name);
            f.setAccessible(true);
            try {
                if (putStaticFieldWithUnsafe(f, value)) {
                    return Objects.equals(value, f.get(null));
                }
            } catch (Throwable t) {
                unsafeErr = t;
            }
            try {
                Field accessFlags = Field.class.getDeclaredField("accessFlags");
                accessFlags.setAccessible(true);
                accessFlags.setInt(f, f.getModifiers() & ~Modifier.FINAL);
            } catch (Throwable ignored) {
            }
            f.set(null, value);
            return Objects.equals(value, f.get(null));
        } catch (Throwable t) {
            if ("MODEL".equals(name)) {
                log(module, "Build.MODEL spoof failed: reflect=" + t + " unsafe=" + unsafeErr);
            }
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
