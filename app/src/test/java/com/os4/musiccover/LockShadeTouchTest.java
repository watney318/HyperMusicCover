package com.os4.musiccover;

import com.os4.musiccover.shade.LockShadeController;
import com.os4.musiccover.shade.LockShadeState;
import com.os4.musiccover.shade.LockShadeTouch;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Pure JVM tests for Stage 3 LockShade touch routing, Control Center switch, and SysUi flags. */
public class LockShadeTouchTest {

    @Test
    public void horizontalControlCenterSwitchRespectsOrientationDirectionAndSlop() {
        float slop = 24f;
        // Portrait LTR: swipe left triggers CC switch, swipe right does not
        assertTrue(LockShadeTouch.shouldStartHorizontalSwitch(-60f, 10f, slop, false, false));
        assertFalse(LockShadeTouch.shouldStartHorizontalSwitch(60f, 10f, slop, false, false));
        // Diagonal vertical swipe must not trigger CC switch
        assertFalse(LockShadeTouch.shouldStartHorizontalSwitch(-60f, 58f, slop, false, false));
        // Portrait RTL: swipe right triggers CC switch
        assertTrue(LockShadeTouch.shouldStartHorizontalSwitch(60f, 10f, slop, true, false));
        assertFalse(LockShadeTouch.shouldStartHorizontalSwitch(-60f, 10f, slop, true, false));
        // Landscape disables horizontal CC switch
        assertFalse(LockShadeTouch.shouldStartHorizontalSwitch(-80f, 0f, slop, false, true));
    }

    @Test
    public void verticalDismissStartsInEmptySpaceAndYieldsInsideDrawnRows() {
        float slop = 24f;
        // Small upward jitter under 1x slop must not start dismiss.
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(5f, -20f, slop, false, true));
        // Outside drawn rows: upward swipe past 1x slop drags the whole LockShade up regardless of scroll bottom.
        assertTrue(LockShadeTouch.shouldStartVerticalDismiss(5f, -30f, slop, false, true));
        assertTrue(LockShadeTouch.shouldStartVerticalDismiss(5f, -30f, slop, false, false));
        // Inside drawn notification/media rows: never hijack notification expand/scroll into dismiss.
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(5f, -70f, slop, true, false));
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(5f, -70f, slop, true, true));
        // Diagonal horizontal swipe or downward pull does not dismiss.
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(40f, -30f, slop, false, true));
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(5f, 70f, slop, false, true));
    }

    @Test
    public void controlCenterSwitchCommitsByDistanceOrFlingVelocity() {
        assertTrue(LockShadeTouch.shouldCompleteCcSwitch(320f, 1200, -100f, false));
        assertFalse(LockShadeTouch.shouldCompleteCcSwitch(120f, 1200, -200f, false));
        assertTrue(LockShadeTouch.shouldCompleteCcSwitch(120f, 1200, -900f, false));
        assertTrue(LockShadeTouch.shouldCompleteCcSwitch(120f, 1200, 900f, true));
        assertFalse(LockShadeTouch.shouldCompleteCcSwitch(120f, 1200, -900f, true));
    }

    @Test
    public void hitTestRectAndSysUiFlagBitAreExact() {
        assertTrue(LockShadeTouch.isPointInsideRect(100f, 200f, 105, 205, 300, 400, 8f));
        assertFalse(LockShadeTouch.isPointInsideRect(80f, 200f, 105, 205, 300, 400, 8f));
        assertEquals(2305843009213693952L, LockShadeController.SYSUI_FLAG_LOCK_SHADE);
    }

    @Test
    public void boundedShortcutHitRejectsFullScreenContainers() {
        int screenH = 2640;
        // Full-screen match_parent KeyguardBottomAreaView or nested FrameLayout must never capture touches.
        assertFalse(LockShadeTouch.isBoundedShortcutHit(540f, 900f, 0, 0, 1200, screenH, 18f, screenH));
        // Tall upper wrapper (>45% container height) must also be ignored.
        assertFalse(LockShadeTouch.isBoundedShortcutHit(540f, 600f, 0, 0, 1200, 1400, 18f, screenH));
        // Genuine bottom corner shortcut button still captures within bounds.
        assertTrue(LockShadeTouch.isBoundedShortcutHit(1080f, 2450f, 1020, 2380, 1140, 2500, 18f, screenH));
        assertFalse(LockShadeTouch.isBoundedShortcutHit(540f, 900f, 1020, 2380, 1140, 2500, 18f, screenH));
    }

    @Test
    public void armedAndTouchableReleaseWithRealTargetAreConsistent() {
        assertTrue(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.ARMED, 0f, 0f));
        assertTrue(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_CLOSE, 0.10f, 0f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_OPEN, 0.10f, 1f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.OPEN, 1.0f, 1.0f));
    }

    @Test
    public void nsslOwnedGestureBlocksDismissHijack() {
        assertFalse(LockShadeTouch.shouldHijackNsslForDismiss(true));
        assertTrue(LockShadeTouch.shouldHijackNsslForDismiss(false));
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(0f, -600f, 24f, true, true));
        assertFalse(LockShadeTouch.shouldStartVerticalDismiss(0f, -600f, 24f, true, false));
    }

    @Test
    public void dismissProgressStartsAnchoredWithoutSuddenJump() {
        assertEquals(1.0f, LockShadeTouch.computeDismissProgress(1400f, 1400f, 1000f), 0.0001f);
        assertEquals(0.5f, LockShadeTouch.computeDismissProgress(900f, 1400f, 1000f), 0.0001f);
        assertEquals(0.0f, LockShadeTouch.computeDismissProgress(100f, 1400f, 1000f), 0.0001f);
        assertEquals(1.0f, LockShadeTouch.computeDismissProgress(1600f, 1400f, 1000f), 0.0001f);
        assertEquals(1.0f, LockShadeTouch.computeDismissProgress(500f, 1400f, 0f), 0.0001f);
    }

    @Test
    public void nativeSwitchDownAllowsEmptySpaceAndMidSwitchCatchAndBlocksControls() {
        // Empty space allows switch capture when idle
        assertTrue(LockShadeTouch.shouldAllowNativeSwitchDown(false, false, false, false));
        // Drawn notification rows yield to card swipes/scrolls when idle, but catch mid-flight switches
        assertFalse(LockShadeTouch.shouldAllowNativeSwitchDown(false, false, true, false));
        assertTrue(LockShadeTouch.shouldAllowNativeSwitchDown(false, false, true, true));
        // Bottom bar and shortcuts never start or steal horizontal switches
        assertFalse(LockShadeTouch.shouldAllowNativeSwitchDown(true, false, false, false));
        assertFalse(LockShadeTouch.shouldAllowNativeSwitchDown(true, false, false, true));
        assertFalse(LockShadeTouch.shouldAllowNativeSwitchDown(false, true, false, false));
        assertFalse(LockShadeTouch.shouldAllowNativeSwitchDown(false, true, false, true));
    }

    @Test
    public void stackBandCoversInterRowGapsAnd12DpTopMargin() {
        float left = 48f;
        float top = 960f;
        float right = 1152f;
        float bottom = 1860f;
        float margin = 36f; // ~12dp at 3x density

        // Inter-row gap inside [top, bottom] is owned by NSSL rather than blank dismiss space.
        assertTrue(LockShadeTouch.isPointInStackBand(600f, 1320f, left, top, right, bottom, margin));
        // Point just above first visible row (within 12dp) stays in NSSL stack band.
        assertTrue(LockShadeTouch.isPointInStackBand(600f, 930f, left, top, right, bottom, margin));
        // Strictly above (top - 12dp) belongs to blank lockscreen dismiss / cover toggle / CC switch.
        assertFalse(LockShadeTouch.isPointInStackBand(600f, 900f, left, top, right, bottom, margin));
        // Horizontally outside or invalid bounds never capture.
        assertFalse(LockShadeTouch.isPointInStackBand(20f, 1320f, left, top, right, bottom, margin));
        assertFalse(LockShadeTouch.isPointInStackBand(600f, 1320f, right, top, left, bottom, margin));
    }

    @Test
    public void numStateUnfoldBandAndCommitMatchOemThresholds() {
        int sw = 1200;
        int sh = 2670;
        int affW = 168;
        // Exact 1.5x x 2.0x expanded touchableRegion around centered "x条通知" [500, 2360, 700, 2420]
        int regL = 450;
        int regT = 2330;
        int regR = 750;
        int regB = 2450;

        // Inside expanded hot zone around "x条通知" is captured.
        assertTrue(LockShadeTouch.isInNumStateUnfoldBand(
                600f, 2390f, sw, sh, affW, regL, regT, regR, regB));
        assertTrue(LockShadeTouch.isInNumStateUnfoldBand(
                460f, 2335f, sw, sh, affW, regL, regT, regR, regB));
        // Outside hot zone in empty space above/beside must pass through for blank-area dismiss / CC switch.
        assertFalse(LockShadeTouch.isInNumStateUnfoldBand(
                600f, 2100f, sw, sh, affW, regL, regT, regR, regB));
        assertFalse(LockShadeTouch.isInNumStateUnfoldBand(
                260f, 2390f, sw, sh, affW, regL, regT, regR, regB));
        // Inside side shortcut affordance margins is rejected even if region overlapped.
        assertFalse(LockShadeTouch.isInNumStateUnfoldBand(
                100f, 2390f, sw, sh, affW, 50, regT, regR, regB));
        // Empty region rejects all touches.
        assertFalse(LockShadeTouch.isInNumStateUnfoldBand(
                600f, 2390f, sw, sh, affW, 0, 0, 0, 0));

        // Upward drag distance (>= 300px) or upward fling velocity (<= -1000px/s) commits unfold.
        assertTrue(LockShadeTouch.shouldCommitNumStateUnfold(
                -LockShadeTouch.NUM_STATE_SWIPE_DISTANCE_PX, -100f,
                LockShadeTouch.NUM_STATE_SWIPE_DISTANCE_PX, LockShadeTouch.NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC));
        assertTrue(LockShadeTouch.shouldCommitNumStateUnfold(
                -40f, -LockShadeTouch.NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC,
                LockShadeTouch.NUM_STATE_SWIPE_DISTANCE_PX, LockShadeTouch.NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC));
        assertFalse(LockShadeTouch.shouldCommitNumStateUnfold(
                -220f, -400f,
                LockShadeTouch.NUM_STATE_SWIPE_DISTANCE_PX, LockShadeTouch.NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC));
        assertFalse(LockShadeTouch.shouldCommitNumStateUnfold(
                40f, 200f,
                LockShadeTouch.NUM_STATE_SWIPE_DISTANCE_PX, LockShadeTouch.NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC));
    }

    @Test
    public void aboveIslandPullZoneAndPortraitOemRectPreferenceWork() {
        int colL = 48;
        int colR = 1152;
        int islandTop = 2300;
        float band = 510f; // 170dp @ 3x
        int screenH = 2670;

        // Inside the band strictly above the visible super island captures.
        assertTrue(LockShadeTouch.isPointInAboveIslandPullZone(600f, 2050f, colL, colR, islandTop, band, screenH));
        assertTrue(LockShadeTouch.isPointInAboveIslandPullZone(600f, 1790f, colL, colR, islandTop, band, screenH));
        // On or below islandTop belongs to the pill itself, never the pull-up band.
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(600f, 2300f, colL, colR, islandTop, band, screenH));
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(600f, 2380f, colL, colR, islandTop, band, screenH));
        // Above band/screen top cap yields to clock/dismiss/unlock.
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(600f, 700f, colL, colR, islandTop, band, screenH));
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(600f, 1789f, colL, colR, islandTop, band, screenH));
        // Horizontally outside column or missing island (islandTop <= 0) never captures.
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(20f, 2050f, colL, colR, islandTop, band, screenH));
        assertFalse(LockShadeTouch.isPointInAboveIslandPullZone(600f, 2050f, colL, colR, 0, band, screenH));

        // Portrait num-state region prefers live OEM rect when available, otherwise falls back to mirror.
        int[] out = new int[4];
        assertTrue(LockShadeTouch.resolvePortraitNumUnfoldRect(
                true, 450, 2120, 750, 2240, 450, 2330, 750, 2450, out));
        assertEquals(2120, out[1]);
        assertEquals(2240, out[3]);

        assertTrue(LockShadeTouch.resolvePortraitNumUnfoldRect(
                false, 0, 0, 0, 0, 450, 2330, 750, 2450, out));
        assertEquals(2330, out[1]);
        assertEquals(2450, out[3]);

        assertFalse(LockShadeTouch.resolvePortraitNumUnfoldRect(
                false, 0, 0, 0, 0, 0, 0, 0, 0, out));
    }

    @Test
    public void longPressCancelOnMoveRespectsTouchSlop() {
        assertFalse(LockShadeTouch.shouldCancelLongPressOnMove(0f, 0f, 24f));
        assertFalse(LockShadeTouch.shouldCancelLongPressOnMove(24f, -24f, 24f));
        assertTrue(LockShadeTouch.shouldCancelLongPressOnMove(24.1f, 0f, 24f));
        assertTrue(LockShadeTouch.shouldCancelLongPressOnMove(0f, -25f, 24f));
        // Non-positive slop falls back to 24px.
        assertFalse(LockShadeTouch.shouldCancelLongPressOnMove(20f, 20f, 0f));
        assertTrue(LockShadeTouch.shouldCancelLongPressOnMove(25f, 0f, 0f));
    }
}
