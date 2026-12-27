package io.github.fulu2778.geminimi.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;

import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;
import io.github.fulu2778.geminimi.hooks.HookPolicy.VoiceIntentRoute;

import java.lang.reflect.Method;

import org.junit.Test;

public class HookPolicyTest {

    @Test
    public void hooksKnownInstanceMethodsWithSupportedReturnTypes() throws Exception {
        assertTrue(HookPolicy.shouldHookPowerMethod(method("launchVoiceAssistant")));
        assertTrue(HookPolicy.shouldHookPowerMethod(method("launchAssistAction")));
        assertTrue(HookPolicy.shouldHookPowerMethod(method("launchXiaoAiOnPowerLong")));
        assertTrue(HookPolicy.shouldHookPowerMethod(method("startAiKeyAssistant")));
        assertTrue(HookPolicy.shouldHookPowerMethod(method("triggerXiaoAi")));
        assertTrue(HookPolicy.shouldHookPowerMethod(method("openAiKeyOverlay")));
    }

    @Test
    public void rejectsUnknownStaticQueryAndUnsupportedMethods() throws Exception {
        assertFalse(HookPolicy.shouldHookPowerMethod(method("unrelated")));
        assertFalse(HookPolicy.shouldHookPowerMethod(
                StaticFixtures.class.getDeclaredMethod("launchVoiceAssistant")));
        assertFalse(HookPolicy.shouldHookPowerMethod(method("launchVoiceAssist")));
        assertFalse(HookPolicy.shouldHookPowerMethod(method("isXiaoAiEnabled")));
        assertFalse(HookPolicy.shouldHookPowerMethod(method("getAiKeyState")));
        assertFalse(HookPolicy.shouldHookPowerMethod(method("updateXiaoAiSetting")));
        assertFalse(HookPolicy.shouldHookPowerMethod(method("resetAiKey")));
        assertFalse(HookPolicy.shouldHookPowerMethod(null));
    }

    @Test
    public void matchesOnlyConfirmedPowerWakeupKey() {
        assertTrue(HookPolicy.isPowerWakeupKey("power_wakeup"));
        assertFalse(HookPolicy.isPowerWakeupKey("power_wake_lock_enabled"));
        assertFalse(HookPolicy.isPowerWakeupKey(null));
    }

    @Test
    public void respectsShortcutTakeoverPolicy() {
        assertTrue(HookPolicy.isPowerLongPressShortcut("long_press_power_key"));
        assertFalse(HookPolicy.isPowerLongPressShortcut("headset"));
        assertFalse(HookPolicy.isPowerLongPressShortcut(null));

        assertTrue(HookPolicy.shouldTakeoverShortcut("long_press_power_key", false));
        assertFalse(HookPolicy.shouldTakeoverShortcut("headset", false));
        assertTrue(HookPolicy.shouldTakeoverShortcut("headset", true));
        assertFalse(HookPolicy.shouldTakeoverShortcut("   ", true));
        assertFalse(HookPolicy.shouldTakeoverShortcut(null, true));
    }

    @Test
    public void authorizesOnlyAllowlistedBridgeCallers() {
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(0, null));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(1000, null));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(
                10123, new String[]{Constants.XIAOAI_PKG}));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(
                10124, new String[]{Constants.MIUI_HOME_PKG}));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(
                10125, new String[]{Constants.SYSTEMUI_PKG}));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(
                10126, new String[]{Constants.GSB_PKG}));
        assertTrue(HookPolicy.isAllowedAssistBridgeCaller(
                10486, new String[]{Constants.MODULE_PKG}));

        assertFalse(HookPolicy.isAllowedContextualSearchCaller(
                10999, new String[]{"com.evil.untrusted"}));
        assertFalse(HookPolicy.isAllowedContextualSearchCaller(10999, new String[]{}));
        assertFalse(HookPolicy.isAllowedContextualSearchCaller(10999, null));
    }

    @Test
    public void classifiesXiaoAiVoiceServiceIntentsAccurately() {
        // White-bar gesture -> Circle to Search
        assertEquals(VoiceIntentRoute.CIRCLE_TO_SEARCH,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Intent.ACTION_ASSIST,
                        "double_click_and_long_click_fullscreen_gesture_line",
                        true, true));
        assertEquals(VoiceIntentRoute.CIRCLE_TO_SEARCH,
                HookPolicy.classifyXiaoAiVoiceIntent(Intent.ACTION_ASSIST, null, true, true));

        // When CS is disabled but BT/voice takeover is enabled, ACTION_ASSIST routes to Gemini
        assertEquals(VoiceIntentRoute.GEMINI_OVERLAY,
                HookPolicy.classifyXiaoAiVoiceIntent(Intent.ACTION_ASSIST, null, false, true));

        // Bluetooth / voice trigger / VOICE_COMMAND -> Gemini Overlay
        assertEquals(VoiceIntentRoute.GEMINI_OVERLAY,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Constants.ACTION_XIAOAI_BLUETOOTH, null, true, true));
        assertEquals(VoiceIntentRoute.GEMINI_OVERLAY,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Constants.ACTION_XIAOAI_VOICE_TRIGGER, null, true, true));
        assertEquals(VoiceIntentRoute.GEMINI_OVERLAY,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Intent.ACTION_VOICE_COMMAND, null, true, true));
        assertEquals(VoiceIntentRoute.GEMINI_OVERLAY,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Intent.ACTION_ASSIST, "bluetooth_headset", true, true));

        // Respects disabled toggle
        assertEquals(VoiceIntentRoute.PASSTHROUGH,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        Constants.ACTION_XIAOAI_BLUETOOTH, null, true, false));
        assertEquals(VoiceIntentRoute.PASSTHROUGH,
                HookPolicy.classifyXiaoAiVoiceIntent(
                        "com.xiaomi.voiceassistant.INTERNAL_SYNC", null, true, true));
        assertEquals(VoiceIntentRoute.PASSTHROUGH,
                HookPolicy.classifyXiaoAiVoiceIntent(null, null, true, true));
    }

    @Test
    public void rewritesProtectedSecureAndSystemSettings() {
        assertEquals(
                Constants.GSB_ASSIST_SERVICE,
                HookPolicy.rewriteProtectedSecureSetting(
                        Constants.SECURE_ASSISTANT,
                        "com.miui.voiceassist/com.xiaomi.voiceassistant.VoiceService"));
        assertEquals(
                Constants.GSB_ASSIST_SERVICE,
                HookPolicy.rewriteProtectedSecureSetting(
                        Constants.SECURE_VOICE_INTERACT,
                        "com.xiaomi.voiceassistant/.Service"));
        assertEquals(
                Constants.GSB_RECOG_SERVICE,
                HookPolicy.rewriteProtectedSecureSetting(
                        Constants.SECURE_VOICE_RECOG,
                        "com.miui.voiceassist/.RecogService"));

        assertNull(HookPolicy.rewriteProtectedSecureSetting(
                Constants.SECURE_ASSISTANT, Constants.GSB_ASSIST_SERVICE));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(
                "unrelated_key", "com.miui.voiceassist/.Service"));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(null, "voiceassist"));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(Constants.SECURE_ASSISTANT, null));

        assertEquals("0", HookPolicy.rewriteProtectedSystemSetting(
                Constants.SYSTEM_XIAOAI_POWER_KEY, "1"));
        assertNull(HookPolicy.rewriteProtectedSystemSetting(
                Constants.SYSTEM_XIAOAI_POWER_KEY, "0"));
        assertNull(HookPolicy.rewriteProtectedSystemSetting("other_key", "1"));
    }

    @Test
    public void matchesSpoofedPixelFeaturesAndProperties() {
        assertTrue(HookPolicy.isSpoofedPixelFeature("com.google.android.feature.PIXEL_EXPERIENCE"));
        assertTrue(HookPolicy.isSpoofedPixelFeature("com.google.android.feature.PIXEL_2024_EXPERIENCE"));
        assertTrue(HookPolicy.isSpoofedPixelFeature("com.google.android.feature.NEXT_GENERATION_ASSISTANT"));
        assertFalse(HookPolicy.isSpoofedPixelFeature("android.hardware.nfc"));
        assertFalse(HookPolicy.isSpoofedPixelFeature(null));

        ModuleConfig.DeviceProfile profile = ModuleConfig.resolveProfile("pixel_9_pro");
        assertEquals("Google", HookPolicy.resolveSpoofProperty("ro.product.manufacturer", profile));
        assertEquals("google", HookPolicy.resolveSpoofProperty("ro.product.vendor.brand", profile));
        assertEquals("Pixel 9 Pro", HookPolicy.resolveSpoofProperty("ro.product.model", profile));
        assertEquals("caiman", HookPolicy.resolveSpoofProperty("ro.product.device", profile));
        assertEquals("caiman", HookPolicy.resolveSpoofProperty("ro.product.name", profile));
        assertEquals("caiman", HookPolicy.resolveSpoofProperty("ro.hardware", profile));
        assertEquals(profile.fingerprint,
                HookPolicy.resolveSpoofProperty("ro.build.fingerprint", profile));
        assertNull(HookPolicy.resolveSpoofProperty("ro.miui.ui.version.name", profile));
        assertNull(HookPolicy.resolveSpoofProperty(null, profile));
        assertNull(HookPolicy.resolveSpoofProperty("ro.product.model", null));
    }

    private static Method method(String name) throws Exception {
        return Fixtures.class.getDeclaredMethod(name);
    }

    private static final class Fixtures {
        void launchVoiceAssistant() {}
        boolean launchAssistAction() { return false; }
        int launchXiaoAiOnPowerLong() { return 0; }
        void startAiKeyAssistant() {}
        boolean triggerXiaoAi() { return false; }
        int openAiKeyOverlay() { return 0; }
        boolean isXiaoAiEnabled() { return false; }
        int getAiKeyState() { return 0; }
        void updateXiaoAiSetting() {}
        void resetAiKey() {}
        void unrelated() {}
        Object launchVoiceAssist() { return null; }
    }

    private static final class StaticFixtures {
        static void launchVoiceAssistant() {}
    }
}
