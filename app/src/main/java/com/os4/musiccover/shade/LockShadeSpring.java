package com.os4.musiccover.shade;

/**
 * Pure frame-rate-independent critically-damped harmonic spring supporting both
 * velocity-adaptive settle curves (open and close) and zero-clamping drag offset/catch-up decay.
 *
 * <p>Matches HyperLight 1.2.5's dual-spring motion architecture:
 * <ul>
 *   <li>Main settle spring uses velocity-adaptive natural frequency in both directions
 *       ({@code omega in [12.5, 18.0]} opening, {@code [10.5, 22.0]} closing) with top-edge
 *       overshoot velocity capping and adaptive substeps ({@code 1.6 / max(sqrt(k), c)}, max 8).
 *   <li>Drag offset / catch-up spring runs unbounded around {@code 0} ({@code k=1225, c=70} for
 *       pull/dismiss entry catch-up; {@code k=900, c=60} with 22% momentum absorption on mid-flight
 *       interruption).
 * </ul>
 */
public final class LockShadeSpring {
    public static final float CATCH_STIFFNESS = 900.0f;
    public static final float CATCH_DAMPING = 60.0f;
    public static final float ENTRY_OFFSET_STIFFNESS = 1225.0f;
    public static final float ENTRY_OFFSET_DAMPING = 70.0f;
    public static final float CATCH_MOMENTUM_RATIO = 0.22f;
    public static final float MAX_OFFSET_VELOCITY = 2.5f;

    private static final float OPEN_BASE_OMEGA = 12.5f;
    private static final float OPEN_VEL_OMEGA_GAIN = 5.5f;
    private static final float CLOSE_BASE_OMEGA = 10.5f;
    private static final float CLOSE_VEL_OMEGA_GAIN = 11.5f;
    private static final float VEL_NORM_DIVISOR = 4.5f;
    private static final float CLOSE_FRESH_RELEASE_BOOST = 1.25f;
    private static final float MAX_SETTLE_VELOCITY = 11.0f;

    private static final float MIN_FRAME_DT = 1.0f / 240.0f;
    private static final float MAX_FRAME_DT = 1.0f / 30.0f;
    private static final float NOMINAL_FRAME_DT = 1.0f / 60.0f;

    private static final float VALUE_EPS = 0.002f;
    private static final float VEL_EPS = 0.02f;
    private static final float OPEN_VALUE_EPS = 0.0015f;
    private static final float OPEN_VEL_EPS = 0.025f;

    public float value;
    public float velocity;
    public float target;

    private float stiffness = OPEN_BASE_OMEGA * OPEN_BASE_OMEGA;
    private float damping = OPEN_BASE_OMEGA * 2.0f;
    private float maxSubstep = computeMaxSubstep(stiffness, damping);
    private boolean settled = true;
    private boolean clampUnit = true;

    public void snap(float v) {
        float clamped = clamp01(v);
        value = clamped;
        target = clamped;
        velocity = 0f;
        stiffness = OPEN_BASE_OMEGA * OPEN_BASE_OMEGA;
        damping = OPEN_BASE_OMEGA * 2.0f;
        maxSubstep = computeMaxSubstep(stiffness, damping);
        clampUnit = true;
        settled = true;
    }

    public void snapRaw(float v) {
        float safe = Float.isFinite(v) ? v : 0f;
        value = safe;
        target = safe;
        velocity = 0f;
        clampUnit = false;
        settled = true;
    }

    public void stop() {
        target = value;
        velocity = 0f;
        settled = true;
    }

    public boolean isRunning() {
        return !settled;
    }

    /** Retargets the unit-clamped settle spring from a fresh drag release. */
    public void retarget(float newTarget, float initialVelocity) {
        retarget(newTarget, initialVelocity, false);
    }

    /**
     * Retargets the unit-clamped settle spring, distinguishing mid-flight retargets (which inherit
     * live spring momentum directly) from fresh drag releases (which get the close release boost).
     */
    public void retarget(float newTarget, float initialVelocity, boolean fromSettling) {
        clampUnit = true;
        float t = clamp01(newTarget);
        float vel = Float.isFinite(initialVelocity) ? initialVelocity : 0f;
        float signedVel = t >= 0.5f ? Math.max(0f, vel) : Math.max(0f, -vel);
        float norm = (float) Math.pow(clamp01(signedVel / VEL_NORM_DIVISOR), 0.75d);
        float omega = t >= 0.5f
                ? (OPEN_BASE_OMEGA + OPEN_VEL_OMEGA_GAIN * norm)
                : (CLOSE_BASE_OMEGA + CLOSE_VEL_OMEGA_GAIN * norm);

        if (t <= 0f && !fromSettling && vel < 0f) {
            vel *= CLOSE_FRESH_RELEASE_BOOST;
        }
        if (vel > MAX_SETTLE_VELOCITY) vel = MAX_SETTLE_VELOCITY;
        else if (vel < -MAX_SETTLE_VELOCITY) vel = -MAX_SETTLE_VELOCITY;

        // Prevent upward velocity near the top edge from overshooting past 1.0.
        if ((t >= 0.5f && vel > 0f) || (t <= 0f && vel > 0f && value >= 0.95f)) {
            float maxVel = Math.max(0.02f, 1.0f - value) * omega;
            if (vel > maxVel) vel = maxVel;
        }

        float k = omega * omega;
        float c = 2.0f * omega;
        configure(t, vel, k, c);
        if (t >= 1f && (1f - value) <= OPEN_VALUE_EPS && Math.abs(velocity) <= OPEN_VEL_EPS) {
            value = 1f;
            velocity = 0f;
            settled = true;
        } else if (t <= 0f && value <= VALUE_EPS && velocity <= 0f) {
            value = 0f;
            velocity = 0f;
            settled = true;
        }
    }

    /** Retargets the unit-clamped settle spring mid-flight, preserving live spring velocity. */
    public void retarget(float newTarget) {
        retarget(newTarget, velocity, !settled);
    }

    /**
     * Starts an unbounded critically-damped drag offset / catch-up spring decaying toward {@code 0}.
     *
     * @param initialOffset    initial offset from raw finger progress (may be negative or positive)
     * @param initialOffsetVel initial offset velocity (clamped to {@code [-2.5, 2.5]})
     * @param isCatch          {@code true} for mid-flight catch recoil ({@code k=900, c=60}),
     *                         {@code false} for pull/dismiss entry catch-up ({@code k=1225, c=70})
     */
    public void startOffsetDecay(float initialOffset, float initialOffsetVel, boolean isCatch) {
        clampUnit = false;
        value = Float.isFinite(initialOffset) ? initialOffset : 0f;
        float vel = Float.isFinite(initialOffsetVel) ? initialOffsetVel : 0f;
        if (vel > MAX_OFFSET_VELOCITY) vel = MAX_OFFSET_VELOCITY;
        else if (vel < -MAX_OFFSET_VELOCITY) vel = -MAX_OFFSET_VELOCITY;
        float k = isCatch ? CATCH_STIFFNESS : ENTRY_OFFSET_STIFFNESS;
        float c = isCatch ? CATCH_DAMPING : ENTRY_OFFSET_DAMPING;
        configure(0f, vel, k, c);
    }

    private void configure(float newTarget, float initVel, float k, float c) {
        target = newTarget;
        velocity = initVel;
        stiffness = Math.max(1.0f, Math.min(4000.0f, k));
        damping = Math.max(1.0f, Math.min(400.0f, c));
        maxSubstep = computeMaxSubstep(stiffness, damping);
        settled = Math.abs(value - target) < VALUE_EPS && Math.abs(velocity) < VEL_EPS;
        if (settled) {
            value = target;
            velocity = 0f;
        }
    }

    /** Advances spring integration by {@code dtSeconds} and returns {@code true} when settled. */
    public boolean step(float dtSeconds) {
        if (settled) {
            return true;
        }
        if (!Float.isFinite(dtSeconds) || dtSeconds <= 0f) {
            return false;
        }
        float dt = Math.min(dtSeconds, MAX_FRAME_DT);
        int steps = dt > maxSubstep
                ? Math.min(8, (int) Math.ceil(dt / maxSubstep))
                : 1;
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            float accel = -stiffness * (value - target) - damping * velocity;
            velocity += accel * h;
            value += velocity * h;
            if (clampUnit) {
                if (value <= VALUE_EPS && target <= 0f) {
                    value = 0f;
                    velocity = 0f;
                    settled = true;
                    return true;
                }
                if (value > 1f) {
                    value = 1f;
                    if (velocity > 0f) velocity = 0f;
                }
                if (target >= 1f && (1f - value) <= OPEN_VALUE_EPS && Math.abs(velocity) <= OPEN_VEL_EPS) {
                    value = 1f;
                    velocity = 0f;
                    settled = true;
                    return true;
                }
            }
            if (Math.abs(value - target) < VALUE_EPS && Math.abs(velocity) < VEL_EPS) {
                value = target;
                velocity = 0f;
                settled = true;
                return true;
            }
        }
        return false;
    }

    public boolean isSettled() {
        return settled;
    }

    /**
     * Predicts the remaining time (in seconds) for this spring to settle from its current state
     * without mutating any fields or allocating objects.
     */
    public float estimateSettleDurationSeconds() {
        if (settled) {
            return 0f;
        }
        final float simDt = 1.0f / 120.0f;
        final int maxFrames = 360;
        float v = value;
        float vel = velocity;
        final float t = target;
        final float k = stiffness;
        final float c = damping;
        final float ms = maxSubstep;
        final boolean unit = clampUnit;

        int steps = simDt > ms
                ? Math.min(8, (int) Math.ceil(simDt / ms))
                : 1;
        float h = simDt / steps;
        float elapsed = 0f;

        for (int frame = 0; frame < maxFrames; frame++) {
            for (int i = 0; i < steps; i++) {
                float accel = -k * (v - t) - c * vel;
                vel += accel * h;
                v += vel * h;
                elapsed += h;
                if (unit) {
                    if (v <= VALUE_EPS && t <= 0f) {
                        return elapsed;
                    }
                    if (v > 1f) {
                        v = 1f;
                        if (vel > 0f) vel = 0f;
                    }
                    if (t >= 1f && (1f - v) <= OPEN_VALUE_EPS && Math.abs(vel) <= OPEN_VEL_EPS) {
                        return elapsed;
                    }
                }
                if (Math.abs(v - t) < VALUE_EPS && Math.abs(vel) < VEL_EPS) {
                    return elapsed;
                }
            }
        }
        return elapsed;
    }

    /** Clamps raw Choreographer frame delta into {@code [1/240s, 1/30s]} (fallback 60Hz). */
    public static float clampFrameDt(float dtSeconds) {
        if (!Float.isFinite(dtSeconds) || dtSeconds <= 0f) {
            return NOMINAL_FRAME_DT;
        }
        if (dtSeconds < MIN_FRAME_DT) return MIN_FRAME_DT;
        if (dtSeconds > MAX_FRAME_DT) return MAX_FRAME_DT;
        return dtSeconds;
    }

    /** Splits a clamped frame delta into 1..4 sub-ticks around 16.67ms for stable integration. */
    public static int computeFrameSubTicks(float clampedDt) {
        int ticks = Math.round(clampedDt / NOMINAL_FRAME_DT);
        if (ticks < 1) return 1;
        if (ticks > 4) return 4;
        return ticks;
    }

    private static float computeMaxSubstep(float k, float c) {
        return 1.6f / Math.max((float) Math.sqrt(k), c);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }
}
