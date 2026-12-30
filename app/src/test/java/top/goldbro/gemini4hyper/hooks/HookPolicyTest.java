package top.goldbro.gemini4hyper.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;

import top.goldbro.gemini4hyper.Constants;
import top.goldbro.gemini4hyper.ModuleConfig.NavigationBarAction;
import top.goldbro.gemini4hyper.hooks.HookPolicy.VoiceIntentRoute;

import org.junit.Test;

public class HookPolicyTest {

    private static final String GESTURE_LINE = "double_click_and_long_click_fullscreen_gesture_line";

    @Test
    public void authorizesOnlyAllowlistedContextualSearchCallers() {
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(0, null));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(1000, null));
        // The system uid of a second user, and of the dual-app user 999.
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(1001000, null));
        assertTrue(HookPolicy.isAllowedContextualSearchCaller(99901000, null));
        assertFalse(HookPolicy.isAllowedContextualSearchCaller(1010999, null));
        for (String pkg : new String[]{
                Constants.MIUI_HOME_PKG, Constants.SYSTEMUI_PKG, Constants.GSB_PKG}) {
            assertTrue(HookPolicy.isAllowedContextualSearchCaller(10123, new String[]{pkg}));
        }
        assertFalse(HookPolicy.isAllowedContextualSearchCaller(
                10999, new String[]{"com.evil.untrusted"}));
        assertFalse(HookPolicy.isAllowedContextualSearchCaller(10999, null));
    }

    @Test
    public void routesNavigationBarByItsOwnOptionOnly() {
        for (boolean voiceEntries : new boolean[]{true, false}) {
            for (String startFrom : new String[]{GESTURE_LINE, "long_press_home_key", null}) {
                // The home key asks for XiaoAi's screen recognition.
                for (String function : new String[]{null, "start_screen_recognition"}) {
                    assertEquals(VoiceIntentRoute.GEMINI, HookPolicy.classifyXiaoAiVoiceIntent(
                            Intent.ACTION_ASSIST, startFrom, function,
                            NavigationBarAction.GEMINI, voiceEntries));
                    assertEquals(VoiceIntentRoute.CIRCLE_TO_SEARCH, HookPolicy.classifyXiaoAiVoiceIntent(
                            Intent.ACTION_ASSIST, startFrom, function,
                            NavigationBarAction.CIRCLE_TO_SEARCH, voiceEntries));
                    assertEquals(VoiceIntentRoute.PASSTHROUGH, HookPolicy.classifyXiaoAiVoiceIntent(
                            Intent.ACTION_ASSIST, startFrom, function,
                            NavigationBarAction.SYSTEM, voiceEntries));
                }
            }
        }
    }

    @Test
    public void routesVoiceEntriesByVoiceSwitchOnly() {
        for (NavigationBarAction navigationBar : NavigationBarAction.values()) {
            for (String action : new String[]{Constants.ACTION_XIAOAI_BLUETOOTH,
                    Constants.ACTION_XIAOAI_VOICE_TRIGGER, Intent.ACTION_VOICE_COMMAND}) {
                assertEquals(VoiceIntentRoute.GEMINI,
                        HookPolicy.classifyXiaoAiVoiceIntent(action, null, null, navigationBar, true));
                assertEquals(VoiceIntentRoute.PASSTHROUGH,
                        HookPolicy.classifyXiaoAiVoiceIntent(action, null, null, navigationBar, false));
            }
            for (String startFrom : new String[]{"headset", "long_press_mi_ai_key"}) {
                assertEquals(VoiceIntentRoute.GEMINI, HookPolicy.classifyXiaoAiVoiceIntent(
                        Intent.ACTION_ASSIST, startFrom, null, navigationBar, true));
                assertEquals(VoiceIntentRoute.PASSTHROUGH, HookPolicy.classifyXiaoAiVoiceIntent(
                        Intent.ACTION_ASSIST, startFrom, null, navigationBar, false));
            }
        }
    }

    @Test
    public void leavesOtherXiaoAiFunctionsAlone() {
        String[][] requests = {
                {"click_mi_ai_key", null},
                {"three_gesture_up", null},
                {"shortcut_key", "xiaoai_memory_screen"},
                {"two_gesture_long_press", "start_screen_recognition"},
        };
        for (String[] request : requests) {
            assertEquals(request[0], VoiceIntentRoute.PASSTHROUGH, HookPolicy.classifyXiaoAiVoiceIntent(
                    Intent.ACTION_ASSIST, request[0], request[1], NavigationBarAction.GEMINI, true));
        }
    }

    @Test
    public void leavesPowerKeyAndInternalIntentsToXiaoAi() {
        assertEquals(VoiceIntentRoute.PASSTHROUGH, HookPolicy.classifyXiaoAiVoiceIntent(
                Intent.ACTION_ASSIST, "long_press_power_key", null, NavigationBarAction.GEMINI, true));
        assertEquals(VoiceIntentRoute.PASSTHROUGH, HookPolicy.classifyXiaoAiVoiceIntent(
                "com.xiaomi.voiceassistant.INTERNAL_SYNC", null, null, NavigationBarAction.GEMINI, true));
        assertEquals(VoiceIntentRoute.PASSTHROUGH,
                HookPolicy.classifyXiaoAiVoiceIntent(null, null, null, NavigationBarAction.GEMINI, true));
    }

    @Test
    public void rewritesOnlyXiaoAiValuesOfProtectedSettings() {
        assertEquals(Constants.GSB_ASSIST_SERVICE, HookPolicy.rewriteProtectedSecureSetting(
                Constants.SECURE_ASSISTANT,
                "com.miui.voiceassist/com.xiaomi.voiceassistant.VoiceService"));
        assertEquals(Constants.GSB_ASSIST_SERVICE, HookPolicy.rewriteProtectedSecureSetting(
                Constants.SECURE_VOICE_INTERACT, "com.xiaomi.voiceassistant/.Service"));
        assertEquals(Constants.GSB_RECOG_SERVICE, HookPolicy.rewriteProtectedSecureSetting(
                Constants.SECURE_VOICE_RECOG, "com.miui.voiceassist/.RecogService"));

        assertNull(HookPolicy.rewriteProtectedSecureSetting(
                Constants.SECURE_ASSISTANT, Constants.GSB_ASSIST_SERVICE));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(
                "unrelated_key", "com.miui.voiceassist/.Service"));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(null, "voiceassist"));
        assertNull(HookPolicy.rewriteProtectedSecureSetting(Constants.SECURE_ASSISTANT, null));
    }

    @Test
    public void spoofsPixelFeaturesAndPropertiesOnly() {
        assertTrue(HookPolicy.isSpoofedPixelFeature("com.google.android.feature.PIXEL_EXPERIENCE"));
        assertFalse(HookPolicy.isSpoofedPixelFeature("android.hardware.nfc"));
        assertFalse(HookPolicy.isSpoofedPixelFeature(null));

        assertEquals("google", HookPolicy.resolveSpoofProperty("ro.product.vendor.brand"));
        assertEquals("Pixel 9 Pro", HookPolicy.resolveSpoofProperty("ro.product.model"));
        assertEquals("caiman", HookPolicy.resolveSpoofProperty("ro.hardware"));
        assertNull(HookPolicy.resolveSpoofProperty("ro.miui.ui.version.name"));
        assertNull(HookPolicy.resolveSpoofProperty(null));
    }
}
