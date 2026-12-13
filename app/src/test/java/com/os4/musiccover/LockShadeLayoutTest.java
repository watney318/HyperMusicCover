package com.os4.musiccover;

import com.os4.musiccover.shade.LockShadeLandscape;
import com.os4.musiccover.shade.LockShadeLandscape.ClockTransform;
import com.os4.musiccover.shade.LockShadeLandscape.Metrics;
import com.os4.musiccover.shade.LockShadeLayout;
import com.os4.musiccover.shade.LockShadeLayout.LandscapeColumns;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LockShadeLayoutTest {

    @Test
    public void adjustNotifY_lockHoldAlwaysWins() {
        float y = LockShadeLayout.adjustNotifY(900f, true, true, true, false, 620f);
        assertEquals(900f, y, 0.01f);

        float landscapeHeld = LockShadeLayout.adjustNotifY(900f, true, true, true, true, 620f);
        assertEquals(900f, landscapeHeld, 0.01f);
    }

    @Test
    public void adjustNotifY_inactiveLeavesSystemYUntouched() {
        assertEquals(1200f, LockShadeLayout.adjustNotifY(1200f, false, false, true, false, 600f), 0.01f);
        assertEquals(Float.MAX_VALUE, LockShadeLayout.adjustNotifY(Float.MAX_VALUE, false, false, true, true, 600f), 0.01f);
    }

    @Test
    public void adjustNotifY_landscapeUnobstructsClock() {
        float y = LockShadeLayout.adjustNotifY(720f, false, true, true, true, 620f);
        assertEquals(Float.MAX_VALUE, y, 0.01f);
    }

    @Test
    public void adjustNotifY_portraitNoSinkAnchorsBelowClockWithoutBreakingEmptyState() {
        // Sunken Y gets pulled up to clock-bottom anchor.
        assertEquals(620f, LockShadeLayout.adjustNotifY(1450f, false, true, true, false, 620f), 0.01f);
        // Tighter Y than anchor stays untouched.
        assertEquals(480f, LockShadeLayout.adjustNotifY(480f, false, true, true, false, 620f), 0.01f);
        // Empty lockscreen Float.MAX_VALUE stays unobstructed.
        assertEquals(Float.MAX_VALUE, LockShadeLayout.adjustNotifY(Float.MAX_VALUE, false, true, true, false, 620f), 0.01f);
        // Disabled no_sink passes requested Y through unchanged.
        assertEquals(1450f, LockShadeLayout.adjustNotifY(1450f, false, true, false, false, 620f), 0.01f);
    }

    @Test
    public void computeLandscapeColumns_ltrAndRtlRespectCutouts() {
        LandscapeColumns ltr = LockShadeLayout.computeLandscapeColumns(
                2400, 1080, 120, 48, 40, 64, 60, false);
        // Usable width = 2400 - 120 - 40 = 2240; minus 60 gutter -> 1090 per column.
        assertEquals(120, ltr.clockColumn.left);
        assertEquals(1090, ltr.clockColumn.width());
        assertEquals(120 + 1090 + 60, ltr.notifColumn.left);
        assertEquals(1090, ltr.notifColumn.width());
        assertEquals(48, ltr.clockColumn.top);
        assertEquals(1080 - 64, ltr.notifColumn.bottom);

        LandscapeColumns rtl = LockShadeLayout.computeLandscapeColumns(
                2400, 1080, 120, 48, 40, 64, 60, true);
        assertEquals(ltr.notifColumn.left, rtl.clockColumn.left);
        assertEquals(ltr.clockColumn.left, rtl.notifColumn.left);
    }

    @Test
    public void computeLandscapeColumns_clampsDegenerateSizesSafely() {
        LandscapeColumns zero = LockShadeLayout.computeLandscapeColumns(
                0, 0, 100, 100, 100, 100, 48, false);
        assertEquals(0, zero.clockColumn.width());
        assertEquals(0, zero.notifColumn.width());
        assertEquals(0, zero.clockColumn.height());
    }

    @Test
    public void bottomBarVisibilityAndHitTestGates() {
        assertFalse(LockShadeLayout.shouldShowClearAll(false, true, 1f, 3, true));
        assertFalse(LockShadeLayout.shouldShowClearAll(true, false, 1f, 3, true));
        assertFalse(LockShadeLayout.shouldShowClearAll(true, true, 0.2f, 3, true));
        assertFalse(LockShadeLayout.shouldShowClearAll(true, true, 1f, 0, true));
        assertFalse(LockShadeLayout.shouldShowClearAll(true, true, 1f, 2, false));
        assertTrue(LockShadeLayout.shouldShowClearAll(true, true, 0.8f, 2, true));

        assertFalse(LockShadeLayout.shouldShowCountBar(true, 0.2f, true));
        assertFalse(LockShadeLayout.shouldShowCountBar(true, 1f, false));
        assertTrue(LockShadeLayout.shouldShowCountBar(true, 1f, true));

        assertTrue(LockShadeLayout.isPointInBottomControl(500f, 1950f, 400, 1900, 600, 2000));
        assertFalse(LockShadeLayout.isPointInBottomControl(399f, 1950f, 400, 1900, 600, 2000));
        assertFalse(LockShadeLayout.isPointInBottomControl(500f, 1950f, 0, 0, 0, 0));
    }

    @Test
    public void shouldMirrorZen_omitsZenWhenDateStatusActiveOrZeroWidth() {
        assertTrue(LockShadeLayout.shouldMirrorZen(false, 84, true));
        assertFalse(LockShadeLayout.shouldMirrorZen(true, 84, true));
        assertFalse(LockShadeLayout.shouldMirrorZen(false, 0, true));
        assertFalse(LockShadeLayout.shouldMirrorZen(false, 84, false));
    }

    @Test
    public void landscapeMetricsClockTransformAndScrollRangeMatchHyperLightMath() {
        Metrics ltr = LockShadeLandscape.computeMetrics(
                2400, 1080, 120, 48, 40, 64, 96, 3.0f, 0, 180, false);
        // usableW = 2400 - 120 - 40 = 2240; midX = 120 + 1120 = 1240
        assertEquals(1080, ltr.portraitWidth);
        assertEquals(2400, ltr.portraitHeight);
        assertEquals(1240, ltr.midX);
        assertEquals(120, ltr.clockLeft);
        assertEquals(1240, ltr.clockRight);
        assertEquals(1240, ltr.notifLeft);
        assertEquals(2360, ltr.notifRight);
        assertEquals(96, ltr.notifTop);
        // barReserve = 8*3 + max(40*3, 16*3 + 180) = 24 + 228 = 252
        assertEquals(252, ltr.barZoneHeight);
        assertEquals((1080 - 64) - 252, ltr.notifBottom);

        Metrics rtl = LockShadeLandscape.computeMetrics(
                2400, 1080, 120, 48, 40, 64, 96, 3.0f, 300, 180, true);
        assertEquals(ltr.notifLeft, rtl.clockLeft);
        assertEquals(ltr.notifRight, rtl.clockRight);
        assertEquals(ltr.clockLeft, rtl.notifLeft);
        assertEquals(ltr.clockRight, rtl.notifRight);
        assertEquals(300, rtl.barZoneHeight);

        Metrics zero = LockShadeLandscape.computeMetrics(
                0, 0, 100, 100, 100, 100, 0, 3.0f, 0, 0, false);
        assertEquals(0, zero.width);
        assertEquals(0, zero.height);

        // Clock ink bounds inside column keep 1.0 scale and center exact ink box in column center
        ClockTransform fit = LockShadeLandscape.computeClockTransform(
                100f, 200f, 500f, 400f,
                120, 48, 1240, 1016,
                40, 20);
        assertEquals(1.0f, fit.scale, 1e-4f);
        assertEquals(680f - (40f + 300f), fit.translationX, 1e-4f);
        assertEquals(532f - (20f + 300f), fit.translationY, 1e-4f);

        // Oversized ink scales down proportionally to fit column
        ClockTransform shrunk = LockShadeLandscape.computeClockTransform(
                0f, 0f, 2240f, 500f,
                120, 48, 1240, 1016,
                0, 0);
        assertEquals(1120f / 2240f, shrunk.scale, 1e-4f);

        // Scroll range formula: max(0, (contentH - topPad) - bottomPad - (stackingBottom - notifTop))
        assertEquals(420, LockShadeLandscape.computeLandscapeScrollRange(1500, 96f, 24, 1056f, 96f));
        assertEquals(0, LockShadeLandscape.computeLandscapeScrollRange(600, 96f, 24, 1056f, 96f));
    }

    @Test
    public void numStateTouchableBoundsAndFrictionMatchOemFormula() {
        int[] out = new int[4];
        // Text rect: [500, 2360, 700, 2420] => w=200, h=60 -> expand (-50, -30) => [450, 2330, 750, 2450] (1.5x x 2.0x)
        assertTrue(LockShadeLayout.computeNumStateTouchableBounds(
                500, 2360, 700, 2420, 1200, 168, true, out));
        assertEquals(450, out[0]);
        assertEquals(2330, out[1]);
        assertEquals(750, out[2]);
        assertEquals(2450, out[3]);

        // Clamps inside side affordances in portrait mode, but keeps full 1.5x width in landscape mode.
        assertTrue(LockShadeLayout.computeNumStateTouchableBounds(
                180, 2360, 420, 2420, 1200, 168, true, out));
        assertEquals(168, out[0]);
        assertTrue(LockShadeLayout.computeNumStateTouchableBounds(
                180, 2360, 420, 2420, 1200, 168, false, out));
        assertEquals(120, out[0]);

        // Degenerate rectangles are rejected safely.
        assertFalse(LockShadeLayout.computeNumStateTouchableBounds(
                500, 2360, 500, 2420, 1200, 168, true, out));
        assertFalse(LockShadeLayout.computeNumStateTouchableBounds(
                500, 2360, 700, 2420, 1200, 168, true, null));

        // Exact OEM cubic rubber-band curve: (t^3 / 3 - t^2 + t) * range
        assertEquals(0f, LockShadeLayout.computeNumStateDragFriction(-10f, 150f), 1e-4f);
        assertEquals(0f, LockShadeLayout.computeNumStateDragFriction(50f, 0f), 1e-4f);
        assertEquals(50f, LockShadeLayout.computeNumStateDragFriction(150f, 150f), 1e-4f);
        assertEquals(50f, LockShadeLayout.computeNumStateDragFriction(300f, 150f), 1e-4f);
        float half = LockShadeLayout.computeNumStateDragFriction(75f, 150f);
        assertTrue(half > 35f && half < 45f);

        // Normalized OEM swipe offset: 60px dragRange spans the full 300px threshold without capping at 60px.
        assertEquals(0f, LockShadeLayout.computeNumStateSwipeOffset(0f, 300f, 60f), 1e-4f);
        float at60 = LockShadeLayout.computeNumStateSwipeOffset(60f, 300f, 60f);
        float at150 = LockShadeLayout.computeNumStateSwipeOffset(150f, 300f, 60f);
        float at300 = LockShadeLayout.computeNumStateSwipeOffset(300f, 300f, 60f);
        assertTrue(at60 > 9f && at60 < 10.5f); // t=0.2 -> (0.008/3 - 0.04 + 0.2) * 60 ~= 9.76px
        assertTrue(at150 > at60 && at150 < at300);
        assertEquals(20f, at300, 1e-4f); // t=1.0 -> range / 3 = 20px
        assertEquals(20f, LockShadeLayout.computeNumStateSwipeOffset(450f, 300f, 60f), 1e-4f);

        // Release velocity clamp matches OEM (-vy).coerceIn(0f, 5000f).
        assertEquals(0f, LockShadeLayout.clampNumStateReleaseSpeed(300f), 1e-4f);
        assertEquals(0f, LockShadeLayout.clampNumStateReleaseSpeed(0f), 1e-4f);
        assertEquals(850f, LockShadeLayout.clampNumStateReleaseSpeed(-850f), 1e-4f);
        assertEquals(5000f, LockShadeLayout.clampNumStateReleaseSpeed(-9000f), 1e-4f);
        assertEquals(0f, LockShadeLayout.clampNumStateReleaseSpeed(Float.NaN), 1e-4f);

        // Mirrored count visibility gate: requires NUMBER state, text present, and not claimed by islands.
        assertTrue(LockShadeLayout.shouldShowMirroredCount(true, false, true));
        assertFalse(LockShadeLayout.shouldShowMirroredCount(false, false, true));
        assertFalse(LockShadeLayout.shouldShowMirroredCount(true, true, true));
        assertFalse(LockShadeLayout.shouldShowMirroredCount(true, false, false));
    }

    @Test
    public void resolveEffectiveNumStateCount_prefersLiveUnlockedCountAndClampsSafely() {
        // Unlocked LockShade: OEM hard-zeros count and visibility, live NSSL count drives display.
        assertEquals(17, LockShadeLayout.resolveEffectiveNumStateCount(17, 0, false));
        // Stale OEM count left over while unlocked with zero live notifications must stay hidden.
        assertEquals(0, LockShadeLayout.resolveEffectiveNumStateCount(0, 17, false));
        // Real keyguard or fallback: visible positive OEM count is honored when live count is 0.
        assertEquals(5, LockShadeLayout.resolveEffectiveNumStateCount(0, 5, true));
        // Zero and negative inputs clamp safely to 0.
        assertEquals(0, LockShadeLayout.resolveEffectiveNumStateCount(0, 0, false));
        assertEquals(0, LockShadeLayout.resolveEffectiveNumStateCount(-3, -1, true));
    }

    @Test
    public void portraitBottomBarMarginFollowsLowFodOemLift() {
        int safe = 150;
        int rootH = 2670;
        // Normal lifted OEM margin (including past rootH / 3 and even with clear-all visible) is honored.
        assertEquals(420, LockShadeLayout.computePortraitBottomBarMargin(safe, rootH, true, 420));
        assertEquals(950, LockShadeLayout.computePortraitBottomBarMargin(safe, rootH, true, 950));
        // Missing OEM view or out-of-range margins fall back cleanly to bottomSafe.
        assertEquals(safe, LockShadeLayout.computePortraitBottomBarMargin(safe, rootH, false, 420));
        assertEquals(safe, LockShadeLayout.computePortraitBottomBarMargin(safe, rootH, true, 40));
        assertEquals(safe, LockShadeLayout.computePortraitBottomBarMargin(safe, rootH, true, 2000));
    }
}
