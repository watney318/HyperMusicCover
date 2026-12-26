package com.os4.musiccover.shade;

/**
 * Pure state machine constants, velocity estimation, and transition curves for the built-in LockShade.
 */
public final class LockShadeState {
    public static final int IDLE = 0;
    public static final int PULLING = 1;
    public static final int SETTLING_OPEN = 2;
    public static final int SETTLING_CLOSE = 3;
    public static final int OPEN = 4;
    public static final int DISMISSING = 5;
    public static final int ARMED = 6;

    /** Drag origin tags for projected release threshold selection (matching HyperLight 1.2.5). */
    public static final int ORIGIN_PULL = 0;
    public static final int ORIGIN_DISMISS = 1;
    public static final int ORIGIN_CATCH = 2;

    public static final float OPEN_THRESHOLD = 0.36f;
    public static final float DISMISS_OPEN_THRESHOLD = 0.68f;
    public static final float CATCH_OPEN_THRESHOLD = 0.50f;
    public static final float FLING_VELOCITY_THRESHOLD = 0.65f;
    public static final float RELEASE_PROJECTION_SEC = 0.14f;
    public static final float SETTLE_CLOSE_RELEASE_TOUCH_PROGRESS = 0.55f;
    /** Duration (seconds) for the glass curtain to fade out once the shade reaches OPEN. */
    public static final float OPEN_CURTAIN_FADE_OUT_SEC = 0.12f;
    /** Progress threshold below 1.0 where the glass curtain finishes snapping in during dismiss. */
    public static final float DISMISS_CURTAIN_FULL_PROGRESS = 0.94f;
    /** Progress threshold below 1.0 where wallpaper finishes fading out during upward dismiss. */
    public static final float DISMISS_WALLPAPER_FADE_END_PROGRESS = 0.75f;
    /** Travel span over which an interrupted/caught wallpaper fades back out when moving upward. */
    public static final float CATCH_WALLPAPER_FADE_SPAN = 0.25f;
    /** Max duration (seconds) for wallpaper fade-out during autonomous SETTLING_CLOSE. */
    public static final float SETTLE_CLOSE_WALLPAPER_MAX_SEC = 0.12f;
    /** Fraction of the close settle duration allocated to fading out the wallpaper. */
    public static final float SETTLE_CLOSE_WALLPAPER_DURATION_RATIO = 0.40f;
    /** Standard Android smallest-width threshold (dp) distinguishing tablet/unfolded layouts from phones. */
    public static final int TABLET_SMALLEST_WIDTH_DP = 600;

    private LockShadeState() {}

    /**
     * Parses {@code ro.build.characteristics} (comma-separated tokens) for the {@code tablet} trait.
     */
    public static boolean hasTabletCharacteristic(String characteristics) {
        if (characteristics == null || characteristics.isEmpty()) return false;
        String[] parts = characteristics.split(",");
        for (String part : parts) {
            if ("tablet".equalsIgnoreCase(part.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Distinguishes tablet / large-screen form factors (Xiaomi Pad or unfolded foldables with
     * {@code sw >= 600dp}) from phone screens.
     */
    public static boolean isTabletFormFactor(boolean systemTabletFlag, int smallestScreenWidthDp) {
        if (systemTabletFlag) return true;
        return smallestScreenWidthDp >= TABLET_SMALLEST_WIDTH_DP;
    }

    /**
     * Pure policy check: blocks built-in LockShade on phones in landscape orientation so the
     * native unlocked notification shade opens instead, while keeping a reserved config flag
     * ({@link LockShadeConfig#phoneLandscapeEnabled}) to re-enable it in the future.
     */
    public static boolean shouldBlockForPhoneLandscape(
            boolean phoneLandscapeEnabled, boolean isLandscape, boolean isTablet) {
        return !phoneLandscapeEnabled && isLandscape && !isTablet;
    }

    public static boolean isActive(int state) {
        return state != IDLE && state != ARMED;
    }

    public static boolean isOpenOrOpening(int state) {
        return state == PULLING || state == SETTLING_OPEN || state == OPEN;
    }

    /** True only while the main settle spring is driving the shade autonomously (never during drag). */
    public static boolean isSettling(int state) {
        return state == SETTLING_OPEN || state == SETTLING_CLOSE;
    }

    /**
     * Pure policy check: whether stock unlocked Notification Center expand/appear/stretch/blur
     * animators should be suppressed because built-in LockShade owns the unlocked shade.
     */
    public static boolean shouldSuppressStockPanelAnim(
            boolean restoringHost,
            boolean spoofingKeyguard,
            boolean realKeyguardLocked,
            boolean bouncerShown,
            boolean ccAppearing,
            boolean ccSwitching) {
        return !restoringHost
                && spoofingKeyguard
                && !realKeyguardLocked
                && !bouncerShown
                && (!ccAppearing || ccSwitching);
    }

    /**
     * Pure policy check: whether stock NSSL entry transitions (top-padding animation,
     * Folme scroll-to-default, num-state fade-in) should snap immediately instead of playing
     * while LockShade is sliding in or out. Once {@link #OPEN}, interactive user scrolling,
     * group expansion, swipe-dismiss, and tap-to-expand keep their native animations.
     */
    public static boolean shouldSuppressStockStackEntryAnim(
            int state,
            boolean spoofingKeyguard,
            boolean realKeyguardLocked,
            boolean bouncerShown) {
        if (!spoofingKeyguard || realKeyguardLocked || bouncerShown) return false;
        return state == PULLING || state == SETTLING_OPEN || state == SETTLING_CLOSE;
    }

    /**
     * Pure policy check: whether LockShade should auto-exit when Control Center begins appearing.
     * In top-right pull-down mode (lockscreen-like overlay), Control Center overlays above
     * LockShade without dismissing it, so swiping up to close Control Center returns to LockShade.
     */
    public static boolean shouldExitLockShadeOnControlCenter(
            boolean topRightCcPullMode, boolean ccSwitching, boolean ccAppearing) {
        if (topRightCcPullMode) return false;
        return !ccSwitching && ccAppearing;
    }

    /**
     * Pure policy check: whether {@code ShadeSwitchControllerImpl$notification$1#setTriggerAppeared}
     * should snap without Folme animation when LockShade updates switch state outside an active
     * horizontal Control Center switch.
     */
    public static boolean shouldSuppressSwitchTriggerAnim(
            boolean active, boolean ccSwitching, boolean nativeSwitchDragging) {
        return active && !ccSwitching && !nativeSwitchDragging;
    }

    /**
     * Pure policy check: heavy periodic PreDraw maintenance (scrim sweeps, OEM panel drift checks,
     * dismiss/num-state re-hiding, bottom-bar dirty polling) only needs to run once settled
     * {@link #OPEN}, keeping 120Hz pull/settle/dismiss frames free of reflection spikes.
     */
    public static boolean shouldRunHeavyPreDrawMaintenance(int state) {
        return state == OPEN;
    }

    /**
     * Classifies movement from an {@link #ARMED} top-edge touch:
     * {@code 1} to begin LockShade pull-down, {@code -1} to cancel back to {@link #IDLE},
     * or {@code 0} to keep waiting inside touch slop.
     */
    public static int evaluateArmedMove(float dx, float dy, float touchSlopPx) {
        float slop = Math.max(1f, touchSlopPx);
        if (dy > slop && Math.abs(dx) <= dy) {
            return 1;
        }
        if (dy < -slop || (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.15f)) {
            return -1;
        }
        return 0;
    }

    /**
     * Decides whether a top-edge {@code ACTION_DOWN} belongs to the LockShade pull-down zone.
     * Mirrors HyperOS split-shade convention: left half in LTR (right half in RTL) opens
     * notifications; the opposite half belongs to Control Center. Pinned heads-ups always win.
     */
    public static boolean shouldCaptureStatusBarDown(
            float rawX,
            int screenWidthPx,
            int safeLeftPx,
            int safeRightPx,
            boolean isRtl,
            boolean hasHeadsUpPinned
    ) {
        return shouldCaptureStatusBarDown(
                rawX, screenWidthPx, safeLeftPx, safeRightPx, isRtl, hasHeadsUpPinned, true);
    }

    /** Overload allowing full-width capture when split Control Center is disabled by OEM settings. */
    public static boolean shouldCaptureStatusBarDown(
            float rawX,
            int screenWidthPx,
            int safeLeftPx,
            int safeRightPx,
            boolean isRtl,
            boolean hasHeadsUpPinned,
            boolean splitControlCenter
    ) {
        if (hasHeadsUpPinned || screenWidthPx <= 0) return false;
        if (rawX < safeLeftPx || rawX > (screenWidthPx - safeRightPx)) return false;
        if (!splitControlCenter) return true;
        float mid = screenWidthPx * 0.5f;
        return isRtl ? rawX >= mid : rawX < mid;
    }

    /**
     * Picks the settle target ({@code 1f} for open, {@code 0f} for close) after finger release
     * using HyperLight 1.2.5's 140ms projected position + origin-aware thresholds.
     *
     * @param progress     current normalized progress {@code [0, 1]}
     * @param velocityNorm downward-positive velocity normalized by full travel height / s
     * @param origin       {@link #ORIGIN_PULL}, {@link #ORIGIN_DISMISS}, or {@link #ORIGIN_CATCH}
     * @param committed    {@code true} on {@code ACTION_UP}, {@code false} on {@code ACTION_CANCEL}
     */
    public static float decideReleaseTargetProjected(
            float progress, float velocityNorm, int origin, boolean committed) {
        float vel = (committed && Float.isFinite(velocityNorm)) ? velocityNorm : 0f;
        if (committed) {
            if (vel >= FLING_VELOCITY_THRESHOLD) return 1f;
            if (vel <= -FLING_VELOCITY_THRESHOLD) return 0f;
        }
        float projected = clamp01(progress) + vel * RELEASE_PROJECTION_SEC;
        float threshold = origin == ORIGIN_DISMISS
                ? DISMISS_OPEN_THRESHOLD
                : (origin == ORIGIN_CATCH ? CATCH_OPEN_THRESHOLD : OPEN_THRESHOLD);
        return projected >= threshold ? 1f : 0f;
    }

    /**
     * Picks the settle target ({@code 1f} for open, {@code 0f} for close) after finger release.
     *
     * @param progress     current normalized progress {@code [0, 1]}
     * @param velocityNorm downward-positive velocity normalized by pull travel distance / s
     */
    public static float decideReleaseTarget(float progress, float velocityNorm) {
        return decideReleaseTarget(progress, velocityNorm, OPEN_THRESHOLD);
    }

    /**
     * Picks the settle target ({@code 1f} for open, {@code 0f} for close) with a caller-selected
     * position threshold ({@link #OPEN_THRESHOLD} for pulls, {@link #DISMISS_OPEN_THRESHOLD} for
     * upward dismiss from {@link #OPEN}, {@link #CATCH_OPEN_THRESHOLD} for mid-flight catches).
     */
    public static float decideReleaseTarget(
            float progress, float velocityNorm, float openThreshold) {
        if (Float.isFinite(velocityNorm)) {
            if (velocityNorm >= FLING_VELOCITY_THRESHOLD) return 1f;
            if (velocityNorm <= -FLING_VELOCITY_THRESHOLD) return 0f;
        }
        return progress >= openThreshold ? 1f : 0f;
    }

    /**
     * Maps pointer movement from an arbitrary caught mid-flight {@code anchorProgress} with zero jump
     * at the catch point ({@code currentY == anchorY -> anchorProgress}).
     */
    public static float computeAnchoredProgress(
            float anchorProgress, float currentY, float anchorY, float travelPx) {
        if (!Float.isFinite(travelPx) || travelPx <= 1f) return clamp01(anchorProgress);
        return clamp01(anchorProgress + ((currentY - anchorY) / travelPx));
    }

    /**
     * Evaluates a quick tap-flick while settling: reverses the active settle target if
     * flung in the opposite direction, or returns {@link Float#NaN} to keep the current target.
     */
    public static float evaluateSettlingUpReverse(float currentTarget, float velocityNorm) {
        if (!Float.isFinite(velocityNorm)) return Float.NaN;
        if (currentTarget >= 0.5f && velocityNorm <= -FLING_VELOCITY_THRESHOLD) {
            return 0f;
        }
        if (currentTarget < 0.5f && velocityNorm >= FLING_VELOCITY_THRESHOLD) {
            return 1f;
        }
        return Float.NaN;
    }

    /** Legacy EMA vertical velocity filter in px/ms ({@code 0.7 * inst + 0.3 * prev}). */
    public static float updateEmaVelocity(float prevPxPerMs, float dyPx, long dtMs) {
        if (dtMs <= 0L) return Float.isFinite(prevPxPerMs) ? prevPxPerMs : 0f;
        float prev = Float.isFinite(prevPxPerMs) ? prevPxPerMs : 0f;
        float inst = dyPx / (float) dtMs;
        float blended = (inst * 0.7f) + (prev * 0.3f);
        return Float.isFinite(blended) ? blended : 0f;
    }

    /** Normalizes EMA px/ms velocity to normalized travel units/sec, clamped to {@code [-11, 11]}. */
    public static float normalizeEmaVelocity(float velPxPerMs, float travelPx) {
        if (!Float.isFinite(velPxPerMs) || !Float.isFinite(travelPx) || travelPx <= 1f) return 0f;
        float norm = (velPxPerMs * 1000f) / travelPx;
        if (norm > 11f) return 11f;
        if (norm < -11f) return -11f;
        return norm;
    }

    /**
     * 8-sample ring-buffer time-weighted linear least-squares velocity estimator matching
     * HyperLight 1.2.5 ({@code gx0.S / gx0.u / gx0.Y}).
     *
     * <p>Ingests historical MotionEvent points, rejects stale tails ({@code > 100ms}), drops
     * stationary finger-lift jitter ({@code dt < 4ms && |dy| < 0.5px}), and weights samples
     * inside an {@code 85ms} window by {@code 1 + 2 * max(0, 1 - age / 85)}.
     */
    public static final class VelocityEstimator {
        private static final int CAPACITY = 8;
        private static final long WINDOW_MS = 85L;
        private static final long STALE_MS = 100L;
        private static final float MAX_NORM_VEL = 11.0f;

        private final long[] times = new long[CAPACITY];
        private final float[] ys = new float[CAPACITY];
        private int head;
        private int count;

        public void clear() {
            head = 0;
            count = 0;
        }

        public void reset(float y, long timeMs) {
            head = 0;
            count = 0;
            addSample(y, timeMs);
        }

        public void addSample(float y, long timeMs) {
            if (!Float.isFinite(y)) return;
            if (count > 0) {
                int lastIdx = (head + count - 1) % CAPACITY;
                long lastTime = times[lastIdx];
                if (timeMs == lastTime) {
                    ys[lastIdx] = y;
                    return;
                }
                if (timeMs < lastTime) {
                    head = 0;
                    count = 0;
                }
            }
            int idx;
            if (count < CAPACITY) {
                idx = (head + count) % CAPACITY;
                count++;
            } else {
                idx = head;
                head = (head + 1) % CAPACITY;
            }
            times[idx] = timeMs;
            ys[idx] = y;
        }

        /** Computes vertical velocity in px/ms at {@code nowMs}. */
        public float computeVelocityPxPerMs(long nowMs) {
            if (count < 2) return 0f;
            int lastOffset = count - 1;
            int lastIdx = (head + lastOffset) % CAPACITY;
            long latestTime = times[lastIdx];
            if (nowMs - latestTime > STALE_MS) {
                return 0f;
            }
            // Drop stationary finger-lift jitter right before ACTION_UP.
            if (count >= 3) {
                int prevOffset = count - 2;
                int prevIdx = (head + prevOffset) % CAPACITY;
                if ((times[lastIdx] - times[prevIdx]) < 4L
                        && Math.abs(ys[lastIdx] - ys[prevIdx]) < 0.5f) {
                    latestTime = times[prevIdx];
                    lastOffset = prevOffset;
                }
            }

            float latestY = ys[(head + lastOffset) % CAPACITY];
            float oldestY = latestY;
            long oldestTime = latestTime;
            double sumW = 0.0;
            double sumWT = 0.0;
            double sumWY = 0.0;
            double sumWTT = 0.0;
            double sumWTY = 0.0;
            int used = 0;

            for (int off = lastOffset; off >= 0; off--) {
                int idx = (head + off) % CAPACITY;
                long t = times[idx];
                long age = latestTime - t;
                if (age > WINDOW_MS && used >= 2) {
                    break;
                }
                float y = ys[idx];
                double relT = (double) (t - latestTime);
                double w = 1.0 + 2.0 * Math.max(0.0, 1.0 - (age / (double) WINDOW_MS));
                sumW += w;
                double wt = w * relT;
                sumWT += wt;
                sumWY += w * y;
                sumWTT += wt * relT;
                sumWTY += wt * y;
                oldestY = y;
                oldestTime = t;
                used++;
            }
            if (used < 2) return 0f;

            double denom = (sumWTT * sumW) - (sumWT * sumWT);
            if (Math.abs(denom) > 0.001) {
                double slope = ((sumW * sumWTY) - (sumWT * sumWY)) / denom;
                return Double.isFinite(slope) ? (float) slope : 0f;
            }
            long span = latestTime - oldestTime;
            if (span <= 0L) return 0f;
            float fallback = (latestY - oldestY) / (float) span;
            return Float.isFinite(fallback) ? fallback : 0f;
        }

        /** Computes normalized travel units/sec clamped to {@code [-11, 11]}. */
        public float computeNormalizedVelocity(long nowMs, float travelPx) {
            if (!Float.isFinite(travelPx) || travelPx <= 1f) return 0f;
            float norm = (computeVelocityPxPerMs(nowMs) * 1000f) / travelPx;
            if (!Float.isFinite(norm)) return 0f;
            if (norm > MAX_NORM_VEL) return MAX_NORM_VEL;
            if (norm < -MAX_NORM_VEL) return -MAX_NORM_VEL;
            return norm;
        }
    }

    /** Wallpaper / cover fade-in curve over the second half of pull travel (0.5 -> 1.0). */
    public static float backdropFadeAlpha(float progress) {
        return smoothstep(0.50f, 1.00f, clamp01(progress));
    }

    /**
     * Time-normalized wallpaper fade-in curve during autonomous {@link #SETTLING_OPEN}.
     * Adapts reveal speed to the predicted spring settle duration so the wallpaper finishes
     * fading in right as the curtain reaches the bottom.
     */
    public static float settleRevealAlpha(float startAlpha, float elapsedSec, float durationSec) {
        float start = clamp01(startAlpha);
        if (!Float.isFinite(durationSec) || durationSec <= 0.001f) {
            return 1f;
        }
        float safeElapsed = Float.isFinite(elapsedSec) ? Math.max(0f, elapsedSec) : 0f;
        float u = clamp01(safeElapsed / durationSec);
        float eased = smoothstep(0f, 1f, u);
        return clamp01(start + (1f - start) * eased);
    }

    /**
     * Time-normalized wallpaper fade-out curve during autonomous {@link #SETTLING_CLOSE}.
     * Keeps wallpaper hidden ({@code 0f}) if never revealed, or smoothly fades out from
     * {@code startAlpha} to {@code 0f} over the close settle duration.
     */
    public static float settleCloseFadeAlpha(float startAlpha, float elapsedSec, float durationSec) {
        float start = clamp01(startAlpha);
        if (start <= 0.001f) {
            return 0f;
        }
        if (!Float.isFinite(durationSec) || durationSec <= 0.001f) {
            return 0f;
        }
        float safeElapsed = Float.isFinite(elapsedSec) ? Math.max(0f, elapsedSec) : 0f;
        float u = clamp01(safeElapsed / durationSec);
        float eased = smoothstep(0f, 1f, u);
        return clamp01(start * (1f - eased));
    }

    /**
     * Glass curtain opacity coupled continuously to the current wallpaper reveal alpha:
     * stays at {@code 1f} throughout drag-down ({@code wallpaperAlpha == 0f}), then fades out
     * cleanly to {@code 0f} as the wallpaper finishes revealing.
     */
    public static float curtainAlphaForReveal(float wallpaperAlpha) {
        return 1f - smoothstep(0.35f, 1.00f, clamp01(wallpaperAlpha));
    }

    /**
     * Smooth post-arrival glass curtain fade-out once the shade settles at the bottom ({@link #OPEN}).
     */
    public static float openCurtainFadeOutAlpha(float startAlpha, float elapsedSec) {
        float start = clamp01(startAlpha);
        if (start <= 0.001f) {
            return 0f;
        }
        float safeElapsed = Float.isFinite(elapsedSec) ? Math.max(0f, elapsedSec) : 0f;
        float t = smoothstep(0f, OPEN_CURTAIN_FADE_OUT_SEC, safeElapsed);
        return clamp01(start * (1f - t));
    }

    /**
     * Fast finger-coupled wallpaper fade-out during upward dismiss from {@link #OPEN}:
     * fades cleanly from {@code 1f} at {@code progress == 1.0} to {@code 0f} by
     * {@link #DISMISS_WALLPAPER_FADE_END_PROGRESS} ({@code 0.75}).
     */
    public static float dismissWallpaperFadeAlpha(float progress) {
        return smoothstep(DISMISS_WALLPAPER_FADE_END_PROGRESS, 1.00f, clamp01(progress));
    }

    /**
     * Finger- and close-spring-coupled reverse wallpaper fade-out anchored to an interrupted
     * mid-flight point ({@code anchorProgress}, {@code anchorAlpha}): equals {@code anchorAlpha}
     * at and above {@code anchorProgress} (zero jump on catch or recoil) and fades smoothly to
     * {@code 0f} within {@link #CATCH_WALLPAPER_FADE_SPAN} of upward travel (or by {@code 0f}).
     */
    public static float catchReverseFadeAlpha(
            float progress, float anchorProgress, float anchorAlpha) {
        float startA = clamp01(anchorAlpha);
        if (startA <= 0.001f) {
            return 0f;
        }
        float anchorP = clamp01(anchorProgress);
        if (anchorP <= 0.001f) {
            return 0f;
        }
        float p = clamp01(progress);
        if (p >= anchorP) {
            return startA;
        }
        float fadeEnd = Math.max(0f, anchorP - CATCH_WALLPAPER_FADE_SPAN);
        return startA * smoothstep(fadeEnd, anchorP, p);
    }

    /**
     * Computes the shortened fade-out duration for wallpaper during {@link #SETTLING_CLOSE},
     * capped at {@link #SETTLE_CLOSE_WALLPAPER_MAX_SEC}.
     */
    public static float settleCloseWallpaperDuration(float springSettleDurationSec) {
        if (!Float.isFinite(springSettleDurationSec) || springSettleDurationSec <= 0f) {
            return 0f;
        }
        return Math.min(SETTLE_CLOSE_WALLPAPER_MAX_SEC,
                springSettleDurationSec * SETTLE_CLOSE_WALLPAPER_DURATION_RATIO);
    }

    /**
     * Fast finger-coupled glass curtain appearance during upward dismiss from {@link #OPEN}:
     * snaps smoothly from {@code 0f} at {@code progress == 1.0} to {@code 1f} by
     * {@link #DISMISS_CURTAIN_FULL_PROGRESS} ({@code 0.94}).
     */
    public static float dismissCurtainAlpha(float progress) {
        return 1f - smoothstep(DISMISS_CURTAIN_FULL_PROGRESS, 1.00f, clamp01(progress));
    }

    /** Dim underlayer alpha behind wallpaper stage over progress (0.10 -> 0.50 -> 0.30 max). */
    public static float dimAlpha(float progress) {
        return smoothstep(0.10f, 0.50f, clamp01(progress)) * 0.30f;
    }

    /** Transition curtain material opacity: visible during pull, fades cleanly to 0 by 1.0. */
    public static float curtainAlpha(float progress) {
        return 1f - smoothstep(0.72f, 1.00f, clamp01(progress));
    }

    /** Wallpaper-window crossfade compatibility curve synced with HyperLightCompat. */
    public static float wallpaperCompatAlpha(float progress) {
        return backdropFadeAlpha(progress);
    }

    /**
     * Classic (iOS 18-like) wallpaper alpha curve: reaches fully opaque ({@code 1f}) by
     * {@code fadeEndPercent}% pull progress (default 60%), hiding the blurred desktop inside
     * the mask while keeping everything below the mask untouched.
     */
    public static float classicWallpaperAlpha(float progress, int fadeEndPercent) {
        float p = clamp01(progress);
        if (p <= 0.001f) return 0f;
        float end = Math.max(30, Math.min(100, fadeEndPercent)) / 100f;
        return smoothstep(0.0f, end, p);
    }

    /**
     * Classic (iOS 18-like) desktop mask blur radius inside {@code [0, revealY]}.
     * Ramps smoothly from 0 without popping and quantizes to 2px steps for 120Hz fluidity.
     */
    public static int classicDesktopBlurRadius(float progress, int maxBlurRadius, float switchFade) {
        float p = clamp01(progress);
        float sf = clamp01(switchFade);
        if (maxBlurRadius <= 0 || p <= 0.005f || sf <= 0.01f) return 0;
        float entry = smoothstep(0.0f, 0.04f, p);
        float ramp = 0.35f + 0.65f * smoothstep(0.0f, 0.35f, p);
        float raw = maxBlurRadius * entry * ramp * sf;
        int quantized = Math.round(raw / 2f) * 2;
        return Math.max(0, Math.min(maxBlurRadius, quantized));
    }

    /**
     * Classic (iOS 18-like) transitional blur applied directly to the clipped wallpaper inside
     * the mask: blurred during early/mid pull, then smoothly focuses to {@code 0f} as the
     * shade nears full expansion so the settled lockscreen wallpaper is crisp.
     */
    public static float classicWallpaperBlurRadius(float progress, int maxWpBlurRadius, float switchFade) {
        float p = clamp01(progress);
        float sf = clamp01(switchFade);
        if (maxWpBlurRadius <= 0 || p <= 0.005f || sf <= 0.01f) return 0f;
        float focusOut = 1f - smoothstep(0.35f, 0.92f, p);
        float raw = maxWpBlurRadius * focusOut * sf;
        if (raw < 1f) return 0f;
        return Math.round(raw / 2f) * 2f;
    }

    /**
     * Shared integer reveal bottom coordinate in pixels so the blur curtain and clipped
     * wallpaper stage align with zero 1px seam.
     */
    public static int classicRevealBottomPx(float progress, int rootHeight) {
        int h = Math.max(1, rootHeight);
        return Math.max(0, Math.min(h, Math.round(clamp01(progress) * h)));
    }

    /**
     * Curtain rounded corner radius during transition; flattens to 0 once settled edge-to-edge.
     */
    public static float cornerRadiusPx(int state, float progress, float deviceRadiusPx) {
        if (deviceRadiusPx <= 0f) return 0f;
        if (state == OPEN) return 0f;
        float p = clamp01(progress);
        float flatten = smoothstep(0.92f, 1.0f, p);
        return deviceRadiusPx * (1f - flatten);
    }

    /** Never shrinks the wallpaper bitmap; kept at 1f while optical blur scaling uses {@link #blurScaleRatio}. */
    public static float coverUnderlayerScale(float progress, LockShadeConfig config) {
        return 1f;
    }

    /** Optical blur scale ratio driven onto blur/glass views instead of scaling the wallpaper stage. */
    public static float blurScaleRatio(float progress, LockShadeConfig config) {
        if (config == null || !config.coverScaleEnabled) return 0f;
        return clamp01(progress) * 0.075f * config.coverScaleRatio;
    }

    /**
     * Releases overlay touchable region early only while autonomously settling closed
     * ({@code SETTLING_CLOSE} with {@code progress <= 0.55}). Never releases during active
     * {@link #DISMISSING} or {@link #PULLING} drags so InputFlinger never drops an active gesture.
     */
    public static boolean shouldReleaseTouchableOnDismiss(int state, float progress, float target) {
        return shouldReleaseTouchableOnDismiss(state, progress, target, false);
    }

    /**
     * Same as {@link #shouldReleaseTouchableOnDismiss(int, float, float)}, but never releases
     * the touchable region to empty while the real system keyguard is locked.
     */
    public static boolean shouldReleaseTouchableOnDismiss(
            int state, float progress, float target, boolean realKeyguardLocked) {
        if (realKeyguardLocked) return false;
        if (state == IDLE || state == ARMED) return true;
        return state == SETTLING_CLOSE
                && target <= 0f
                && progress <= SETTLE_CLOSE_RELEASE_TOUCH_PROGRESS;
    }

    /**
     * Pure guard deciding whether {@code LockTaps} / window touch dispatch may route events to
     * built-in LockShade. Always returns {@code false} while the real keyguard is locked.
     */
    public static boolean shouldAllowLockShadeTouchIntercept(
            boolean realKeyguardLocked,
            boolean builtInActive,
            boolean pullOrArmed,
            boolean topRightCcPulling,
            boolean nativeSwitchDragging) {
        if (realKeyguardLocked) return false;
        return builtInActive || pullOrArmed || topRightCcPulling || nativeSwitchDragging;
    }

    /**
     * Pure guard deciding whether any LockShade session or residual touch/window state still
     * requires teardown on screen-off, keyguard entry, or wake-to-keyguard.
     */
    public static boolean needsKeyguardCleanup(
            int state,
            boolean spoofingKeyguard,
            boolean savedValid,
            boolean pullCapturing,
            boolean topRightCcPulling,
            boolean nativeSwitchDragging,
            boolean insetsOverrideActive,
            boolean forcePluginOpenApplied) {
        return state != IDLE
                || spoofingKeyguard
                || savedValid
                || pullCapturing
                || topRightCcPulling
                || nativeSwitchDragging
                || insetsOverrideActive
                || forcePluginOpenApplied;
    }

    public static String stateName(int state) {
        switch (state) {
            case IDLE: return "IDLE";
            case ARMED: return "ARMED";
            case PULLING: return "PULLING";
            case SETTLING_OPEN: return "SETTLING_OPEN";
            case SETTLING_CLOSE: return "SETTLING_CLOSE";
            case OPEN: return "OPEN";
            case DISMISSING: return "DISMISSING";
            default: return "UNKNOWN(" + state + ")";
        }
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3f - 2f * t);
    }

    public static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }
}
