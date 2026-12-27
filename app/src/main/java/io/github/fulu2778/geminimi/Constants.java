package io.github.fulu2778.geminimi;

public final class Constants {
    private Constants() {}

    public static final String TAG = "[GeminiMi]";
    public static final String MODULE_PKG = "io.github.fulu2778.geminimi";
    public static final String PREFS_GROUP = "gemini_for_hyperos4_prefs";

    public static final String XIAOAI_PKG            = "com.miui.voiceassist";
    public static final String MIUI_HOME_PKG         = "com.miui.home";
    public static final String SYSTEMUI_PKG          = "com.android.systemui";
    public static final String SETTINGS_PROVIDER_PKG = "com.android.providers.settings";
    public static final String SYSTEM                = "android";
    public static final String GSB_PKG               = "com.google.android.googlequicksearchbox";

    public static final String ACTION_XIAOAI_BLUETOOTH =
            "com.xiaoai.ACTION_BLUETOOTH_START_VOICEASSIST";
    public static final String ACTION_XIAOAI_VOICE_TRIGGER =
            "com.miui.voicetrigger.ACTION_VOICE_TRIGGER_START_VOICEASSIST";
    public static final String EXTRA_XIAOAI_START_FROM = "voice_assist_start_from_key";

    public static final String SECURE_ASSISTANT         = "assistant";
    public static final String SECURE_VOICE_INTERACT    = "voice_interaction_service";
    public static final String SECURE_VOICE_RECOG       = "voice_recognition_service";
    public static final String SECURE_ASSIST_STRUCTURE  = "assist_structure_enabled";
    public static final String SECURE_ASSIST_SCREENSHOT = "assist_screenshot_enabled";
    public static final String SYSTEM_XIAOAI_POWER_KEY  = "long_press_power_launch_xiaoai";

    // AOSP PhoneWindowManager: LONG_PRESS_POWER_ASSISTANT = 5
    public static final String GLOBAL_POWER_LONG_PRESS = "power_button_long_press";
    public static final int    LONG_PRESS_POWER_ASSIST = 5;

    public static final String GSB_ASSIST_SERVICE =
            "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService";
    public static final String GSB_RECOG_SERVICE =
            "com.google.android.googlequicksearchbox/com.google.android.voicesearch.serviceapi.GoogleRecognitionService";

    public static final String[] REQUIRED_SCOPE = new String[] {
            "system",
            XIAOAI_PKG,
            GSB_PKG
    };
}
