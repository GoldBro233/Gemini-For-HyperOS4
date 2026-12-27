package io.github.fulu2778.geminimi.hooks;

import android.content.Intent;

import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class HookPolicy {
    static final String POWER_WAKEUP_KEY = "power_wakeup";
    static final String POWER_LONG_PRESS_SHORTCUT = "long_press_power_key";

    private static final int ROOT_UID = 0;
    private static final int SYSTEM_UID = 1000;

    public enum VoiceIntentRoute {
        CIRCLE_TO_SEARCH,
        GEMINI_OVERLAY,
        PASSTHROUGH
    }

    private static final Set<String> EXACT_POWER_ASSIST_METHODS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "launchAssistAction",
                    "launchAssistantAction",
                    "launchVoiceAssist",
                    "launchVoiceAssistant",
                    "launchVoiceAssistWithWakeLock"
            )));

    private static final Set<String> ALLOWED_BRIDGE_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    Constants.XIAOAI_PKG,
                    Constants.MIUI_HOME_PKG,
                    Constants.SYSTEMUI_PKG,
                    Constants.GSB_PKG,
                    Constants.MODULE_PKG
            )));

    private static final Set<String> SPOOFED_PIXEL_FEATURES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.google.android.feature.GOOGLE_EXPERIENCE",
                    "com.google.android.feature.PIXEL_EXPERIENCE",
                    "com.google.android.feature.PIXEL_2023_EXPERIENCE",
                    "com.google.android.feature.PIXEL_2024_EXPERIENCE",
                    "com.google.android.feature.PIXEL_2024_MIDYEAR_EXPERIENCE",
                    "com.google.android.feature.PIXEL_2025_EXPERIENCE",
                    "com.google.android.feature.NEXT_GENERATION_ASSISTANT"
            )));

    private HookPolicy() {}

    /**
     * Only match concrete assistant-launching instance methods in PhoneWindowManager.
     * Rejects query/state/config helpers (e.g. isXiaoAiEnabled, getAiKeyState, updateXiaoAi*)
     * so cross-version ROM changes never accidentally trigger Gemini during status checks.
     */
    static boolean shouldHookPowerMethod(Method method) {
        if (method == null || Modifier.isStatic(method.getModifiers())) {
            return false;
        }
        Class<?> returnType = method.getReturnType();
        if (returnType != Void.TYPE
                && returnType != Boolean.TYPE
                && returnType != Integer.TYPE) {
            return false;
        }
        String name = method.getName();
        if (EXACT_POWER_ASSIST_METHODS.contains(name)) {
            return true;
        }
        boolean mentionsAssistantTarget =
                name.contains("XiaoAi") || name.contains("xiaoAi") || name.contains("AiKey");
        if (!mentionsAssistantTarget) {
            return false;
        }
        return name.startsWith("launch")
                || name.startsWith("start")
                || name.startsWith("trigger")
                || name.startsWith("open");
    }

    static boolean isPowerWakeupKey(String key) {
        return POWER_WAKEUP_KEY.equals(key);
    }

    static boolean isPowerLongPressShortcut(String shortcut) {
        return POWER_LONG_PRESS_SHORTCUT.equals(shortcut);
    }

    static boolean shouldTakeoverShortcut(String shortcut, boolean takeoverAllShortcuts) {
        if (isPowerLongPressShortcut(shortcut)) {
            return true;
        }
        return takeoverAllShortcuts && shortcut != null && !shortcut.trim().isEmpty();
    }

    /**
     * Authorize callers allowed to invoke bridged startContextualSearch / showSessionForActiveService.
     * Prevents unprivileged third-party apps from abusing our system_server permission bypass.
     */
    static boolean isAllowedContextualSearchCaller(int callingUid, String[] callerPackages) {
        if (callingUid == SYSTEM_UID || callingUid == ROOT_UID) {
            return true;
        }
        if (callerPackages == null || callerPackages.length == 0) {
            return false;
        }
        for (String pkg : callerPackages) {
            if (pkg != null && ALLOWED_BRIDGE_PACKAGES.contains(pkg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Allowlist for cross-process VoiceInteraction bridge (XiaoAi BT/voice redirect + module self-test).
     */
    static boolean isAllowedAssistBridgeCaller(int callingUid, String[] callerPackages) {
        return isAllowedContextualSearchCaller(callingUid, callerPackages);
    }

    /**
     * Classifies Intents arriving at XiaoAi VoiceService.onStartCommand into Circle to Search,
     * Gemini Overlay, or passthrough.
     */
    static VoiceIntentRoute classifyXiaoAiVoiceIntent(
            String action, String startFrom, boolean csEnabled, boolean takeoverBtAndVoice) {
        if (action == null) {
            return VoiceIntentRoute.PASSTHROUGH;
        }
        if (Constants.ACTION_XIAOAI_BLUETOOTH.equals(action)
                || Constants.ACTION_XIAOAI_VOICE_TRIGGER.equals(action)
                || Intent.ACTION_VOICE_COMMAND.equals(action)) {
            return takeoverBtAndVoice
                    ? VoiceIntentRoute.GEMINI_OVERLAY
                    : VoiceIntentRoute.PASSTHROUGH;
        }
        if (Intent.ACTION_ASSIST.equals(action)) {
            if (isVoiceOrHardwareAssistOrigin(startFrom)) {
                if (takeoverBtAndVoice) return VoiceIntentRoute.GEMINI_OVERLAY;
                if (csEnabled) return VoiceIntentRoute.CIRCLE_TO_SEARCH;
                return VoiceIntentRoute.PASSTHROUGH;
            }
            if (csEnabled) return VoiceIntentRoute.CIRCLE_TO_SEARCH;
            if (takeoverBtAndVoice) return VoiceIntentRoute.GEMINI_OVERLAY;
        }
        return VoiceIntentRoute.PASSTHROUGH;
    }

    private static boolean isVoiceOrHardwareAssistOrigin(String startFrom) {
        if (startFrom == null || startFrom.isEmpty()) {
            return false;
        }
        String lower = startFrom.toLowerCase(Locale.ROOT);
        return lower.contains("bluetooth")
                || lower.contains("headset")
                || lower.contains("earphone")
                || lower.contains("power")
                || lower.contains("voice_trigger")
                || lower.contains("ai_key");
    }

    /**
     * Returns the replacement Google component string if MIUI/XiaoAi tries to rewrite
     * a protected assistant Secure setting back to XiaoAi; otherwise returns null.
     */
    static String rewriteProtectedSecureSetting(String key, String value) {
        if (key == null || value == null) {
            return null;
        }
        boolean isAssistantKey = Constants.SECURE_VOICE_INTERACT.equals(key)
                || Constants.SECURE_ASSISTANT.equals(key);
        boolean isRecogKey = Constants.SECURE_VOICE_RECOG.equals(key);
        if (!isAssistantKey && !isRecogKey) {
            return null;
        }
        boolean wantsXiaoAi = value.contains("voiceassist")
                || value.contains("xiaomi.voiceassistant");
        if (!wantsXiaoAi) {
            return null;
        }
        return isRecogKey ? Constants.GSB_RECOG_SERVICE : Constants.GSB_ASSIST_SERVICE;
    }

    /**
     * Prevents MIUI/XiaoAi from re-enabling Settings.System.long_press_power_launch_xiaoai=1.
     */
    static String rewriteProtectedSystemSetting(String key, String value) {
        if (Constants.SYSTEM_XIAOAI_POWER_KEY.equals(key) && "1".equals(value)) {
            return "0";
        }
        return null;
    }

    /**
     * Pixel Experience features spoofed exclusively inside the Google App process.
     */
    static boolean isSpoofedPixelFeature(String featureName) {
        return featureName != null && SPOOFED_PIXEL_FEATURES.contains(featureName);
    }

    /**
     * Resolves spoofed SystemProperties keys in the Google App process.
     * Returns null when the property should not be overridden.
     */
    static String resolveSpoofProperty(String propKey, ModuleConfig.DeviceProfile profile) {
        if (propKey == null || profile == null) {
            return null;
        }
        switch (propKey) {
            case "ro.product.manufacturer":
            case "ro.product.system.manufacturer":
            case "ro.product.vendor.manufacturer":
            case "ro.product.odm.manufacturer":
            case "ro.product.product.manufacturer":
                return profile.manufacturer;
            case "ro.product.brand":
            case "ro.product.system.brand":
            case "ro.product.vendor.brand":
            case "ro.product.odm.brand":
            case "ro.product.product.brand":
                return profile.brand;
            case "ro.product.model":
            case "ro.product.system.model":
            case "ro.product.vendor.model":
            case "ro.product.odm.model":
            case "ro.product.product.model":
                return profile.model;
            case "ro.product.device":
            case "ro.product.system.device":
            case "ro.product.vendor.device":
            case "ro.product.odm.device":
            case "ro.product.product.device":
                return profile.device;
            case "ro.product.name":
            case "ro.product.system.name":
            case "ro.product.vendor.name":
            case "ro.product.odm.name":
            case "ro.product.product.name":
                return profile.product;
            case "ro.hardware":
                return profile.hardware;
            case "ro.build.fingerprint":
            case "ro.system.build.fingerprint":
            case "ro.vendor.build.fingerprint":
            case "ro.odm.build.fingerprint":
            case "ro.product.build.fingerprint":
                return profile.fingerprint;
            default:
                return null;
        }
    }
}
