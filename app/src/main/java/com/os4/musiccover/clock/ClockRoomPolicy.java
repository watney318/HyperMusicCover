package com.os4.musiccover.clock;

/** Unknown stack geometry is NaN; a measured stack with no visible rows is unbounded. */
public final class ClockRoomPolicy {
    private ClockRoomPolicy() {}

    /**
     * Converts on-screen stack Y back to unshifted root-local Y while built-in LockShade
     * translates {@code keyguardRootView} vertically during pull/dismiss/settle.
     */
    public static float unshiftedStackY(
            float screenY, boolean builtInLockShadeActive, float rootTranslationY) {
        if (!builtInLockShadeActive || !Float.isFinite(rootTranslationY)) return screenY;
        return screenY - rootTranslationY;
    }

    public static float contentTop(float stackY, float visibleTop) {
        return Float.isInfinite(visibleTop) ? Float.MAX_VALUE : stackY + visibleTop;
    }

    public static float resolve(float requested, float contentTop, float unobstructedY) {
        if (!Float.isFinite(requested) || requested >= Float.MAX_VALUE / 2f) return requested;
        if (Float.isNaN(contentTop)) return requested;
        float available = contentTop == Float.MAX_VALUE ? unobstructedY : contentTop;
        return Float.isFinite(available) ? Math.max(requested, available) : requested;
    }
}
