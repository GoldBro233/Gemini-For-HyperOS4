package io.github.fulu2778.geminimi;

import android.os.Bundle;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Shared hidden-Binder client helpers for triggering VoiceInteraction (Gemini Overlay)
 * and Contextual Search (Circle to Search) from system_server, XiaoAi, or module self-test UI.
 */
public final class AssistBridgeClient {

    private static final int SHOW_WITH_ASSIST = 1;
    private static final int SHOW_WITH_SCREENSHOT = 1 << 1;
    private static final int SHOW_SOURCE_PUSH_TO_TALK = 1 << 4;
    public static final int SHOW_POWER_ASSIST_WITH_SCREENSHOT =
            SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT | SHOW_SOURCE_PUSH_TO_TALK;

    private AssistBridgeClient() {}

    public static boolean showVoiceInteractionSession(String invocationSource, boolean includeScreenshot)
            throws Exception {
        Object binder = serviceManagerGet("voiceinteraction");
        if (binder == null) return false;
        Class<?> stub = Class.forName("com.android.internal.app.IVoiceInteractionManagerService$Stub");
        Object svc = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        if (svc == null) return false;

        Method m = findShowSessionMethod(svc.getClass());
        if (m == null) return false;
        m.setAccessible(true);

        int flags = includeScreenshot
                ? SHOW_POWER_ASSIST_WITH_SCREENSHOT
                : (SHOW_WITH_ASSIST | SHOW_SOURCE_PUSH_TO_TALK);
        Object[] args = buildShowSessionArgs(
                m.getParameterTypes(), invocationSource, includeScreenshot, flags);
        Object result = m.invoke(svc, args);
        return !(result instanceof Boolean) || (Boolean) result;
    }

    public static boolean triggerContextualSearch(int entryPoint) throws Exception {
        IBinder cs = (IBinder) serviceManagerGet("contextual_search");
        if (cs == null) return false;
        Class<?> stub = Class.forName(
                "android.app.contextualsearch.IContextualSearchManager$Stub");
        Object icsm = stub.getMethod("asInterface", IBinder.class).invoke(null, cs);
        if (icsm == null) return false;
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
    }

    public static Object serviceManagerGet(String name) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return sm.getMethod("getService", String.class).invoke(null, name);
    }

    private static Method findShowSessionMethod(Class<?> clazz) {
        for (Method cand : clazz.getMethods()) {
            if ("showSessionForActiveService".equals(cand.getName())
                    && isShowSessionSignature(cand.getParameterTypes())) {
                return cand;
            }
        }
        for (Method cand : clazz.getDeclaredMethods()) {
            if ("showSessionForActiveService".equals(cand.getName())
                    && isShowSessionSignature(cand.getParameterTypes())) {
                return cand;
            }
        }
        return null;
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

    private static Object[] buildShowSessionArgs(
            Class<?>[] pts, String source, boolean includeScreenshot, int flags) {
        Object[] args = new Object[pts.length];
        for (int i = 0; i < pts.length; i++) {
            Class<?> pt = pts[i];
            if (pt == Bundle.class) {
                args[i] = assistArgs(source, includeScreenshot);
            } else if (pt == int.class || pt == Integer.class) {
                args[i] = flags;
            } else if (pt == boolean.class || pt == Boolean.class) {
                args[i] = true;
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    private static Bundle assistArgs(String source, boolean includeScreenshot) {
        Bundle args = new Bundle();
        args.putInt("invocation_type", 7);
        args.putString("invocation_source", source != null ? source : "POWER_LONG_PRESS");
        args.putBoolean("request_assist_structure", true);
        args.putBoolean("request_assist_screenshot", includeScreenshot);
        return args;
    }
}
