package top.goldbro.gemini4hyper.hooks;

import android.content.Intent;
import android.os.Process;

import top.goldbro.gemini4hyper.Constants;
import top.goldbro.gemini4hyper.ModuleConfig.GestureAction;

import java.util.Map;
import java.util.Set;

final class HookPolicy {

    enum VoiceIntentRoute {
        CIRCLE_TO_SEARCH,
        GEMINI,
        PASSTHROUGH
    }

    private static final String POWER_KEY_ORIGIN = "long_press_power_key";
    private static final String GESTURE_LINE_ORIGIN = "gesture_line";
    private static final String HOME_KEY_ORIGIN = "long_press_home_key";
    private static final String TWO_FINGER_ORIGIN = "two_gesture_long_press";
    private static final String THREE_FINGER_ORIGIN = "three_gesture_up";

    /** Entries without an option whose intent saves the screen to XiaoAi's memory. */
    private static final Set<String> MEMORY_ORIGINS = Set.of(
            "click_mi_ai_key",
            "favorite_auto_sync");

    private static final Set<String> CONTEXTUAL_SEARCH_CALLERS = Set.of(
            Constants.MIUI_HOME_PKG,
            Constants.SYSTEMUI_PKG,
            Constants.GSB_PKG);

    private static final Set<String> SPOOFED_PIXEL_FEATURES = Set.of(
            "com.google.android.feature.GOOGLE_EXPERIENCE",
            "com.google.android.feature.PIXEL_EXPERIENCE",
            "com.google.android.feature.PIXEL_2023_EXPERIENCE",
            "com.google.android.feature.PIXEL_2024_EXPERIENCE",
            "com.google.android.feature.PIXEL_2024_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2025_EXPERIENCE",
            "com.google.android.feature.NEXT_GENERATION_ASSISTANT");

    /** android.os.Build fields of the Pixel 9 Pro that the Google App sees. */
    static final Map<String, String> SPOOFED_BUILD_FIELDS = Map.of(
            "MANUFACTURER", "Google",
            "BRAND", "google",
            "MODEL", "Pixel 9 Pro",
            "DEVICE", "caiman",
            "PRODUCT", "caiman",
            "HARDWARE", "caiman",
            "FINGERPRINT", "google/caiman/caiman:15/AP3A.241105.008/12485168:user/release-keys");

    private static final int UIDS_PER_USER = 100000;

    private HookPolicy() {}

    /** The uid without its user, as in the hidden UserHandle.getAppId(). */
    static int appId(int uid) {
        return uid % UIDS_PER_USER;
    }

    /** Prevents unprivileged apps from using the contextual search permission bypass. */
    static boolean isAllowedContextualSearchCaller(int callingUid, String[] callerPackages) {
        int appId = appId(callingUid);
        if (appId == Process.SYSTEM_UID || appId == Process.ROOT_UID) {
            return true;
        }
        if (callerPackages == null) {
            return false;
        }
        for (String pkg : callerPackages) {
            if (CONTEXTUAL_SEARCH_CALLERS.contains(pkg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Decides what an intent for XiaoAi's VoiceService opens. Each option only affects its own
     * entries: with an option off, those entries reach XiaoAi as before.
     *
     * @param function the XiaoAi function the intent asks for, or null to wake the assistant
     */
    static VoiceIntentRoute classifyXiaoAiVoiceIntent(String action, String startFrom, String function,
            GestureAction navigationBarAction, GestureAction twoFingerAction,
            boolean threeFingerEnabled, boolean voiceEntriesEnabled) {
        if (Intent.ACTION_ASSIST.equals(action)) {
            if (startFrom == null || startFrom.contains(GESTURE_LINE_ORIGIN)
                    || startFrom.equals(HOME_KEY_ORIGIN)) {
                return routeOf(navigationBarAction);
            }
            if (startFrom.equals(TWO_FINGER_ORIGIN)) return routeOf(twoFingerAction);
            if (startFrom.equals(THREE_FINGER_ORIGIN)) return geminiIf(threeFingerEnabled);
            // The power key reaches XiaoAi only while its switch is off.
            if (startFrom.startsWith(POWER_KEY_ORIGIN)
                    || function != null || MEMORY_ORIGINS.contains(startFrom)) {
                return VoiceIntentRoute.PASSTHROUGH;
            }
        } else if (!Constants.ACTION_XIAOAI_BLUETOOTH.equals(action)
                && !Constants.ACTION_XIAOAI_VOICE_TRIGGER.equals(action)
                && !Intent.ACTION_VOICE_COMMAND.equals(action)) {
            return VoiceIntentRoute.PASSTHROUGH;
        }
        return geminiIf(voiceEntriesEnabled);
    }

    private static VoiceIntentRoute geminiIf(boolean enabled) {
        return enabled ? VoiceIntentRoute.GEMINI : VoiceIntentRoute.PASSTHROUGH;
    }

    private static VoiceIntentRoute routeOf(GestureAction action) {
        switch (action) {
            case GEMINI: return VoiceIntentRoute.GEMINI;
            case CIRCLE_TO_SEARCH: return VoiceIntentRoute.CIRCLE_TO_SEARCH;
            default: return VoiceIntentRoute.PASSTHROUGH;
        }
    }

    /**
     * Returns the Google component to store if MIUI/XiaoAi tries to point a protected assistant
     * setting back to XiaoAi; otherwise returns null.
     */
    static String rewriteProtectedSecureSetting(String key, String value) {
        if (value == null
                || !value.contains("voiceassist") && !value.contains("xiaomi.voiceassistant")) {
            return null;
        }
        if (Constants.SECURE_VOICE_INTERACT.equals(key) || Constants.SECURE_ASSISTANT.equals(key)) {
            return Constants.GSB_ASSIST_SERVICE;
        }
        return Constants.SECURE_VOICE_RECOG.equals(key) ? Constants.GSB_RECOG_SERVICE : null;
    }

    static boolean isSpoofedPixelFeature(String featureName) {
        return featureName != null && SPOOFED_PIXEL_FEATURES.contains(featureName);
    }

    /** Returns the system property the Google App sees, or null to leave it alone. */
    static String resolveSpoofProperty(String propKey) {
        if (propKey == null) {
            return null;
        }
        switch (propKey) {
            case "ro.product.manufacturer":
            case "ro.product.system.manufacturer":
            case "ro.product.vendor.manufacturer":
            case "ro.product.odm.manufacturer":
            case "ro.product.product.manufacturer":
                return SPOOFED_BUILD_FIELDS.get("MANUFACTURER");
            case "ro.product.brand":
            case "ro.product.system.brand":
            case "ro.product.vendor.brand":
            case "ro.product.odm.brand":
            case "ro.product.product.brand":
                return SPOOFED_BUILD_FIELDS.get("BRAND");
            case "ro.product.model":
            case "ro.product.system.model":
            case "ro.product.vendor.model":
            case "ro.product.odm.model":
            case "ro.product.product.model":
                return SPOOFED_BUILD_FIELDS.get("MODEL");
            case "ro.product.device":
            case "ro.product.system.device":
            case "ro.product.vendor.device":
            case "ro.product.odm.device":
            case "ro.product.product.device":
                return SPOOFED_BUILD_FIELDS.get("DEVICE");
            case "ro.product.name":
            case "ro.product.system.name":
            case "ro.product.vendor.name":
            case "ro.product.odm.name":
            case "ro.product.product.name":
                return SPOOFED_BUILD_FIELDS.get("PRODUCT");
            case "ro.hardware":
                return SPOOFED_BUILD_FIELDS.get("HARDWARE");
            case "ro.build.fingerprint":
            case "ro.system.build.fingerprint":
            case "ro.vendor.build.fingerprint":
            case "ro.odm.build.fingerprint":
            case "ro.product.build.fingerprint":
                return SPOOFED_BUILD_FIELDS.get("FINGERPRINT");
            default:
                return null;
        }
    }
}
