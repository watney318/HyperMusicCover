package com.os4.musiccover;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.os4.musiccover.clock.ClockCollapse;
import com.os4.musiccover.cover.CompatVideo;
import com.os4.musiccover.cover.MotionCover;
import com.os4.musiccover.wallpaper.WallpaperFade;

import org.junit.Test;

/**
 * Pure JVM tests for {@link HyperLightCompat}'s decision rules, pull-down backdrop fade curve,
 * settled touch gate, and landscape left-column bounds.
 */
public class HyperLightCompatTest {

    @Test
    public void computeActiveRequiresCompatEnabledAndUnlocked() {
        assertFalse(HyperLightCompat.computeActive(false, false, true, true, 1, true));
        assertFalse(HyperLightCompat.computeActive(true, true, true, true, 1, true));
        assertFalse(HyperLightCompat.computeActive(true, true, false, false, 1, true));
    }

    @Test
    public void computeActiveTrustsInterceptInvisibleWhenPanelKnown() {
        assertTrue(HyperLightCompat.computeActive(true, false, true, true, 0, false));
        // Even if NSSL still reads barState=1 during a normal unlock tail, panel intercept=false
        // prevents false activation outside HyperLight.
        assertFalse(HyperLightCompat.computeActive(true, false, true, false, 1, true));
    }

    @Test
    public void computeActiveFallsBackToNsslBarStateBeforePanelSeen() {
        assertTrue(HyperLightCompat.computeActive(true, false, false, false, 1, true));
        assertFalse(HyperLightCompat.computeActive(true, false, false, false, 1, false));
        assertFalse(HyperLightCompat.computeActive(true, false, false, false, 0, true));
    }

    @Test
    public void settledBoundsGateOnlyNearOrigin() {
        assertTrue(HyperLightCompat.isWithinSettledBounds(0f, 0f));
        assertTrue(HyperLightCompat.isWithinSettledBounds(1.5f, -1.9f));
        assertFalse(HyperLightCompat.isWithinSettledBounds(2.5f, 0f));
        assertFalse(HyperLightCompat.isWithinSettledBounds(0f, -2.5f));
        assertFalse(HyperLightCompat.isWithinSettledBounds(-200f, -100f));
    }

    @Test
    public void pullFadeAlphaMatchesTopHalfGlassRevealAndBottomHalfFade() {
        int h = 2400;
        assertEquals(0f, HyperLightCompat.pullFadeAlpha(-2400f, h), 1e-4f);
        assertEquals(0f, HyperLightCompat.pullFadeAlpha(-1200f, h), 1e-4f);
        assertEquals(0.5f, HyperLightCompat.pullFadeAlpha(-600f, h), 1e-4f);
        assertEquals(1f, HyperLightCompat.pullFadeAlpha(0f, h), 1e-4f);
        assertEquals(1f, HyperLightCompat.pullFadeAlpha(50f, h), 1e-4f);
        assertEquals(0f, HyperLightCompat.pullFadeAlpha(-3000f, h), 1e-4f);

        assertEquals(1f, HyperLightCompat.pullFadeAlpha(0f, 0), 1e-4f);
        assertEquals(0f, HyperLightCompat.pullFadeAlpha(-10f, 0), 1e-4f);
    }

    @Test
    public void coverBackdropIncludesVideoAndExcludesKeepWallpaper() {
        assertTrue(HyperLightCompat.isCoverBackdropWanted(true, true, false, false));
        assertTrue(HyperLightCompat.isCoverBackdropWanted(true, true, false, true));
        assertFalse(HyperLightCompat.isCoverBackdropWanted(false, true, false, false));
        assertFalse(HyperLightCompat.isCoverBackdropWanted(true, false, false, false));
        assertFalse(HyperLightCompat.isCoverBackdropWanted(true, true, true, false));
        assertFalse(HyperLightCompat.isCoverBackdropWanted(true, true, true, true));
    }

    @Test
    public void backdropEaseOutCubicEndpointsAndMonotonicity() {
        assertEquals(0f, HyperLightBackdrop.easeOutCubic(-0.2f), 1e-4f);
        assertEquals(0f, HyperLightBackdrop.easeOutCubic(0f), 1e-4f);
        assertEquals(0.875f, HyperLightBackdrop.easeOutCubic(0.5f), 1e-4f);
        assertEquals(1f, HyperLightBackdrop.easeOutCubic(1f), 1e-4f);
        assertEquals(1f, HyperLightBackdrop.easeOutCubic(1.5f), 1e-4f);
    }

    @Test
    public void backdropMidpointBlurPeaksAtHalfAndClearsAtEnds() {
        float density = 3f;
        assertEquals(0f, HyperLightBackdrop.midpointBlurRadiusPx(0f, HyperLightBackdrop.ENTER_EXIT_BLUR_DP, density), 1e-4f);
        assertEquals(0f, HyperLightBackdrop.midpointBlurRadiusPx(1f, HyperLightBackdrop.ENTER_EXIT_BLUR_DP, density), 1e-4f);
        assertEquals(30f, HyperLightBackdrop.midpointBlurRadiusPx(0.5f, HyperLightBackdrop.ENTER_EXIT_BLUR_DP, density), 1e-3f);
        float quarter = HyperLightBackdrop.midpointBlurRadiusPx(0.25f, HyperLightBackdrop.ENTER_EXIT_BLUR_DP, density);
        assertTrue(quarter > 0f);
        assertTrue(quarter < 30f);
        assertEquals(0f, HyperLightBackdrop.midpointBlurRadiusPx(0.5f, 0f, density), 1e-4f);
    }

    @Test
    public void backdropBlurDpRespectsToggle() {
        assertEquals(0f, HyperLightBackdrop.blurDpFor(false, false), 1e-4f);
        assertEquals(0f, HyperLightBackdrop.blurDpFor(false, true), 1e-4f);
        assertEquals(10f, HyperLightBackdrop.blurDpFor(true, false), 1e-4f);
        assertEquals(6f, HyperLightBackdrop.blurDpFor(true, true), 1e-4f);
    }

    @Test
    public void wallpaperFadeBlurCurveMatchesMidpointAndEndpoints() {
        float density = 3f;
        assertEquals(10f, WallpaperFade.ENTER_EXIT_BLUR_DP, 1e-4f);
        assertEquals(6f, WallpaperFade.TRACK_SWAP_BLUR_DP, 1e-4f);
        assertEquals(0f, WallpaperFade.midpointBlurRadiusPx(0f, WallpaperFade.ENTER_EXIT_BLUR_DP, density), 1e-4f);
        assertEquals(0f, WallpaperFade.midpointBlurRadiusPx(1f, WallpaperFade.ENTER_EXIT_BLUR_DP, density), 1e-4f);
        assertEquals(30f, WallpaperFade.midpointBlurRadiusPx(0.5f, WallpaperFade.ENTER_EXIT_BLUR_DP, density), 1e-3f);
        assertEquals(0f, WallpaperFade.midpointBlurMix(0f), 1e-4f);
        assertEquals(0f, WallpaperFade.midpointBlurMix(1f), 1e-4f);
        assertEquals(1f, WallpaperFade.midpointBlurMix(0.5f), 1e-4f);
        float tenthMix = WallpaperFade.midpointBlurMix(0.1f);
        assertTrue(tenthMix > 0f);
        assertTrue(tenthMix < 1f);
    }

    @Test
    public void backdropCombinedAndFallbackAlphaHandleVerticalAndHorizontalFade() {
        assertEquals(0.4f, HyperLightBackdrop.combinedAlpha(0.8f, 0.5f), 1e-4f);
        assertEquals(0f, HyperLightBackdrop.combinedAlpha(0f, 1f), 1e-4f);
        assertEquals(1f, HyperLightBackdrop.combinedAlpha(1.5f, 1.5f), 1e-4f);
        assertEquals(0f, HyperLightBackdrop.fallbackHostAlpha(0f, 2400, 0f), 1e-4f);
        assertEquals(0.25f, HyperLightBackdrop.fallbackHostAlpha(-600f, 2400, 0.5f), 1e-4f);
        assertEquals(1f, HyperLightBackdrop.fallbackHostAlpha(0f, 2400, 1f), 1e-4f);
    }

    @Test
    public void clockCollapseSkipsCompatRootTranslationOnlyWhenActive() {
        Object root = new Object();
        Object other = new Object();
        assertTrue(ClockCollapse.shouldSkipAncestorTranslation(true, root, root));
        assertFalse(ClockCollapse.shouldSkipAncestorTranslation(false, root, root));
        assertFalse(ClockCollapse.shouldSkipAncestorTranslation(true, other, root));
        assertFalse(ClockCollapse.shouldSkipAncestorTranslation(true, root, null));
    }

    @Test
    public void compatVideoOutputSizePreservesAspectAndEvenBounds() {
        // Portrait phone (1200x2670) capped at 1600 long side -> even dimensions preserving aspect.
        int[] phone = CompatVideo.computeOutputSize(1200, 2670, 1600);
        assertEquals(1600, phone[1]);
        assertEquals(0, phone[0] % 2);
        assertEquals(0, phone[1] % 2);
        assertEquals(1200f / 2670f, phone[0] / (float) phone[1], 0.005f);

        // Landscape tablet (3048x2032) capped at 1600 long side.
        int[] tablet = CompatVideo.computeOutputSize(3048, 2032, 1600);
        assertEquals(1600, tablet[0]);
        assertEquals(0, tablet[0] % 2);
        assertEquals(0, tablet[1] % 2);
        assertEquals(3048f / 2032f, tablet[0] / (float) tablet[1], 0.005f);

        // Smaller than cap keeps native even dimensions.
        int[] small = CompatVideo.computeOutputSize(720, 1280, 1600);
        assertArrayEquals(new int[]{720, 1280}, small);
    }

    @Test
    public void compatVideoPlayGateRequiresFullStyleActiveAndVisible() {
        assertTrue(CompatVideo.shouldPlayFullMotion(true, true, true, true, true, 0.5f));
        assertFalse(CompatVideo.shouldPlayFullMotion(false, true, true, true, true, 1f));
        assertFalse(CompatVideo.shouldPlayFullMotion(true, false, true, true, true, 1f));
        assertFalse(CompatVideo.shouldPlayFullMotion(true, true, false, true, true, 1f));
        assertFalse(CompatVideo.shouldPlayFullMotion(true, true, true, false, true, 1f));
        assertFalse(CompatVideo.shouldPlayFullMotion(true, true, true, true, false, 1f));
        assertFalse(CompatVideo.shouldPlayFullMotion(true, true, true, true, true, 0.05f));

        // Small blur target keeps portrait at 48w and landscape at 224h (matching CoverCompose & WallpaperVideo).
        int[] portraitSmall = CompatVideo.computeSmallBlurSize(720, 1600);
        assertEquals(48, portraitSmall[0]);
        assertEquals(107, portraitSmall[1]);
        int[] landscapeSmall = CompatVideo.computeSmallBlurSize(1600, 1066);
        assertEquals(336, landscapeSmall[0]);
        assertEquals(224, landscapeSmall[1]);
    }

    @Test
    public void backdropOcclusionPoliciesSkipCoveredWallpaperAndStaticCover() {
        assertTrue(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(true, true, 1f, false, true));
        assertFalse(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(false, true, 1f, false, true));
        assertFalse(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(true, false, 1f, false, true));
        assertFalse(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(true, true, 0.9f, false, true));
        assertFalse(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(true, true, 1f, true, true));
        assertFalse(HyperLightBackdrop.shouldHideOrigWallpaperUnderCover(true, true, 1f, false, false));

        assertTrue(HyperLightBackdrop.shouldSkipStaticUnderVideo(true, 1f, false));
        assertTrue(HyperLightBackdrop.shouldSkipStaticUnderVideo(true, 0.9995f, false));
        assertFalse(HyperLightBackdrop.shouldSkipStaticUnderVideo(true, 0.8f, false));
        assertFalse(HyperLightBackdrop.shouldSkipStaticUnderVideo(false, 1f, false));
        assertFalse(HyperLightBackdrop.shouldSkipStaticUnderVideo(true, 1f, true));

        // Both Soft Glass and Classic Blur defer direct SurfaceView until settled OPEN to avoid mid-pull relayout flicker.
        assertFalse(HyperLightBackdrop.canShowDirectVideoSurface(true, false, false, false));
        assertTrue(HyperLightBackdrop.canShowDirectVideoSurface(true, false, false, true));
        assertFalse(HyperLightBackdrop.canShowDirectVideoSurface(true, false, true, false));
        assertTrue(HyperLightBackdrop.canShowDirectVideoSurface(true, false, true, true));
        assertFalse(HyperLightBackdrop.canShowDirectVideoSurface(false, false, false, true));
        assertFalse(HyperLightBackdrop.canShowDirectVideoSurface(true, true, false, true));
    }

    @Test
    public void compatVideoLinearStepClampsAndConverges() {
        assertEquals(0.5f, CompatVideo.stepLinear(0f, 1f, 140f, 280f), 1e-4f);
        assertEquals(1f, CompatVideo.stepLinear(0.8f, 1f, 200f, 280f), 1e-4f);
        assertEquals(0.5f, CompatVideo.stepLinear(1f, 0f, 175f, 350f), 1e-4f);
        assertEquals(0f, CompatVideo.stepLinear(0.1f, 0f, 200f, 350f), 1e-4f);
        assertEquals(1f, CompatVideo.stepLinear(0f, 1f, 16f, 0f), 1e-4f);
    }

    @Test
    public void builtInPreDrawSuppressionAndFrameDirtyChecksSkipRedundantPushes() {
        assertTrue(HyperLightCompat.shouldSuppressPreDrawWatcher(true, false));
        assertTrue(HyperLightCompat.shouldSuppressPreDrawWatcher(false, true));
        assertTrue(HyperLightCompat.shouldSuppressPreDrawWatcher(true, true));
        assertFalse(HyperLightCompat.shouldSuppressPreDrawWatcher(false, false));

        // First frame always dispatches; identical steady-state frame skips.
        assertTrue(HyperLightCompat.shouldDispatchBuiltInFrame(
                false, 0f, 0f, 1f, 2400, 1f, 0f, 0f, 1f, 2400, 1f));
        assertFalse(HyperLightCompat.shouldDispatchBuiltInFrame(
                true, 0f, 0f, 1f, 2400, 1f, 0f, 0f, 1f, 2400, 1f));
        // Sub-threshold jitter skips unless crossing exact 0f/1f endpoint.
        assertFalse(HyperLightCompat.shouldDispatchBuiltInFrame(
                true, 10f, -500f, 0.5f, 2400, 0.5f, 10.005f, -500.005f, 0.5001f, 2400, 0.5001f));
        assertTrue(HyperLightCompat.shouldDispatchBuiltInFrame(
                true, 0f, -0.005f, 1f, 2400, 1f, 0f, 0f, 1f, 2400, 1f));
        assertTrue(HyperLightCompat.shouldDispatchBuiltInFrame(
                true, 0f, 0f, 1f, 2400, 0.9998f, 0f, 0f, 1f, 2400, 1f));
        assertTrue(HyperLightCompat.shouldDispatchBuiltInFrame(
                true, 0f, 0f, 1f, 2400, 1f, 0f, 0f, 1f, 2600, 1f));

        // During drag-down with backdropAlpha fixed at 0f, cover alpha sync skips every frame.
        assertFalse(HyperLightCompat.shouldSyncBackdropAlpha(true, 0f, 0f));
        assertTrue(HyperLightCompat.shouldSyncBackdropAlpha(false, 0f, 0f));
        assertTrue(HyperLightCompat.shouldSyncBackdropAlpha(true, 0f, 0.02f));
        assertTrue(HyperLightCompat.shouldSyncBackdropAlpha(true, 0.9998f, 1f));
    }

    @Test
    public void motionCoverSplitFetchGateRespectsLockAndShadeSeparately() {
        // Defaults: lock screen motion cover enabled, notification shade motion cover disabled.
        assertTrue(SettingSpec.MOTION.defBool);
        assertFalse(SettingSpec.MOTION_SHADE.defBool);

        // Full-screen cover without video wallpaper: either lock or active shade triggers fetch.
        assertTrue(MotionCover.shouldFetchVideo(false, true, false, false, false));
        assertTrue(MotionCover.shouldFetchVideo(false, false, true, false, true));
        assertFalse(MotionCover.shouldFetchVideo(false, false, true, false, false));
        assertFalse(MotionCover.shouldFetchVideo(false, false, false, false, true));

        // Full-screen cover with video lock wallpaper: only shade motion with LockShade enabled fetches.
        assertFalse(MotionCover.shouldFetchVideo(false, true, false, true, true));
        assertTrue(MotionCover.shouldFetchVideo(false, false, true, true, true));
        assertFalse(MotionCover.shouldFetchVideo(false, true, true, true, false));

        // Square card cover: lock motion works even with video wallpaper; shade motion requires LockShade.
        assertTrue(MotionCover.shouldFetchVideo(true, true, false, true, false));
        assertTrue(MotionCover.shouldFetchVideo(true, false, true, true, true));
        assertFalse(MotionCover.shouldFetchVideo(true, false, true, false, false));
        assertFalse(MotionCover.shouldFetchVideo(true, false, false, false, true));
    }
}
