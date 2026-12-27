package io.github.fulu2778.geminimi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ModuleConfigTest {

    @Test
    public void clampsLongPressWithinBounds() {
        assertEquals(ModuleConfig.MIN_POWER_LONG_PRESS_MS, ModuleConfig.clampLongPressMs(0));
        assertEquals(ModuleConfig.MIN_POWER_LONG_PRESS_MS, ModuleConfig.clampLongPressMs(100));
        assertEquals(500, ModuleConfig.clampLongPressMs(500));
        assertEquals(ModuleConfig.MAX_POWER_LONG_PRESS_MS, ModuleConfig.clampLongPressMs(5000));
    }

    @Test
    public void clampsPowerMenuDelayWithSafeGapAboveLongPress() {
        assertEquals(1500, ModuleConfig.clampPowerMenuDelayMs(500, 500));
        assertEquals(2000, ModuleConfig.clampPowerMenuDelayMs(1500, 1500));
        assertEquals(3000, ModuleConfig.clampPowerMenuDelayMs(3000, 500));
        assertEquals(ModuleConfig.MAX_POWER_MENU_DELAY_MS,
                ModuleConfig.clampPowerMenuDelayMs(99999, 500));
    }

    @Test
    public void resolvesKnownAndUnknownDeviceProfilesSafely() {
        ModuleConfig.DeviceProfile p9p = ModuleConfig.resolveProfile("pixel_9_pro");
        assertEquals("Pixel 9 Pro", p9p.model);
        assertEquals("caiman", p9p.device);

        ModuleConfig.DeviceProfile s24 = ModuleConfig.resolveProfile("s24_ultra");
        assertEquals("SM-S928B", s24.model);
        assertEquals(3, ModuleConfig.profileIndex("s24_ultra"));

        assertEquals("pixel_9_pro", ModuleConfig.resolveProfile("nonexistent").id);
        assertEquals("pixel_9_pro", ModuleConfig.resolveProfile(null).id);
        assertEquals(0, ModuleConfig.profileIndex("nonexistent"));
    }

    @Test
    public void returnsSafeDefaultsWhenModuleIsNull() {
        assertTrue(ModuleConfig.isPowerKeyEnabled(null));
        assertFalse(ModuleConfig.isAllowLockscreen(null));
        assertEquals(500, ModuleConfig.getPowerLongPressMs(null));
        assertEquals(3000, ModuleConfig.getPowerMenuDelayMs(null));
        assertTrue(ModuleConfig.isHapticEnabled(null));

        assertTrue(ModuleConfig.isTakeoverAllShortcuts(null));
        assertTrue(ModuleConfig.isTakeoverBluetoothAndVoice(null));
        assertTrue(ModuleConfig.isGuardXiaoAiSystemKeys(null));
        assertTrue(ModuleConfig.isVisWarmupEnabled(null));

        assertTrue(ModuleConfig.isCircleToSearchEnabled(null));
        assertTrue(ModuleConfig.isSpoofEnabled(null));
        assertEquals("pixel_9_pro", ModuleConfig.getSpoofProfile(null).id);
        assertTrue(ModuleConfig.isPixelFeaturesEnabled(null));
        assertFalse(ModuleConfig.isVerboseLogging(null));
    }
}
