package top.goldbro.gemini4hyper;

import android.content.SharedPreferences;

import io.github.libxposed.api.XposedModule;

/**
 * Shared configuration backed by libxposed API 102 RemotePreferences.
 * The per-entry getters already include the master switch, so hooks only ask about their own entry.
 */
public final class ModuleConfig {

    /** What a gesture opens. */
    public enum GestureAction {
        GEMINI,
        CIRCLE_TO_SEARCH,
        /** Leaves the gesture to HyperOS, which starts XiaoAi. */
        SYSTEM;

        static GestureAction parse(String name, GestureAction def) {
            for (GestureAction action : values()) {
                if (action.name().equals(name)) return action;
            }
            return def;
        }
    }

    private ModuleConfig() {}

    // Only system_server uses the hook getters. Never query SettingsProvider inside its own hook.
    private static volatile GestureAvailability gestures;

    public static void updateGestures(GestureAvailability available) {
        gestures = available;
    }

    public static final String KEY_MODULE_ENABLED = "module_enabled";
    public static final String KEY_POWER_KEY_ENABLED = "power_key_enabled";
    public static final String KEY_ALLOW_LOCKSCREEN = "allow_lockscreen_power_key";
    public static final String KEY_POWER_LONG_PRESS_MS = "power_long_press_ms";
    public static final String KEY_POWER_MENU_MS = "power_menu_ms";
    public static final String KEY_HAPTIC_ENABLED = "haptic_feedback_enabled";
    public static final String KEY_VOICE_ENTRIES_ENABLED = "takeover_bluetooth_and_voice";
    public static final String KEY_NAVIGATION_BAR_ACTION = "navigation_bar_action";
    public static final String KEY_TWO_FINGER_ACTION = "two_finger_action";
    public static final String KEY_THREE_FINGER_ENABLED = "three_finger_enabled";
    public static final String KEY_SPOOF_ENABLED = "spoof_enabled";
    public static final String KEY_VERBOSE_LOGGING = "verbose_logging";

    public static final boolean DEFAULT_MODULE_ENABLED = true;
    public static final boolean DEFAULT_POWER_KEY_ENABLED = true;
    public static final boolean DEFAULT_ALLOW_LOCKSCREEN = false;
    public static final int DEFAULT_POWER_LONG_PRESS_MS = 500;
    public static final int DEFAULT_POWER_MENU_MS = 3000;
    public static final boolean DEFAULT_HAPTIC_ENABLED = true;
    public static final boolean DEFAULT_VOICE_ENTRIES_ENABLED = true;
    public static final GestureAction DEFAULT_NAVIGATION_BAR_ACTION = GestureAction.GEMINI;
    // These two do something other than waking XiaoAi, so taking them over is the user's choice.
    public static final GestureAction DEFAULT_TWO_FINGER_ACTION = GestureAction.SYSTEM;
    public static final boolean DEFAULT_THREE_FINGER_ENABLED = false;
    public static final boolean DEFAULT_SPOOF_ENABLED = true;
    public static final boolean DEFAULT_VERBOSE_LOGGING = false;

    public static final int MIN_POWER_LONG_PRESS_MS = 250;
    public static final int MAX_POWER_LONG_PRESS_MS = 1500;
    // Stays above the longest long press, so Gemini always comes before the power menu.
    public static final int MIN_POWER_MENU_MS = 2000;
    public static final int MAX_POWER_MENU_MS = 5000;

    public static int readPowerLongPressMs(SharedPreferences prefs) {
        int value = prefs.getInt(KEY_POWER_LONG_PRESS_MS, DEFAULT_POWER_LONG_PRESS_MS);
        return Math.max(MIN_POWER_LONG_PRESS_MS, Math.min(MAX_POWER_LONG_PRESS_MS, value));
    }

    public static int readPowerMenuMs(SharedPreferences prefs) {
        int value = prefs.getInt(KEY_POWER_MENU_MS, DEFAULT_POWER_MENU_MS);
        return Math.max(MIN_POWER_MENU_MS, Math.min(MAX_POWER_MENU_MS, value));
    }

    public static GestureAction readGestureAction(SharedPreferences prefs, String key, GestureAction def) {
        return GestureAction.parse(prefs.getString(key, null), def);
    }

    private static boolean getBool(XposedModule module, String key, boolean def) {
        if (module == null) return def;
        try {
            return module.getRemotePreferences(Constants.PREFS_GROUP).getBoolean(key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static boolean isModuleEnabled(XposedModule module) {
        return getBool(module, KEY_MODULE_ENABLED, DEFAULT_MODULE_ENABLED);
    }

    public static boolean isPowerKeyEnabled(XposedModule module) {
        return isModuleEnabled(module)
                && getBool(module, KEY_POWER_KEY_ENABLED, DEFAULT_POWER_KEY_ENABLED);
    }

    public static boolean isVoiceEntriesEnabled(XposedModule module) {
        return isModuleEnabled(module)
                && getBool(module, KEY_VOICE_ENTRIES_ENABLED, DEFAULT_VOICE_ENTRIES_ENABLED);
    }

    public static boolean isThreeFingerEnabled(XposedModule module) {
        return gestures != null && gestures.threeFinger && isModuleEnabled(module)
                && getBool(module, KEY_THREE_FINGER_ENABLED, DEFAULT_THREE_FINGER_ENABLED);
    }

    /** Whether any entry opens Gemini, which needs Google as the system assistant. */
    public static boolean isGeminiEnabled(XposedModule module) {
        return isPowerKeyEnabled(module) || isVoiceEntriesEnabled(module)
                || getNavigationBarAction(module) == GestureAction.GEMINI
                || getTwoFingerAction(module) == GestureAction.GEMINI
                || isThreeFingerEnabled(module);
    }

    public static GestureAction getNavigationBarAction(XposedModule module) {
        if (gestures == null || !gestures.navigation) return GestureAction.SYSTEM;
        return getGestureAction(module, KEY_NAVIGATION_BAR_ACTION, DEFAULT_NAVIGATION_BAR_ACTION);
    }

    public static GestureAction getTwoFingerAction(XposedModule module) {
        if (gestures == null || !gestures.twoFinger) return GestureAction.SYSTEM;
        return getGestureAction(module, KEY_TWO_FINGER_ACTION, DEFAULT_TWO_FINGER_ACTION);
    }

    private static GestureAction getGestureAction(XposedModule module, String key, GestureAction def) {
        if (!isModuleEnabled(module)) return GestureAction.SYSTEM;
        try {
            return readGestureAction(module.getRemotePreferences(Constants.PREFS_GROUP), key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static boolean isCircleToSearchEnabled(XposedModule module) {
        return getNavigationBarAction(module) == GestureAction.CIRCLE_TO_SEARCH
                || getTwoFingerAction(module) == GestureAction.CIRCLE_TO_SEARCH;
    }

    public static boolean isSpoofEnabled(XposedModule module) {
        return isModuleEnabled(module) && getBool(module, KEY_SPOOF_ENABLED, DEFAULT_SPOOF_ENABLED);
    }

    public static boolean isAllowLockscreen(XposedModule module) {
        return getBool(module, KEY_ALLOW_LOCKSCREEN, DEFAULT_ALLOW_LOCKSCREEN);
    }

    public static boolean isHapticEnabled(XposedModule module) {
        return getBool(module, KEY_HAPTIC_ENABLED, DEFAULT_HAPTIC_ENABLED);
    }

    public static boolean isVerboseLogging(XposedModule module) {
        return getBool(module, KEY_VERBOSE_LOGGING, DEFAULT_VERBOSE_LOGGING);
    }

    public static int getPowerLongPressMs(XposedModule module) {
        try {
            return readPowerLongPressMs(module.getRemotePreferences(Constants.PREFS_GROUP));
        } catch (Throwable ignored) {
            return DEFAULT_POWER_LONG_PRESS_MS;
        }
    }

    public static int getPowerMenuMs(XposedModule module) {
        try {
            return readPowerMenuMs(module.getRemotePreferences(Constants.PREFS_GROUP));
        } catch (Throwable ignored) {
            return DEFAULT_POWER_MENU_MS;
        }
    }

    public static void resetToDefaults(SharedPreferences prefs) {
        prefs.edit()
                .putBoolean(KEY_MODULE_ENABLED, DEFAULT_MODULE_ENABLED)
                .putBoolean(KEY_POWER_KEY_ENABLED, DEFAULT_POWER_KEY_ENABLED)
                .putBoolean(KEY_ALLOW_LOCKSCREEN, DEFAULT_ALLOW_LOCKSCREEN)
                .putInt(KEY_POWER_LONG_PRESS_MS, DEFAULT_POWER_LONG_PRESS_MS)
                .putInt(KEY_POWER_MENU_MS, DEFAULT_POWER_MENU_MS)
                .putBoolean(KEY_HAPTIC_ENABLED, DEFAULT_HAPTIC_ENABLED)
                .putBoolean(KEY_VOICE_ENTRIES_ENABLED, DEFAULT_VOICE_ENTRIES_ENABLED)
                .putString(KEY_NAVIGATION_BAR_ACTION, DEFAULT_NAVIGATION_BAR_ACTION.name())
                .putString(KEY_TWO_FINGER_ACTION, DEFAULT_TWO_FINGER_ACTION.name())
                .putBoolean(KEY_THREE_FINGER_ENABLED, DEFAULT_THREE_FINGER_ENABLED)
                .putBoolean(KEY_SPOOF_ENABLED, DEFAULT_SPOOF_ENABLED)
                .putBoolean(KEY_VERBOSE_LOGGING, DEFAULT_VERBOSE_LOGGING)
                .apply();
    }
}
