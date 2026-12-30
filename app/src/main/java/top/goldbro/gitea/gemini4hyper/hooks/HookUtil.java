package top.goldbro.gitea.gemini4hyper.hooks;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import top.goldbro.gitea.gemini4hyper.Constants;
import top.goldbro.gitea.gemini4hyper.ModuleConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/** Reflection, logging and the background thread shared by the hooks. */
final class HookUtil {

    private static Handler sWorker;

    private HookUtil() {}

    /** Background thread for work that must not block system_server's own threads. */
    static synchronized Handler worker() {
        if (sWorker == null) {
            HandlerThread thread = new HandlerThread("GeminiMi");
            thread.start();
            sWorker = new Handler(thread.getLooper());
        }
        return sWorker;
    }

    /**
     * Ends the thread for a hot reload. The handler stays, so that a hook that still runs has its
     * post refused instead of starting a new thread that nobody would stop.
     */
    static synchronized void stopWorker() {
        if (sWorker != null) sWorker.getLooper().quitSafely();
    }

    static Context systemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            return (Context) at.getMethod("getSystemContext").invoke(thread);
        } catch (Throwable t) {
            return null;
        }
    }

    static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    static Object getField(Object owner, String name) {
        try {
            Field f = findField(owner, name);
            return f != null ? f.get(owner) : null;
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    static void setField(Object owner, String name, Object value) throws ReflectiveOperationException {
        Field f = findField(owner, name);
        if (f == null) throw new NoSuchFieldException(name);
        f.set(owner, value);
    }

    private static Field findField(Object owner, String name) {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    static void log(XposedModule module, String msg) {
        module.log(Log.INFO, Constants.TAG, msg);
    }

    static void logError(XposedModule module, String msg, Throwable t) {
        module.log(Log.ERROR, Constants.TAG, msg + ": " + t, t);
    }

    static void logVerbose(XposedModule module, String msg) {
        if (ModuleConfig.isVerboseLogging(module)) {
            log(module, msg);
        }
    }
}
