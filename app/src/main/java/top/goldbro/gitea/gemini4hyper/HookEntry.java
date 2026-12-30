package top.goldbro.gitea.gemini4hyper;

import android.util.Log;

import top.goldbro.gitea.gemini4hyper.hooks.CircleToSearchHooker;
import top.goldbro.gitea.gemini4hyper.hooks.ConfigSync;
import top.goldbro.gitea.gemini4hyper.hooks.GeminiLauncher;
import top.goldbro.gitea.gemini4hyper.hooks.PowerKeyHook;
import top.goldbro.gitea.gemini4hyper.hooks.VoiceEntryHook;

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

    private static volatile boolean sIsSystemServer;
    private static volatile String sProcessName;
    private static volatile String sPackageName;
    private static volatile ClassLoader sTargetClassLoader;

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
        ConfigSync.installAtBoot(this, sTargetClassLoader);
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (sIsSystemServer || !param.isFirstPackage()) {
            return;
        }
        sPackageName = param.getPackageName();
        sTargetClassLoader = param.getDefaultClassLoader();
        installAppHooks(sPackageName, sTargetClassLoader);
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        ConfigSync.stop();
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
        param.setSavedInstanceState(state);
        return true;
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        boolean isSystemServer = param.isSystemServer();
        String processName = param.getProcessName();
        String pkgName = null;
        ClassLoader targetCl = null;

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
        }

        List<HookHandle> oldHandles = param.getOldHookHandles();
        if (oldHandles != null) {
            if (targetCl == null) {
                targetCl = pickPreferredClassLoader(oldHandles);
            }
            for (HookHandle h : oldHandles) {
                try {
                    h.unhook();
                } catch (Throwable ignored) {
                }
            }
        }

        if (pkgName == null && !isSystemServer && processName != null) {
            pkgName = processName.split(":")[0];
        }

        sIsSystemServer = isSystemServer;
        sProcessName = processName;
        sPackageName = pkgName;
        sTargetClassLoader = targetCl;

        log(Log.INFO, Constants.TAG,
                "API102 hot reloaded in " + processName
                        + " (systemServer=" + isSystemServer + ", pkg=" + pkgName + ")");

        if (isSystemServer) {
            installSystemServerHooks(targetCl);
            ConfigSync.start(this);
        } else if (pkgName != null) {
            installAppHooks(pkgName, targetCl);
        }
    }

    private void installSystemServerHooks(ClassLoader cl) {
        if (cl == null) {
            log(Log.WARN, Constants.TAG, "system_server ClassLoader is null; skip install");
            return;
        }
        PowerKeyHook.install(this, cl);
        GeminiLauncher.install(this, cl);
        VoiceEntryHook.install(this, cl);
        CircleToSearchHooker.installSystemServer(this, cl);
    }

    private void installAppHooks(String pkg, ClassLoader cl) {
        if (Constants.GSB_PKG.equals(pkg)) {
            CircleToSearchHooker.installGoogleDeviceSpoof(this, cl);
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
}
