package top.goldbro.gemini4hyper;

import android.os.Bundle;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Binder calls for opening the voice interaction session (Gemini) from system_server, and for
 * asking system_server to run a self-test from the settings screen.
 */
public final class AssistBridgeClient {

    private static final int SHOW_WITH_ASSIST = 1;
    private static final int SHOW_WITH_SCREENSHOT = 1 << 1;
    private static final int SHOW_SOURCE_ASSIST_GESTURE = 1 << 2;

    /**
     * AssistUtils.INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS, sent for every entry point. Gemini
     * starts listening for this type; for NAV_HANDLE_LONG_PRESS (7) it opens the keyboard instead.
     */
    private static final int INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS = 6;

    public static final int TRANSACTION_SELF_TEST = 0x5F474D49; // '_GMI'
    public static final int TRANSACTION_SYNC_STATUS = 0x5F474D53; // '_GMS'
    public static final int SYNC_PENDING = 0;
    public static final int SYNC_OK = 1;
    public static final int SYNC_FAILED = 2;
    public static final int SELF_TEST_GEMINI = 1;
    public static final int SELF_TEST_CIRCLE_TO_SEARCH = 2;

    private AssistBridgeClient() {}

    /**
     * Triggers Gemini Overlay or Circle to Search from the unprivileged module SettingsActivity
     * using only public IBinder.transact() + ServiceManager.getService("voiceinteraction"),
     * completely avoiding Android 17 hidden-API blocks on AIDL Stub proxies in app processes.
     */
    public static boolean invokeSelfTestViaBinder(int action) throws Exception {
        return transact(TRANSACTION_SELF_TEST, action) == 1;
    }

    public static int getSyncStatus() throws Exception {
        return transact(TRANSACTION_SYNC_STATUS, 0);
    }

    private static int transact(int code, int action) throws Exception {
        IBinder binder = (IBinder) serviceManagerGet("voiceinteraction");
        if (binder == null) {
            throw new IllegalStateException("voiceinteraction service unavailable");
        }
        android.os.Parcel data = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            data.writeInt(action);
            boolean handled = binder.transact(code, data, reply, 0);
            if (!handled) {
                throw new IllegalStateException("system_server hook not active");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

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

        int flags = SHOW_WITH_ASSIST | SHOW_SOURCE_ASSIST_GESTURE;
        if (includeScreenshot) flags |= SHOW_WITH_SCREENSHOT;
        Object[] args = buildShowSessionArgs(
                m.getParameterTypes(), invocationSource, includeScreenshot, flags);
        Object result = m.invoke(svc, args);
        return !(result instanceof Boolean) || (Boolean) result;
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
        args.putInt("invocation_type", INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS);
        args.putString("invocation_source", source != null ? source : "POWER_LONG_PRESS");
        args.putBoolean("request_assist_structure", true);
        args.putBoolean("request_assist_screenshot", includeScreenshot);
        return args;
    }
}
