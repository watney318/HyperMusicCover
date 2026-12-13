package com.os4.musiccover.island
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Keeps the pill inside the shortcut host even if an OEM layout moves a shortcut off centre. */
internal object MiniPlayerGeometry {
    /** The room between the pill and each shortcut disc at rest; closing it presses on a disc. */
    const val DISC_GAP_DP = 8f

    /** However close the buttons, the pill keeps this width and presses on the discs instead. */
    const val MIN_PILL_DP = 140f

    const val STACK_BACK_SCALE = 0.9f
    const val STACK_BACK_ALPHA = 0.7f
    const val STACK_EDGE_DP = 4f
    const val COMPAT_BOTTOM_RESERVE_MIN_DP = 48f
    const val COMPAT_BOTTOM_RESERVE_INSET_EXTRA_DP = 24f
    const val COMPAT_TOP_SLOP_DP = 10f
    const val COMPAT_SIDE_SLOP_DP = 6f
    const val BOTTOM_EDGE_STRIP_MIN_DP = 36f
    const val BOTTOM_EDGE_STRIP_INSET_EXTRA_DP = 12f

    /**
     * Desired height (in px) of the full-width bottom-edge swipe strip below a visible super
     * island: at least 36dp and at least nav-bar inset + 12dp.
     */
    fun bottomEdgeStripReservePx(navBottomInsetPx: Int, density: Float): Float =
        max(navBottomInsetPx.coerceAtLeast(0) + BOTTOM_EDGE_STRIP_INSET_EXTRA_DP * density,
            BOTTOM_EDGE_STRIP_MIN_DP * density)

    /**
     * Top Y (screen px) of the bottom-edge swipe strip when a super island is visible.
     * Clamped at or below [visualBottomOnScreen] so tapping any pixel of the island or its side
     * shortcut discs always hits them; only empty touch slop below their visual bottom is yielded.
     * Returns [Float.POSITIVE_INFINITY] when there is no room below [visualBottomOnScreen].
     */
    fun bottomEdgeStripTopOnScreen(
        visualBottomOnScreen: Float,
        hostBottomOnScreen: Float,
        navBottomInsetPx: Int,
        density: Float,
    ): Float {
        if (hostBottomOnScreen <= visualBottomOnScreen) return Float.POSITIVE_INFINITY
        val desiredTop = hostBottomOnScreen - bottomEdgeStripReservePx(navBottomInsetPx, density)
        return max(desiredTop, visualBottomOnScreen)
    }

    /**
     * Bottom screen band reserved for swiping up to dismiss HyperLight's unlocked notification
     * centre (in px): at least 48dp and at least nav-bar inset + 24dp.
     */
    fun compatBottomReservePx(navBottomInsetPx: Int, density: Float): Float =
        max(navBottomInsetPx.coerceAtLeast(0) + COMPAT_BOTTOM_RESERVE_INSET_EXTRA_DP * density,
            COMPAT_BOTTOM_RESERVE_MIN_DP * density)

    /**
     * Tightened touch rectangle `[left, top, right, bottom]` (screen px) for the super-island pill
     * in HyperLight's unlocked notification centre (Option B: visual position unchanged).
     * Never extends below the pill or into the bottom dismiss reserve (while keeping at least the
     * upper 55% of the pill reachable even on very low layouts).
     */
    fun compatPillTouchRect(
        pillLeft: Float,
        pillTop: Float,
        pillWidth: Float,
        pillHeight: Float,
        hostBottomOnScreen: Float,
        navBottomInsetPx: Int,
        density: Float,
    ): FloatArray {
        val dismissTop = hostBottomOnScreen - compatBottomReservePx(navBottomInsetPx, density)
        val minReachableBottom = pillTop + pillHeight * 0.55f
        val foot = min(pillTop + pillHeight, max(dismissTop, minReachableBottom))
        val top = pillTop - COMPAT_TOP_SLOP_DP * density
        val left = pillLeft - COMPAT_SIDE_SLOP_DP * density
        val right = pillLeft + pillWidth + COMPAT_SIDE_SLOP_DP * density
        return floatArrayOf(left, top, right, foot)
    }

    fun stackBackSizePx(frontPx: Int): Int =
        (frontPx * STACK_BACK_SCALE).roundToInt().coerceAtLeast(1)

    /** Keep the rear card's lower edge [edgePx] below the front card's lower edge. */
    fun stackBackCenterYPx(frontCenterY: Float, frontHeightPx: Int, edgePx: Int): Float =
        frontCenterY + (frontHeightPx - stackBackSizePx(frontHeightPx)) / 2f + edgePx

    fun heightDp(radiusDp: Float): Float = (radiusDp.coerceIn(10f, 60f) * 2f).coerceAtLeast(48f)

    fun widthPx(requestedPx: Int, hostWidth: Int, centerX: Float, marginPx: Int): Int {
        if (hostWidth <= 0) return 0
        val margin = marginPx.coerceIn(0, (hostWidth - 1) / 2)
        val center = centerX.coerceIn(margin.toFloat(), (hostWidth - margin).toFloat())
        val symmetricRoom = (2f * min(center, hostWidth - center) - margin).toInt()
        return min(requestedPx, min(hostWidth - 2 * margin, symmetricRoom)).coerceAtLeast(1)
    }

    /**
     * The widest the pill can be and still clear both shortcut discs by [gapPx]: each disc is
     * a circle of [discPx] on its button's centre; a button that is not there takes nothing.
     * Never below [minPx] - past that the discs are simply pressed on from the start.
     */
    fun clearOfDiscsPx(widthPx: Int, centerX: Float, leftCx: Float?, rightCx: Float?,
                       discPx: Float, gapPx: Float, minPx: Int): Int {
        var half = widthPx / 2f
        if (leftCx != null) half = min(half, centerX - (leftCx + discPx / 2f) - gapPx)
        if (rightCx != null) half = min(half, (rightCx - discPx / 2f) - centerX - gapPx)
        return max(min(minPx, widthPx), (half * 2f).toInt()).coerceAtMost(widthPx)
    }

    /**
     * The pill's width with a small island of [islandPx] beside it, [gapPx] apart: the pair takes
     * the pill's own [widthPx] and gives the pill no less than [minPx] - but never reaches past
     * [roomPx], the most the row has between the two discs (clearOfDiscsPx with no minimum).
     * The first version let the minimum win, and the pair grew into the camera's disc: its
     * touch area took the small island's taps (filmed 2026-09-25). Only when even that room
     * is too small for a pill as wide as it is tall does the pair press on the discs.
     */
    fun pillBesideIslandPx(widthPx: Int, roomPx: Int, islandPx: Int, gapPx: Int, minPx: Int): Int {
        val wanted = max(minPx, widthPx - gapPx - islandPx)
        val fits = roomPx - gapPx - islandPx
        return max(min(wanted, fits), min(wanted, islandPx)).coerceAtLeast(1)
    }
}
