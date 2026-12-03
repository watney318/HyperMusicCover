package com.os4.musiccover;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.os4.musiccover.clock.ClockCollapse;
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
    public void landscapeLeftBoundsRespectDisplayCutouts() {
        assertArrayEquals(new int[]{0, 1200}, HyperLightCompat.landscapeLeftBounds(2400, 0, 0));
        assertArrayEquals(new int[]{120, 1260}, HyperLightCompat.landscapeLeftBounds(2400, 120, 0));
        assertArrayEquals(new int[]{0, 1140}, HyperLightCompat.landscapeLeftBounds(2400, 0, 120));
    }
}
