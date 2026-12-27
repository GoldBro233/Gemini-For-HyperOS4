package io.github.fulu2778.geminimi.ui;

import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * Process-scoped holder for XposedService.
 * XposedServiceHelper clears its internal cache after the first registerListener() call,
 * so registering once here ensures recreated Activities always see the active service.
 */
public final class XposedServiceBridge {

    public interface Listener {
        void onServiceChanged(XposedService service);
    }

    private static final CopyOnWriteArrayList<Listener> sListeners = new CopyOnWriteArrayList<>();
    private static volatile boolean sInitialized;
    private static volatile XposedService sService;

    private XposedServiceBridge() {}

    public static void ensureInitialized() {
        if (sInitialized) return;
        synchronized (XposedServiceBridge.class) {
            if (sInitialized) return;
            sInitialized = true;
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService service) {
                    sService = service;
                    notifyListeners(service);
                }

                @Override
                public void onServiceDied(XposedService service) {
                    if (sService == service) {
                        sService = null;
                        notifyListeners(null);
                    }
                }
            });
        }
    }

    public static XposedService getService() {
        ensureInitialized();
        return sService;
    }

    public static void addListener(Listener listener) {
        ensureInitialized();
        sListeners.addIfAbsent(listener);
        listener.onServiceChanged(sService);
    }

    public static void removeListener(Listener listener) {
        sListeners.remove(listener);
    }

    private static void notifyListeners(XposedService service) {
        for (Listener l : sListeners) {
            l.onServiceChanged(service);
        }
    }
}
