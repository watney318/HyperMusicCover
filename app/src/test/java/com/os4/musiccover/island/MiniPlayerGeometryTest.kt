package com.os4.musiccover.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerGeometryTest {
    @Test fun originalHeightSettingUsesDiameterWithMinimum() {
        assertEquals(72f, MiniPlayerGeometry.heightDp(36f))
        assertEquals(48f, MiniPlayerGeometry.heightDp(10f))
    }

    @Test fun widthFitsBetweenShortcutsAndHostEdges() {
        assertEquals(230, MiniPlayerGeometry.widthPx(230, 360, 180f, 12))
        val narrow = MiniPlayerGeometry.widthPx(230, 360, 50f, 12)
        assertTrue(narrow <= 88)
        assertTrue(narrow > 0)
    }

    @Test fun pillClearsBothDiscsByTheGap() {
        // Buttons at 57 and 343 on a 400 wide row, discs 72 across, 8 of gap: 99 each side.
        assertEquals(198, MiniPlayerGeometry.clearOfDiscsPx(240, 200f, 57f, 343f, 72f, 8f, 140))
        // Already narrower: untouched.
        assertEquals(160, MiniPlayerGeometry.clearOfDiscsPx(160, 200f, 57f, 343f, 72f, 8f, 140))
        // No room at all: the floor, and the discs are pressed on from the start.
        assertEquals(140, MiniPlayerGeometry.clearOfDiscsPx(240, 200f, 150f, 250f, 72f, 8f, 140))
        // A missing button takes nothing.
        assertEquals(240, MiniPlayerGeometry.clearOfDiscsPx(240, 200f, null, null, 72f, 8f, 140))
    }

    @Test fun pillBesideAnIslandStaysClearOfTheDiscs() {
        // The device filmed: a 477 pill, 162 island, 24 gap, 420 floor, 664 of room - the floor
        // wins and the pair is 606 wide, inside the room.
        assertEquals(420, MiniPlayerGeometry.pillBesideIslandPx(477, 664, 162, 24, 420))
        // Room for less than the floor: the room wins, the pair ends at the room's edge.
        assertEquals(314, MiniPlayerGeometry.pillBesideIslandPx(477, 500, 162, 24, 420))
        // A wide pill gives the island its room out of its own width.
        assertEquals(514, MiniPlayerGeometry.pillBesideIslandPx(700, 900, 162, 24, 420))
        // No room at all: never narrower than a circle; the discs are pressed on instead.
        assertEquals(162, MiniPlayerGeometry.pillBesideIslandPx(477, 250, 162, 24, 420))
    }

    @Test fun stackedRearIsNinetyPercentAndExposesOnlyItsLowerRim() {
        assertEquals(198, MiniPlayerGeometry.stackBackSizePx(220))
        assertEquals(49, MiniPlayerGeometry.stackBackSizePx(54))
        val centerY = MiniPlayerGeometry.stackBackCenterYPx(100f, 54, 2)
        val backBottom = centerY + MiniPlayerGeometry.stackBackSizePx(54) / 2f
        assertEquals(129f, backBottom)
    }

    @Test fun compatBottomReserveTakesAtLeastFortyEightDpOrInsetPlusTwentyFourDp() {
        assertEquals(144f, MiniPlayerGeometry.compatBottomReservePx(0, 3f), 1e-4f)
        assertEquals(162f, MiniPlayerGeometry.compatBottomReservePx(90, 3f), 1e-4f)
    }

    @Test fun compatPillTouchRectYieldsBottomDismissBandAndTightensSlop() {
        val density = 3f
        val clipped = MiniPlayerGeometry.compatPillTouchRect(
            pillLeft = 200f,
            pillTop = 2160f,
            pillWidth = 400f,
            pillHeight = 140f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertEquals(182f, clipped[0], 1e-4f)
        assertEquals(2130f, clipped[1], 1e-4f)
        assertEquals(618f, clipped[2], 1e-4f)
        assertEquals(2256f, clipped[3], 1e-4f)

        val lifted = MiniPlayerGeometry.compatPillTouchRect(
            pillLeft = 200f,
            pillTop = 2000f,
            pillWidth = 400f,
            pillHeight = 140f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertEquals(2140f, lifted[3], 1e-4f)

        val ultraLow = MiniPlayerGeometry.compatPillTouchRect(
            pillLeft = 200f,
            pillTop = 2240f,
            pillWidth = 400f,
            pillHeight = 140f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertEquals(2317f, ultraLow[3], 1e-4f)
    }

    @Test fun bottomEdgeStripReserveUsesAtLeastThirtySixDpOrInsetPlusTwelveDp() {
        assertEquals(108f, MiniPlayerGeometry.bottomEdgeStripReservePx(0, 3f), 1e-4f)
        assertEquals(108f, MiniPlayerGeometry.bottomEdgeStripReservePx(72, 3f), 1e-4f)
        assertEquals(126f, MiniPlayerGeometry.bottomEdgeStripReservePx(90, 3f), 1e-4f)
    }

    @Test fun bottomEdgeStripNeverCutsIntoIslandVisualBottom() {
        val density = 3f
        // Blank space below island is 100px (< 108px desired reserve): flush with visual bottom (2300).
        val flush = MiniPlayerGeometry.bottomEdgeStripTopOnScreen(
            visualBottomOnScreen = 2300f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertEquals(2300f, flush, 1e-4f)

        // Lifted island with plenty of space below: capped at desired reserve (2400 - 108 = 2292).
        val lifted = MiniPlayerGeometry.bottomEdgeStripTopOnScreen(
            visualBottomOnScreen = 1950f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertEquals(2292f, lifted, 1e-4f)

        // Island reaches screen bottom: no strip at all, never cuts into island.
        val noRoom = MiniPlayerGeometry.bottomEdgeStripTopOnScreen(
            visualBottomOnScreen = 2400f,
            hostBottomOnScreen = 2400f,
            navBottomInsetPx = 72,
            density = density,
        )
        assertTrue(noRoom.isInfinite())
    }

}
