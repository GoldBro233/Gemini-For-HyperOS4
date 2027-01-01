package top.goldbro.gemini4hyper;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.provider.Settings;

/** Which configured gestures HyperOS can currently deliver to XiaoAi. */
public final class GestureAvailability {
    private static final String GESTURES = "force_fsg_nav_bar";
    private static final String HIDDEN = "hide_gesture_line";
    private static final String LONG_PRESS = "NavLongPress";
    private static final String HOME = "long_press_home_key";
    private static final String TWO = "two_gesture_long_press";
    private static final String THREE = "three_gesture_up";

    public final boolean gestureNavigation;
    public final boolean lineHidden;
    public final boolean navigation;
    public final boolean twoFinger;
    public final boolean threeFinger;

    private GestureAvailability(ContentResolver cr) {
        gestureNavigation = Settings.Global.getInt(cr, GESTURES, 0) != 0;
        lineHidden = gestureNavigation && Settings.Global.getInt(cr, HIDDEN, 0) != 0;
        if (gestureNavigation) {
            String action = Settings.Secure.getString(cr, LONG_PRESS);
            navigation = !lineHidden && (action == null || action.startsWith("VoiceAssistant"));
        } else {
            navigation = startsXiaoAi(cr, HOME);
        }
        twoFinger = startsXiaoAi(cr, TWO);
        threeFinger = startsXiaoAi(cr, THREE);
    }

    private static boolean startsXiaoAi(ContentResolver cr, String gesture) {
        String action = Settings.System.getString(cr, gesture);
        return "launch_voice_assistant".equals(action)
                || "launch_xiaoai_screen_identification".equals(action)
                || "launch_ai_memory".equals(action);
    }

    public static GestureAvailability read(ContentResolver cr) {
        return new GestureAvailability(cr);
    }

    public static void observe(ContentResolver cr, ContentObserver observer) {
        cr.registerContentObserver(Settings.Global.getUriFor(GESTURES), false, observer);
        cr.registerContentObserver(Settings.Global.getUriFor(HIDDEN), false, observer);
        cr.registerContentObserver(Settings.Secure.getUriFor(LONG_PRESS), false, observer);
        cr.registerContentObserver(Settings.System.getUriFor(HOME), false, observer);
        cr.registerContentObserver(Settings.System.getUriFor(TWO), false, observer);
        cr.registerContentObserver(Settings.System.getUriFor(THREE), false, observer);
    }
}
