package com.os4.musiccover;

import com.os4.musiccover.shade.LockShadeLayout;
import com.os4.musiccover.shade.LockShadeNoSink;
import com.os4.musiccover.shade.LockShadeState;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LockShadeLayoutTest {

    @Test
    public void noSink_computeFlatListTargetY_expandsBottomUpAndCapsAtMinClock() {
        // Few notifications: sits flat from bottom up (2200 - 100 - 600 = 1500 > minClock 620).
        assertEquals(1500f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 100f, 600f, 620f, 1500f, false, 0f), 0.01f);
        // Many notifications: clamps at keyguardClockMinHeight (620) before clock scrolls up.
        assertEquals(620f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 100f, 2000f, 620f, 1000f, false, 0f), 0.01f);
        // Empty stack: returns bottom (2200 - 100 = 2100).
        assertEquals(2100f, LockShadeNoSink.computeFlatListTargetY(
                true, 2200f, 100f, 0f, 620f, 2100f, false, 0f), 0.01f);
    }

    @Test
    public void noSink_computeFlatListTargetY_preservesDeepScrollOnHandsUpOnly() {
        // User scrolled deeper into list (300 < minClock 620): HANDS_UP preserves 300.
        assertEquals(300f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 100f, 2000f, 620f, 300f, true, 0f), 0.01f);
        // User pulled down slightly (900 > minClock 620): HANDS_UP settles back to flat LIST at 620,
        // never collapsing into STACK/NUMBER.
        assertEquals(620f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 100f, 2000f, 620f, 900f, true, 0f), 0.01f);
        // Non-hands-up state transition resets to minClock rest position even if previously scrolled.
        assertEquals(620f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 100f, 2000f, 620f, 300f, false, 0f), 0.01f);
    }

    @Test
    public void noSink_shouldOverrideStackEvent_allowsNumberFoldAndBlocksStackPile() {
        // Explicit SHOW_NUMBER and HANDS_UP past the fold threshold must pass through natively.
        assertFalse(LockShadeNoSink.shouldOverrideStackEvent("SHOW_NUMBER", false));
        assertFalse(LockShadeNoSink.shouldOverrideStackEvent("SHOW_NUMBER", true));
        assertFalse(LockShadeNoSink.shouldOverrideStackEvent("HANDS_UP", true));
        // Non-folded HANDS_UP / SHOW_STACK / SHOW_LIST redirect to flat LIST.
        assertTrue(LockShadeNoSink.shouldOverrideStackEvent("HANDS_UP", false));
        assertTrue(LockShadeNoSink.shouldOverrideStackEvent("SHOW_STACK", false));
        assertTrue(LockShadeNoSink.shouldOverrideStackEvent("SHOW_LIST", false));
        assertTrue(LockShadeNoSink.shouldOverrideStackEvent("CLICK_SHOW_LIST", false));
    }

    @Test
    public void landscapeDualColumnIsDisabled() {
        assertFalse(LockShadeLayout.isLandscapeDualColumn());
    }

    @Test
    public void bottomBarVisibilityAndHitTestGates() {
        assertFalse(LockShadeLayout.shouldShowCountBar(true, 0.2f, true));
        assertFalse(LockShadeLayout.shouldShowCountBar(true, 1f, false));
        assertTrue(LockShadeLayout.shouldShowCountBar(true, 1f, true));

        assertTrue(LockShadeLayout.isPointInBottomControl(500f, 1950f, 400, 1900, 600, 2000));
        assertFalse(LockShadeLayout.isPointInBottomControl(399f, 1950f, 400, 1900, 600, 2000));
        assertFalse(LockShadeLayout.isPointInBottomControl(500f, 1950f, 0, 0, 0, 0));
    }

    @Test
    public void resolveEffectiveZenEnabled_rejectsFalsePositiveWhenOemChildAlwaysVisible() {
        // DND off on HyperOS: global zen_mode=0, OEM isZenModeEnabled=false, zen_view INVISIBLE/alpha=0.
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(Boolean.FALSE, Boolean.FALSE, false, 0f));
        // Even if OEM view state lags behind after turning DND off, global zen_mode=0 forces false.
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(Boolean.TRUE, Boolean.FALSE, true, 0.99f));
        // Normal HyperOS DND on: both OEM field and global setting agree.
        assertTrue(LockShadeLayout.resolveEffectiveZenEnabled(Boolean.TRUE, Boolean.TRUE, true, 0.99f));
        // Immediate flip on before post() reveals zen_view: OEM field is already true.
        assertTrue(LockShadeLayout.resolveEffectiveZenEnabled(Boolean.TRUE, Boolean.TRUE, false, 0f));
        // OEM field false overrides even when global setting is unreadable.
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(Boolean.FALSE, null, true, 0.99f));
        // Fallback ROM without isZenModeEnabled field: requires outer zen_view visible & opaque.
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(null, Boolean.TRUE, false, 0f));
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(null, Boolean.TRUE, true, 0f));
        assertTrue(LockShadeLayout.resolveEffectiveZenEnabled(null, Boolean.TRUE, true, 0.99f));
        assertTrue(LockShadeLayout.resolveEffectiveZenEnabled(null, null, true, 0.99f));
        assertFalse(LockShadeLayout.resolveEffectiveZenEnabled(null, null, false, 0f));
    }

    @Test
    public void shouldMirrorZen_requiresActualZenEnabledAndNotHandledByDateStatus() {
        // Real DND on + DateStatus not handling it + zen text visible -> mirror at bottom.
        assertTrue(LockShadeLayout.shouldMirrorZen(false, true, true));
        // DateStatus already draws DND next to clock date -> never duplicate at bottom.
        assertFalse(LockShadeLayout.shouldMirrorZen(true, true, true));
        // DND off -> never show even when DateStatus is inactive and child zen_text is VISIBLE.
        assertFalse(LockShadeLayout.shouldMirrorZen(false, false, true));
        // Missing/invisible zen text -> never show.
        assertFalse(LockShadeLayout.shouldMirrorZen(false, true, false));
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

    @Test
    public void bottomBarDirtyPollingSkipsTranslatingStatesAndTracksRootRelativeOffset() {
        assertTrue(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.OPEN, false));
        assertFalse(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.OPEN, true));
        assertFalse(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.PULLING, false));
        assertFalse(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.SETTLING_OPEN, false));
        assertFalse(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.DISMISSING, false));
        assertFalse(LockShadeLayout.shouldPollBottomBarDirty(
                com.os4.musiccover.shade.LockShadeState.SETTLING_CLOSE, false));

        // Root translating vertically by -500px shifts both rootTop and oemTop equally, keeping relative offset constant.
        int restMargin = LockShadeLayout.computeRelativeOemBottomOffset(0, 2670, 2200, 60);
        int translatedMargin = LockShadeLayout.computeRelativeOemBottomOffset(-500, 2670, 1700, 60);
        assertEquals(410, restMargin);
        assertEquals(restMargin, translatedMargin);
        assertEquals(Integer.MIN_VALUE, LockShadeLayout.computeRelativeOemBottomOffset(0, 0, 2200, 60));
        assertEquals(Integer.MIN_VALUE, LockShadeLayout.computeRelativeOemBottomOffset(0, 2670, 2200, 0));
    }

    @Test
    public void noSink_compensatesSuppressedMediaHeaderForSuperIsland() {
        // Only treat MiuiMediaHeaderView as suppressed when flat-list is active, view is not VISIBLE, and island hides it.
        assertTrue(LockShadeNoSink.isSuppressedMediaHeaderState(true, true, android.view.View.INVISIBLE, true));
        assertTrue(LockShadeNoSink.isSuppressedMediaHeaderState(true, true, android.view.View.GONE, true));
        assertFalse(LockShadeNoSink.isSuppressedMediaHeaderState(true, true, android.view.View.VISIBLE, true));
        assertFalse(LockShadeNoSink.isSuppressedMediaHeaderState(true, true, android.view.View.INVISIBLE, false));
        assertFalse(LockShadeNoSink.isSuppressedMediaHeaderState(false, true, android.view.View.INVISIBLE, true));
        assertFalse(LockShadeNoSink.isSuppressedMediaHeaderState(true, false, android.view.View.INVISIBLE, true));

        // Few visible normal notifs (400px) + suppressed media header (438px) => notifsHeight=838px.
        // First visible row sits at 2200 - 400 = 1800; child 0 (invisible header) sits at 1800 - 438 = 1362.
        assertEquals(1362f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 0f, 838f, 600f, 1362f, false, 438f), 0.01f);

        // Many visible normal notifs (1800px) + suppressed media header (438px) => notifsHeight=2238px.
        // First visible row caps at minClock (600); child 0 (invisible header) shifts to 600 - 438 = 162.
        assertEquals(162f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 0f, 2238f, 600f, 500f, false, 438f), 0.01f);

        // Only suppressed media header present (0 visible normal notifs): sits at bottom - suppressed.
        assertEquals(1762f, LockShadeNoSink.computeFlatListTargetY(
                false, 2200f, 0f, 438f, 600f, 1762f, false, 438f), 0.01f);
    }

    @Test
    public void noSink_anchorsExpandedMediaCardAtPreviousVisualTopAndPushesRowsDown() {
        // Many notifs: pre-expand visual top was minClock (749). Expanding Super Island keeps top
        // at 749 (clock unchanged) instead of leaving card at 168 above the clock.
        assertEquals(749f, LockShadeNoSink.computeFlatListTargetY(
                false, 2257f, 18f, 2747f, 749f, 168f, false, 0f, 557f, 749f), 0.01f);

        // Few notifs (750px): pre-expand visual top was 1489. Expanding Super Island keeps card
        // at 1489 (clock unchanged) and pushes ordinary notifications downward.
        assertEquals(1489f, LockShadeNoSink.computeFlatListTargetY(
                false, 2257f, 18f, 1307f, 749f, 908f, false, 0f, 557f, 1489f), 0.01f);

        // Very short single notif (234px): pre-expand visual top was 2005, but bottom - focusH = 1682.
        // Clamp to 1682 so the expanded music card itself stays above the bottom edge (ownScrollY >= 0).
        assertEquals(1682f, LockShadeNoSink.computeFlatListTargetY(
                false, 2257f, 18f, 791f, 749f, 1424f, false, 0f, 557f, 2005f), 0.01f);

        // User scrolling deeper into the list while expanded is still preserved on HANDS_UP.
        assertEquals(1100f, LockShadeNoSink.computeFlatListTargetY(
                false, 2257f, 18f, 1307f, 749f, 1100f, true, 0f, 557f, 1489f), 0.01f);
    }
}
