package io.github.fulu2778.geminimi;

import android.util.Log;

import io.github.fulu2778.geminimi.hooks.Api102PowerKeyHook;
import io.github.fulu2778.geminimi.hooks.CircleToSearchHooker;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam;
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

public class HookEntry extends XposedModule {

    private static final String STATE_IS_SYSTEM_SERVER = "isSystemServer";
    private static final String STATE_PROCESS_NAME = "processName";
    private static final String STATE_PACKAGE_NAME = "packageName";
    private static final String STATE_CLASS_LOADER = "classLoader";
    private static final String STATE_SETTINGS_PROVIDER_CL = "settingsProviderClassLoader";

    private static volatile boolean sIsSystemServer;
    private static volatile String sProcessName;
    private static volatile String sPackageName;
    private static volatile ClassLoader sTargetClassLoader;
    private static volatile ClassLoader sSettingsProviderClassLoader;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        sIsSystemServer = param.isSystemServer();
        sProcessName = param.getProcessName();
        log(Log.INFO, Constants.TAG,
                "API102 module loaded in " + sProcessName + " (systemServer=" + sIsSystemServer + ")");
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        sIsSystemServer = true;
        sTargetClassLoader = param.getClassLoader();
        log(Log.INFO, Constants.TAG, "API102 system_server starting");
        installSystemServerHooks(sTargetClassLoader);
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        ClassLoader cl = param.getDefaultClassLoader();
        if (sIsSystemServer && Constants.SETTINGS_PROVIDER_PKG.equals(pkg)) {
            sSettingsProviderClassLoader = cl;
            try {
                Api102PowerKeyHook.installSettingsProviderHooks(this, cl);
            } catch (Throwable t) {
                log(Log.ERROR, Constants.TAG, "SettingsProvider hook install failed: " + t, t);
            }
            return;
        }
        if (!param.isFirstPackage()) {
            return;
        }
        sPackageName = pkg;
        sTargetClassLoader = cl;
        installAppHooks(pkg, cl);
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        Api102PowerKeyHook.cleanupBeforeHotReload();
        Map<String, Object> state = new HashMap<>();
        state.put(STATE_IS_SYSTEM_SERVER, sIsSystemServer);
        if (sProcessName != null) {
            state.put(STATE_PROCESS_NAME, sProcessName);
        }
        if (sPackageName != null) {
            state.put(STATE_PACKAGE_NAME, sPackageName);
        }
        if (sTargetClassLoader != null) {
            state.put(STATE_CLASS_LOADER, sTargetClassLoader);
        }
        if (sSettingsProviderClassLoader != null) {
            state.put(STATE_SETTINGS_PROVIDER_CL, sSettingsProviderClassLoader);
        }
        param.setSavedInstanceState(state);
        return true;
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        boolean isSystemServer = param.isSystemServer();
        String processName = param.getProcessName();
        String pkgName = null;
        ClassLoader targetCl = null;
        ClassLoader settingsProviderCl = null;

        Object saved = param.getSavedInstanceState();
        if (saved instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) saved;
            Object savedSys = map.get(STATE_IS_SYSTEM_SERVER);
            if (savedSys instanceof Boolean) {
                isSystemServer = (Boolean) savedSys;
            }
            Object savedProc = map.get(STATE_PROCESS_NAME);
            if (savedProc instanceof String) {
                processName = (String) savedProc;
            }
            Object savedPkg = map.get(STATE_PACKAGE_NAME);
            if (savedPkg instanceof String) {
                pkgName = (String) savedPkg;
            }
            Object savedCl = map.get(STATE_CLASS_LOADER);
            if (savedCl instanceof ClassLoader) {
                targetCl = (ClassLoader) savedCl;
            }
            Object savedSpCl = map.get(STATE_SETTINGS_PROVIDER_CL);
            if (savedSpCl instanceof ClassLoader) {
                settingsProviderCl = (ClassLoader) savedSpCl;
            }
        }

        List<HookHandle> oldHandles = param.getOldHookHandles();
        if (oldHandles != null) {
            if (targetCl == null) {
                targetCl = pickPreferredClassLoader(oldHandles);
            }
            if (settingsProviderCl == null) {
                settingsProviderCl = pickSettingsProviderClassLoader(oldHandles);
            }
            for (HookHandle h : oldHandles) {
                try {
                    h.unhook();
                } catch (Throwable ignored) {
                }
            }
        }

        if (pkgName == null && !isSystemServer && processName != null) {
            pkgName = inferPackageFromProcess(processName);
        }

        sIsSystemServer = isSystemServer;
        sProcessName = processName;
        sPackageName = pkgName;
        sTargetClassLoader = targetCl;
        sSettingsProviderClassLoader = settingsProviderCl;

        log(Log.INFO, Constants.TAG,
                "API102 hot reloaded in " + processName
                        + " (systemServer=" + isSystemServer + ", pkg=" + pkgName + ")");

        if (isSystemServer) {
            installSystemServerHooks(targetCl);
            if (settingsProviderCl != null) {
                try {
                    Api102PowerKeyHook.installSettingsProviderHooks(this, settingsProviderCl);
                } catch (Throwable t) {
                    log(Log.ERROR, Constants.TAG, "SettingsProvider hot reload failed: " + t, t);
                }
            }
        } else if (pkgName != null) {
            installAppHooks(pkgName, targetCl);
        }
    }

    private void installSystemServerHooks(ClassLoader cl) {
        if (cl == null) {
            log(Log.WARN, Constants.TAG, "system_server ClassLoader is null; skip install");
            return;
        }
        try {
            Api102PowerKeyHook.install(this, cl);
        } catch (Throwable t) {
            log(Log.ERROR, Constants.TAG, "API102 system hook install failed: " + t, t);
        }
        try {
            CircleToSearchHooker.installSystemServer(this, cl);
        } catch (Throwable t) {
            log(Log.ERROR, Constants.TAG, "CS system-server install failed: " + t, t);
        }
    }

    private void installAppHooks(String pkg, ClassLoader cl) {
        if (Constants.XIAOAI_PKG.equals(pkg)) {
            log(Log.INFO, Constants.TAG, "API102 loaded into " + pkg);
            try {
                Api102PowerKeyHook.installXiaoAiHooks(this, cl);
            } catch (Throwable t) {
                log(Log.ERROR, Constants.TAG, "API102 installXiaoAiHooks failed: " + t, t);
            }
            try {
                CircleToSearchHooker.installXiaoAiVoiceRedirect(this, cl);
            } catch (Throwable t) {
                log(Log.ERROR, Constants.TAG, "CS xiaoai redirect failed: " + t, t);
            }
        } else if (Constants.GSB_PKG.equals(pkg)) {
            log(Log.INFO, Constants.TAG, "API102 loaded into Google App");
            try {
                CircleToSearchHooker.installGoogleDeviceSpoof(this, cl);
            } catch (Throwable t) {
                log(Log.ERROR, Constants.TAG, "CS device spoof failed: " + t, t);
            }
        }
    }

    private static ClassLoader pickPreferredClassLoader(List<HookHandle> handles) {
        ClassLoader bootCl = Object.class.getClassLoader();
        ClassLoader fallback = null;
        for (HookHandle h : handles) {
            try {
                ClassLoader candidate = h.getExecutable().getDeclaringClass().getClassLoader();
                if (candidate == null) continue;
                if (fallback == null) {
                    fallback = candidate;
                }
                if (candidate != bootCl) {
                    return candidate;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static ClassLoader pickSettingsProviderClassLoader(List<HookHandle> handles) {
        for (HookHandle h : handles) {
            try {
                Class<?> decl = h.getExecutable().getDeclaringClass();
                if (decl.getName().startsWith("com.android.providers.settings.")) {
                    return decl.getClassLoader();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String inferPackageFromProcess(String processName) {
        if (processName.startsWith(Constants.XIAOAI_PKG)) {
            return Constants.XIAOAI_PKG;
        }
        if (processName.startsWith(Constants.GSB_PKG)) {
            return Constants.GSB_PKG;
        }
        return null;
    }
}
