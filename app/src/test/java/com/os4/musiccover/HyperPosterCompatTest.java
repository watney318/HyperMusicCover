package com.os4.musiccover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.os4.musiccover.cover.MotionCover;
import com.os4.musiccover.shade.LockShadeBackdrop;
import com.os4.musiccover.shade.LockShadeConfig;

import org.junit.Test;

/** Unit tests for HyperPoster super wallpaper detection, unlock animations, and motion cover gating. */
public class HyperPosterCompatTest {

    @Test
    public void matchesOnlyHyperPosterPackage() {
        assertTrue(HyperPosterCompat.matchesPackage("com.hyper.poster"));
        assertFalse(HyperPosterCompat.matchesPackage("com.miui.miwallpaper"));
        assertFalse(HyperPosterCompat.matchesPackage("com.hyper.poster.debug"));
        assertFalse(HyperPosterCompat.matchesPackage(""));
        assertFalse(HyperPosterCompat.matchesPackage(null));
    }

    @Test
    public void nullContextSafelyReportsInactive() {
        assertFalse(HyperPosterCompat.detectSuperWallpaperActive(null));
    }

    @Test
    public void compatEnabledReflectsSettingState() {
        boolean prev = Settings.HYPERPOSTER_COMPAT.on();
        try {
            Settings.HYPERPOSTER_COMPAT.set(true);
            assertTrue(HyperPosterCompat.isCompatEnabled());
            Settings.HYPERPOSTER_COMPAT.set(false);
            assertFalse(HyperPosterCompat.isCompatEnabled());
        } finally {
            Settings.HYPERPOSTER_COMPAT.set(prev);
        }
    }

    @Test
    public void unlockScaleForRatioStaysUnscaled() {
        assertEquals(1f, HyperPosterCompat.unlockScaleForRatio(0f), 1e-4f);
        assertEquals(1f, HyperPosterCompat.unlockScaleForRatio(0.5f), 1e-4f);
        assertEquals(1f, HyperPosterCompat.unlockScaleForRatio(1f), 1e-4f);
        assertEquals(1f, HyperPosterCompat.unlockScaleForRatio(Float.NaN), 1e-4f);
    }

    @Test
    public void coverTintLightnessClassification() {
        assertFalse(HyperPosterCompat.isCoverTintLight(0));
        assertFalse(HyperPosterCompat.isCoverTintLight(0xFF101820));
        assertTrue(HyperPosterCompat.isCoverTintLight(0xFFF0F2F5));
    }

    @Test
    public void unlockBlurPxForRatioQuantizesSafely() {
        assertEquals(0, HyperPosterCompat.unlockBlurPxForRatio(0f, 3f));
        assertEquals(0, HyperPosterCompat.unlockBlurPxForRatio(0.005f, 3f));
        assertEquals(0, HyperPosterCompat.unlockBlurPxForRatio(1f, 0f));
        assertEquals(0, HyperPosterCompat.unlockBlurPxForRatio(Float.NaN, 3f));
        assertEquals(36, HyperPosterCompat.unlockBlurPxForRatio(0.5f, 3f));
        assertEquals(72, HyperPosterCompat.unlockBlurPxForRatio(1f, 3f));
        assertEquals(72, HyperPosterCompat.unlockBlurPxForRatio(1.5f, 3f));
    }

    @Test
    public void motionCoverAllowsFullScreenOnSuperWallpaperWhenCompatEnabled() {
        // Without HyperPoster compat, video/super wallpaper skips full-screen lock motion.
        assertFalse(MotionCover.shouldFetchVideo(false, true, false, true, false, false));
        // With HyperPoster compat enabled, full-screen lock motion fetches via CompatVideo.
        assertTrue(MotionCover.shouldFetchVideo(false, true, false, true, false, true));
        // Still respects the user's motion cover master switch.
        assertFalse(MotionCover.shouldFetchVideo(false, false, false, true, false, true));
    }

    @Test
    public void lockShadeSuperWallpaperPolicyRequiresSystemBgCompatAndBridge() {
        assertTrue(HyperPosterCompat.shouldUseSuperWallpaperForLockShade(
                LockShadeConfig.BG_SYSTEM, true, true));
        assertFalse(HyperPosterCompat.shouldUseSuperWallpaperForLockShade(
                LockShadeConfig.BG_CUSTOM, true, true));
        assertFalse(HyperPosterCompat.shouldUseSuperWallpaperForLockShade(
                LockShadeConfig.BG_SYSTEM, false, true));
        assertFalse(HyperPosterCompat.shouldUseSuperWallpaperForLockShade(
                LockShadeConfig.BG_SYSTEM, true, false));
    }

    @Test
    public void lockShadeUnlockRatioMapsProgressInversely() {
        assertEquals(1f, HyperPosterCompat.lockShadeUnlockRatioForProgress(0f), 1e-4f);
        assertEquals(0.5f, HyperPosterCompat.lockShadeUnlockRatioForProgress(0.5f), 1e-4f);
        assertEquals(0f, HyperPosterCompat.lockShadeUnlockRatioForProgress(1f), 1e-4f);
        assertEquals(1f, HyperPosterCompat.lockShadeUnlockRatioForProgress(-0.5f), 1e-4f);
        assertEquals(0f, HyperPosterCompat.lockShadeUnlockRatioForProgress(1.5f), 1e-4f);
        assertEquals(1f, HyperPosterCompat.lockShadeUnlockRatioForProgress(Float.NaN), 1e-4f);
    }

    @Test
    public void staticFallbackStaysVisibleUntilSuperWallpaperFirstFrameReady() {
        assertTrue(LockShadeBackdrop.shouldShowStaticFallbackUnderSuperWallpaper(false, false));
        assertTrue(LockShadeBackdrop.shouldShowStaticFallbackUnderSuperWallpaper(false, true));
        assertTrue(LockShadeBackdrop.shouldShowStaticFallbackUnderSuperWallpaper(true, false));
        assertFalse(LockShadeBackdrop.shouldShowStaticFallbackUnderSuperWallpaper(true, true));
    }

    @Test
    public void lockShadeProgressDeduplicatesSubsequentExitAfterKeyguardTeardown() {
        // Active -> inactive sends once (whether restoring desktop or keeping locked pose).
        assertTrue(HyperPosterCompat.shouldSendLockShadeProgress(
                true, 1f, true, false, 0f, true));
        assertTrue(HyperPosterCompat.shouldSendLockShadeProgress(
                true, 1f, true, false, 0f, false));
        // Once inactive, follow-up hide(false) calls must not emit a conflicting exit IPC.
        assertFalse(HyperPosterCompat.shouldSendLockShadeProgress(
                false, -1f, false, false, 0f, false));
        assertFalse(HyperPosterCompat.shouldSendLockShadeProgress(
                false, -1f, false, false, 0f, true));
        // Re-entering active always sends.
        assertTrue(HyperPosterCompat.shouldSendLockShadeProgress(
                false, -1f, false, true, 0f, false));
        // Small delta while active is deduplicated unless settledOpen flips.
        assertFalse(HyperPosterCompat.shouldSendLockShadeProgress(
                true, 0.5f, false, true, 0.5005f, false));
        assertTrue(HyperPosterCompat.shouldSendLockShadeProgress(
                true, 1f, false, true, 1f, true));
    }

    @Test
    public void lockShadeSurfaceVisibilityMapsPrimingHiddenBlendingAndOpaque() {
        assertEquals(HyperPosterCompat.SHADE_VIS_HIDDEN,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(false, false, 1f));
        assertEquals(HyperPosterCompat.SHADE_VIS_BLENDING,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, false, 0f));
        assertEquals(HyperPosterCompat.SHADE_VIS_HIDDEN,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, true, 0f));
        assertEquals(HyperPosterCompat.SHADE_VIS_BLENDING,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, true, 0.4f));
        assertEquals(HyperPosterCompat.SHADE_VIS_OPAQUE,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, true, 1f));
        assertEquals(HyperPosterCompat.SHADE_VIS_HIDDEN,
                HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, true, Float.NaN));
    }
}
