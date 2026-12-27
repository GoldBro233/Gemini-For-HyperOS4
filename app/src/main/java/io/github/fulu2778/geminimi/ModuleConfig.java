package io.github.fulu2778.geminimi;

import android.content.SharedPreferences;

import io.github.libxposed.api.XposedModule;

/**
 * Shared configuration backed by libxposed API 102 RemotePreferences.
 * All reads are exception-isolated and fall back to safe defaults.
 */
public final class ModuleConfig {

    private ModuleConfig() {}

    public static final String KEY_POWER_KEY_ENABLED = "power_key_enabled";
    public static final String KEY_ALLOW_LOCKSCREEN = "allow_lockscreen_power_key";
    public static final String KEY_POWER_LONG_PRESS_MS = "power_long_press_ms";
    public static final String KEY_POWER_MENU_DELAY_MS = "power_menu_delay_ms";
    public static final String KEY_FLOATY_LAUNCH_MODE = "floaty_launch_mode";
    public static final String KEY_FLOATY_DELAY_MS = "floaty_delay_ms";
    public static final String KEY_HAPTIC_ENABLED = "haptic_feedback_enabled";

    public static final String KEY_TAKEOVER_ALL_SHORTCUTS = "takeover_all_shortcuts";
    public static final String KEY_TAKEOVER_BT_VOICE = "takeover_bluetooth_and_voice";
    public static final String KEY_GUARD_XIAOAI_SYSTEM_KEYS = "guard_xiaoai_system_keys";
    public static final String KEY_VIS_WARMUP_ENABLED = "vis_warmup_enabled";

    public static final String KEY_CS_ENABLED = "circle_to_search_enabled";
    public static final String KEY_SPOOF_ENABLED = "spoof_enabled";
    public static final String KEY_SPOOF_PROFILE = "spoof_profile";
    public static final String KEY_PIXEL_FEATURES_ENABLED = "pixel_features_enabled";

    public static final String KEY_VERBOSE_LOGGING = "verbose_logging";

    public static final String LAUNCH_MODE_VIS_PLUS_FLOATY = "vis_plus_floaty";
    public static final String LAUNCH_MODE_VIS_ONLY = "vis_only";

    public static final boolean DEFAULT_POWER_KEY_ENABLED = true;
    public static final boolean DEFAULT_ALLOW_LOCKSCREEN = false;
    public static final int DEFAULT_POWER_LONG_PRESS_MS = 500;
    public static final int DEFAULT_POWER_MENU_DELAY_MS = 3000;
    public static final String DEFAULT_FLOATY_LAUNCH_MODE = LAUNCH_MODE_VIS_PLUS_FLOATY;
    public static final int DEFAULT_FLOATY_DELAY_MS = 60;
    public static final boolean DEFAULT_HAPTIC_ENABLED = true;

    public static final boolean DEFAULT_TAKEOVER_ALL_SHORTCUTS = true;
    public static final boolean DEFAULT_TAKEOVER_BT_VOICE = true;
    public static final boolean DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS = true;
    public static final boolean DEFAULT_VIS_WARMUP_ENABLED = true;

    public static final boolean DEFAULT_CS_ENABLED = true;
    public static final boolean DEFAULT_SPOOF_ENABLED = true;
    public static final String DEFAULT_SPOOF_PROFILE = "pixel_9_pro";
    public static final boolean DEFAULT_PIXEL_FEATURES_ENABLED = true;

    public static final boolean DEFAULT_VERBOSE_LOGGING = false;

    public static final int MIN_POWER_LONG_PRESS_MS = 250;
    public static final int MAX_POWER_LONG_PRESS_MS = 1500;
    public static final int MIN_POWER_MENU_DELAY_MS = 1500;
    public static final int MAX_POWER_MENU_DELAY_MS = 6000;
    public static final int MIN_MENU_GAP_MS = 500;
    public static final int MIN_FLOATY_DELAY_MS = 0;
    public static final int MAX_FLOATY_DELAY_MS = 250;

    public static final class DeviceProfile {
        public final String id;
        public final String displayName;
        public final String manufacturer;
        public final String brand;
        public final String model;
        public final String device;
        public final String product;
        public final String hardware;
        public final String fingerprint;

        DeviceProfile(String id, String displayName, String manufacturer, String brand,
                      String model, String device, String product, String hardware,
                      String fingerprint) {
            this.id = id;
            this.displayName = displayName;
            this.manufacturer = manufacturer;
            this.brand = brand;
            this.model = model;
            this.device = device;
            this.product = product;
            this.hardware = hardware;
            this.fingerprint = fingerprint;
        }
    }

    public static final DeviceProfile[] DEVICE_PROFILES = new DeviceProfile[] {
            new DeviceProfile(
                    "pixel_9_pro",
                    "Pixel 9 Pro (caiman)",
                    "Google",
                    "google",
                    "Pixel 9 Pro",
                    "caiman",
                    "caiman",
                    "caiman",
                    "google/caiman/caiman:15/AP3A.241105.008/12485168:user/release-keys"
            ),
            new DeviceProfile(
                    "pixel_9_pro_xl",
                    "Pixel 9 Pro XL (komodo)",
                    "Google",
                    "google",
                    "Pixel 9 Pro XL",
                    "komodo",
                    "komodo",
                    "komodo",
                    "google/komodo/komodo:15/AP3A.241105.008/12485168:user/release-keys"
            ),
            new DeviceProfile(
                    "pixel_8_pro",
                    "Pixel 8 Pro (husky)",
                    "Google",
                    "google",
                    "Pixel 8 Pro",
                    "husky",
                    "husky",
                    "husky",
                    "google/husky/husky:15/AP3A.241105.007/12470370:user/release-keys"
            ),
            new DeviceProfile(
                    "s24_ultra",
                    "Galaxy S24 Ultra (e3q)",
                    "samsung",
                    "samsung",
                    "SM-S928B",
                    "e3q",
                    "e3qxxx",
                    "qcom",
                    "samsung/e3qxxx/e3q:15/AP3A.240905.015.A2/S928BXXU4BYB1:user/release-keys"
            )
    };

    public static int clampLongPressMs(int value) {
        if (value < MIN_POWER_LONG_PRESS_MS) return MIN_POWER_LONG_PRESS_MS;
        if (value > MAX_POWER_LONG_PRESS_MS) return MAX_POWER_LONG_PRESS_MS;
        return value;
    }

    public static int clampPowerMenuDelayMs(int value, int longPressMs) {
        int minAllowed = Math.max(MIN_POWER_MENU_DELAY_MS, clampLongPressMs(longPressMs) + MIN_MENU_GAP_MS);
        if (value < minAllowed) return minAllowed;
        if (value > MAX_POWER_MENU_DELAY_MS) return MAX_POWER_MENU_DELAY_MS;
        return value;
    }

    public static int clampFloatyDelayMs(int value) {
        if (value < MIN_FLOATY_DELAY_MS) return MIN_FLOATY_DELAY_MS;
        if (value > MAX_FLOATY_DELAY_MS) return MAX_FLOATY_DELAY_MS;
        return value;
    }

    public static String normalizeLaunchMode(String mode) {
        if (LAUNCH_MODE_VIS_ONLY.equals(mode)) {
            return LAUNCH_MODE_VIS_ONLY;
        }
        return LAUNCH_MODE_VIS_PLUS_FLOATY;
    }

    public static DeviceProfile resolveProfile(String id) {
        if (id != null) {
            for (DeviceProfile profile : DEVICE_PROFILES) {
                if (profile.id.equals(id)) {
                    return profile;
                }
            }
        }
        return DEVICE_PROFILES[0];
    }

    public static int profileIndex(String id) {
        if (id != null) {
            for (int i = 0; i < DEVICE_PROFILES.length; i++) {
                if (DEVICE_PROFILES[i].id.equals(id)) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static SharedPreferences prefs(XposedModule module) {
        if (module == null) return null;
        try {
            return module.getRemotePreferences(Constants.PREFS_GROUP);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean getBool(XposedModule module, String key, boolean def) {
        SharedPreferences p = prefs(module);
        if (p == null) return def;
        try {
            return p.getBoolean(key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static boolean isPowerKeyEnabled(XposedModule module) {
        return getBool(module, KEY_POWER_KEY_ENABLED, DEFAULT_POWER_KEY_ENABLED);
    }

    public static boolean isAllowLockscreen(XposedModule module) {
        return getBool(module, KEY_ALLOW_LOCKSCREEN, DEFAULT_ALLOW_LOCKSCREEN);
    }

    public static int getPowerLongPressMs(XposedModule module) {
        SharedPreferences p = prefs(module);
        if (p == null) return DEFAULT_POWER_LONG_PRESS_MS;
        try {
            return clampLongPressMs(p.getInt(KEY_POWER_LONG_PRESS_MS, DEFAULT_POWER_LONG_PRESS_MS));
        } catch (Throwable ignored) {
            return DEFAULT_POWER_LONG_PRESS_MS;
        }
    }

    public static int getPowerMenuDelayMs(XposedModule module) {
        int longPress = getPowerLongPressMs(module);
        SharedPreferences p = prefs(module);
        if (p == null) return clampPowerMenuDelayMs(DEFAULT_POWER_MENU_DELAY_MS, longPress);
        try {
            return clampPowerMenuDelayMs(
                    p.getInt(KEY_POWER_MENU_DELAY_MS, DEFAULT_POWER_MENU_DELAY_MS), longPress);
        } catch (Throwable ignored) {
            return clampPowerMenuDelayMs(DEFAULT_POWER_MENU_DELAY_MS, longPress);
        }
    }

    public static String getFloatyLaunchMode(XposedModule module) {
        SharedPreferences p = prefs(module);
        if (p == null) return DEFAULT_FLOATY_LAUNCH_MODE;
        try {
            return normalizeLaunchMode(
                    p.getString(KEY_FLOATY_LAUNCH_MODE, DEFAULT_FLOATY_LAUNCH_MODE));
        } catch (Throwable ignored) {
            return DEFAULT_FLOATY_LAUNCH_MODE;
        }
    }

    public static boolean shouldLaunchFloatyActivity(XposedModule module) {
        return !LAUNCH_MODE_VIS_ONLY.equals(getFloatyLaunchMode(module));
    }

    public static int getFloatyDelayMs(XposedModule module) {
        SharedPreferences p = prefs(module);
        if (p == null) return DEFAULT_FLOATY_DELAY_MS;
        try {
            return clampFloatyDelayMs(p.getInt(KEY_FLOATY_DELAY_MS, DEFAULT_FLOATY_DELAY_MS));
        } catch (Throwable ignored) {
            return DEFAULT_FLOATY_DELAY_MS;
        }
    }

    public static boolean isHapticEnabled(XposedModule module) {
        return getBool(module, KEY_HAPTIC_ENABLED, DEFAULT_HAPTIC_ENABLED);
    }

    public static boolean isTakeoverAllShortcuts(XposedModule module) {
        return getBool(module, KEY_TAKEOVER_ALL_SHORTCUTS, DEFAULT_TAKEOVER_ALL_SHORTCUTS);
    }

    public static boolean isTakeoverBluetoothAndVoice(XposedModule module) {
        return getBool(module, KEY_TAKEOVER_BT_VOICE, DEFAULT_TAKEOVER_BT_VOICE);
    }

    public static boolean isGuardXiaoAiSystemKeys(XposedModule module) {
        return getBool(module, KEY_GUARD_XIAOAI_SYSTEM_KEYS, DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS);
    }

    public static boolean isVisWarmupEnabled(XposedModule module) {
        return getBool(module, KEY_VIS_WARMUP_ENABLED, DEFAULT_VIS_WARMUP_ENABLED);
    }

    public static boolean isCircleToSearchEnabled(XposedModule module) {
        return getBool(module, KEY_CS_ENABLED, DEFAULT_CS_ENABLED);
    }

    public static boolean isSpoofEnabled(XposedModule module) {
        return getBool(module, KEY_SPOOF_ENABLED, DEFAULT_SPOOF_ENABLED);
    }

    public static DeviceProfile getSpoofProfile(XposedModule module) {
        SharedPreferences p = prefs(module);
        if (p == null) return resolveProfile(DEFAULT_SPOOF_PROFILE);
        try {
            return resolveProfile(p.getString(KEY_SPOOF_PROFILE, DEFAULT_SPOOF_PROFILE));
        } catch (Throwable ignored) {
            return resolveProfile(DEFAULT_SPOOF_PROFILE);
        }
    }

    public static boolean isPixelFeaturesEnabled(XposedModule module) {
        return getBool(module, KEY_PIXEL_FEATURES_ENABLED, DEFAULT_PIXEL_FEATURES_ENABLED);
    }

    public static boolean isVerboseLogging(XposedModule module) {
        return getBool(module, KEY_VERBOSE_LOGGING, DEFAULT_VERBOSE_LOGGING);
    }

    public static void resetToDefaults(SharedPreferences prefs) {
        if (prefs == null) return;
        prefs.edit()
                .putBoolean(KEY_POWER_KEY_ENABLED, DEFAULT_POWER_KEY_ENABLED)
                .putBoolean(KEY_ALLOW_LOCKSCREEN, DEFAULT_ALLOW_LOCKSCREEN)
                .putInt(KEY_POWER_LONG_PRESS_MS, DEFAULT_POWER_LONG_PRESS_MS)
                .putInt(KEY_POWER_MENU_DELAY_MS, DEFAULT_POWER_MENU_DELAY_MS)
                .putString(KEY_FLOATY_LAUNCH_MODE, DEFAULT_FLOATY_LAUNCH_MODE)
                .putInt(KEY_FLOATY_DELAY_MS, DEFAULT_FLOATY_DELAY_MS)
                .putBoolean(KEY_HAPTIC_ENABLED, DEFAULT_HAPTIC_ENABLED)
                .putBoolean(KEY_TAKEOVER_ALL_SHORTCUTS, DEFAULT_TAKEOVER_ALL_SHORTCUTS)
                .putBoolean(KEY_TAKEOVER_BT_VOICE, DEFAULT_TAKEOVER_BT_VOICE)
                .putBoolean(KEY_GUARD_XIAOAI_SYSTEM_KEYS, DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS)
                .putBoolean(KEY_VIS_WARMUP_ENABLED, DEFAULT_VIS_WARMUP_ENABLED)
                .putBoolean(KEY_CS_ENABLED, DEFAULT_CS_ENABLED)
                .putBoolean(KEY_SPOOF_ENABLED, DEFAULT_SPOOF_ENABLED)
                .putString(KEY_SPOOF_PROFILE, DEFAULT_SPOOF_PROFILE)
                .putBoolean(KEY_PIXEL_FEATURES_ENABLED, DEFAULT_PIXEL_FEATURES_ENABLED)
                .putBoolean(KEY_VERBOSE_LOGGING, DEFAULT_VERBOSE_LOGGING)
                .apply();
    }
}
