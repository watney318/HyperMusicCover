package com.os4.musiccover;

import com.os4.musiccover.shade.LockShadeBackdrop;
import com.os4.musiccover.shade.LockShadeConfig;
import com.os4.musiccover.shade.LockShadeMaterial;
import com.os4.musiccover.shade.LockShadeReflection;
import com.os4.musiccover.shade.LockShadeSpring;
import com.os4.musiccover.shade.LockShadeState;
import com.os4.musiccover.shade.LockShadeTouch;

import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Pure JVM tests for Stage 1 built-in LockShade config, spring, and state machine rules. */
public class LockShadeCoreTest {

    @Test
    public void configRoundTripsAndClampsOutOfRangeValues() {
        LockShadeConfig def = LockShadeConfig.parse("");
        assertEquals(LockShadeConfig.DEFAULT, def);
        assertFalse(def.coverScaleEnabled);
        assertEquals(0, def.bgBlurRadius);
        assertFalse(def.clearAll);
        assertTrue(def.usesSoftGlass());

        String raw = "{\"coverScaleEnabled\":true,\"coverScaleRatio\":5.0,"
                + "\"bgBlurRadius\":250,\"coverMaterial\":0,\"coverBlurRadius\":-10,"
                + "\"coverGlassBlurRadius\":140,\"coverRefractionRatio\":5.5,"
                + "\"bgSource\":1,\"bgSplit\":true,\"bgRev\":7,\"noSink\":true,\"clearAll\":true}";
        LockShadeConfig parsed = LockShadeConfig.parse(raw);
        assertFalse(parsed.coverScaleEnabled);
        assertEquals(4.0f, parsed.coverScaleRatio, 1e-4f);
        assertEquals(0, parsed.bgBlurRadius);
        assertFalse(parsed.usesSoftGlass());
        assertEquals(0, parsed.coverBlurRadius);
        assertEquals(140, parsed.coverGlassBlurRadius);
        assertEquals(4.0f, parsed.coverRefractionRatio, 1e-4f);

        String negRaw = "{\"coverScaleRatio\":-0.5,\"coverRefractionRatio\":-1.0}";
        LockShadeConfig negParsed = LockShadeConfig.parse(negRaw);
        assertEquals(0.0f, negParsed.coverScaleRatio, 1e-4f);
        assertEquals(0.0f, negParsed.coverRefractionRatio, 1e-4f);
        assertEquals(LockShadeConfig.BG_CUSTOM, parsed.bgSource);
        assertTrue(parsed.bgSplit);
        assertEquals(7, parsed.bgRev);
        assertTrue(parsed.noSink);
        assertFalse(parsed.clearAll);

        String json = parsed.toJson();
        assertFalse(json.contains("\n"));
        assertFalse(json.contains("\r"));
        assertEquals(parsed, LockShadeConfig.parse(json));
        assertNotEquals(LockShadeConfig.DEFAULT, parsed);
    }

    @Test
    public void configInvalidJsonFallsBackToDefault() {
        assertEquals(LockShadeConfig.DEFAULT, LockShadeConfig.parse("{bad json"));
        assertEquals(LockShadeConfig.DEFAULT, LockShadeConfig.parse(null));
    }

    @Test
    public void springSettlesDeterministicallyFromOpenAndClose() {
        LockShadeSpring s = new LockShadeSpring();
        s.snap(0f);
        s.retarget(1f, 0.5f);
        boolean settled = false;
        for (int i = 0; i < 180; i++) {
            if (s.step(1f / 120f)) {
                settled = true;
                break;
            }
        }
        assertTrue("spring should settle to 1.0 within 1.5s", settled);
        assertEquals(1f, s.value, 1e-4f);
        assertEquals(0f, s.velocity, 1e-4f);

        s.retarget(0f, -1.2f);
        settled = false;
        for (int i = 0; i < 180; i++) {
            if (s.step(1f / 120f)) {
                settled = true;
                break;
            }
        }
        assertTrue("spring should settle to 0.0 within 1.5s", settled);
        assertEquals(0f, s.value, 1e-4f);
    }

    @Test
    public void springSurvivesMidFlightRetargetAndZeroDt() {
        LockShadeSpring s = new LockShadeSpring();
        s.snap(0.2f);
        s.retarget(1f, 1.5f);
        assertFalse(s.step(0f));
        for (int i = 0; i < 8; i++) {
            s.step(1f / 120f);
        }
        float midValue = s.value;
        assertTrue(midValue > 0.2f && midValue < 1f);
        s.retarget(0f);
        boolean closed = false;
        for (int i = 0; i < 180; i++) {
            if (s.step(1f / 120f)) {
                closed = true;
                break;
            }
        }
        assertTrue(closed);
        assertEquals(0f, s.value, 1e-4f);
    }

    @Test
    public void captureZoneRespectsHalfScreenRtlCutoutsAndHeadsUp() {
        // LTR: left half captures, right half belongs to Control Center
        assertTrue(LockShadeState.shouldCaptureStatusBarDown(300f, 1200, 0, 0, false, false));
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(600f, 1200, 0, 0, false, false));
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(900f, 1200, 0, 0, false, false));

        // RTL: right half captures
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(300f, 1200, 0, 0, true, false));
        assertTrue(LockShadeState.shouldCaptureStatusBarDown(600f, 1200, 0, 0, true, false));
        assertTrue(LockShadeState.shouldCaptureStatusBarDown(900f, 1200, 0, 0, true, false));

        // Pinned heads-up and cutout exclusion reject capture
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(300f, 1200, 0, 0, false, true));
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(40f, 1200, 80, 0, false, false));
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(1170f, 1200, 0, 80, true, false));
    }

    @Test
    public void releaseDecisionCurvesAndEarlyTouchableRelease() {
        assertEquals(0f, LockShadeState.decideReleaseTarget(0.20f, 0.1f), 0f);
        assertEquals(1f, LockShadeState.decideReleaseTarget(0.40f, 0.0f), 0f);
        assertEquals(1f, LockShadeState.decideReleaseTarget(0.10f, 0.9f), 0f);
        assertEquals(0f, LockShadeState.decideReleaseTarget(0.85f, -0.9f), 0f);

        assertEquals(0f, LockShadeState.cornerRadiusPx(LockShadeState.OPEN, 1f, 60f), 1e-4f);
        assertEquals(60f, LockShadeState.cornerRadiusPx(LockShadeState.PULLING, 0.5f, 60f), 1e-4f);
        assertTrue(LockShadeState.cornerRadiusPx(LockShadeState.PULLING, 0.96f, 60f) < 60f);

        assertEquals(1.0f, LockShadeState.coverUnderlayerScale(0.5f, LockShadeConfig.DEFAULT), 1e-4f);
        assertEquals(0.0f, LockShadeState.blurScaleRatio(1.0f, LockShadeConfig.DEFAULT), 1e-4f);
        LockShadeConfig zoomCfg = LockShadeConfig.parse("{\"coverScaleEnabled\":true,\"coverScaleRatio\":1.2}");
        assertFalse(zoomCfg.coverScaleEnabled);
        assertEquals(1.0f, LockShadeState.coverUnderlayerScale(0.5f, zoomCfg), 1e-4f);
        assertEquals(0.0f, LockShadeState.blurScaleRatio(1.0f, zoomCfg), 1e-4f);
        assertEquals(0.0f, LockShadeState.blurScaleRatio(0.5f, zoomCfg), 1e-4f);
        // Active DISMISSING / PULLING drags never release touchable region mid-gesture.
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.DISMISSING, 0.10f, 0f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.PULLING, 0.10f, 1f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.DISMISSING, 0.50f, 0f));
        // Only autonomous SETTLING_CLOSE releases touchable region once progress <= 0.55.
        assertTrue(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_CLOSE, 0.55f, 0f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_CLOSE, 0.60f, 0f));
    }

    @Test
    public void curtainFadeOutBackdropRevealDimAndArmedCurvesMatchSpec() {
        // Curtain is visible during pull and fades completely to 0 when settled open (no gray veil)
        assertEquals(1f, LockShadeState.curtainAlpha(0.0f), 1e-4f);
        assertEquals(1f, LockShadeState.curtainAlpha(0.5f), 1e-4f);
        assertEquals(1f, LockShadeState.curtainAlpha(0.72f), 1e-4f);
        float midCurtain = LockShadeState.curtainAlpha(0.86f);
        assertTrue(midCurtain > 0f && midCurtain < 1f);
        assertEquals(0f, LockShadeState.curtainAlpha(1.0f), 1e-4f);

        // Wallpaper stage fades in over second half (0.5 -> 1.0); dim stays behind it (0.1 -> 0.5 -> 0.30)
        assertEquals(0f, LockShadeState.backdropFadeAlpha(0.0f), 1e-4f);
        assertEquals(0f, LockShadeState.backdropFadeAlpha(0.5f), 1e-4f);
        assertEquals(0.5f, LockShadeState.backdropFadeAlpha(0.75f), 1e-4f);
        assertEquals(1f, LockShadeState.backdropFadeAlpha(1.0f), 1e-4f);
        assertEquals(0f, LockShadeState.dimAlpha(0.10f), 1e-4f);
        assertEquals(0.30f, LockShadeState.dimAlpha(0.50f), 1e-4f);
        assertEquals(0.30f, LockShadeState.dimAlpha(1.0f), 1e-4f);

        // ARMED state does not activate host spoofing or touch capture before downward slop
        assertFalse(LockShadeState.isActive(LockShadeState.IDLE));
        assertFalse(LockShadeState.isActive(LockShadeState.ARMED));
        assertTrue(LockShadeState.isActive(LockShadeState.PULLING));
        assertTrue(LockShadeState.isActive(LockShadeState.OPEN));
        assertEquals("ARMED", LockShadeState.stateName(LockShadeState.ARMED));

        // ARMED move classification boundaries
        float slop = 24f;
        assertEquals(0, LockShadeState.evaluateArmedMove(5f, 10f, slop));
        assertEquals(1, LockShadeState.evaluateArmedMove(10f, 30f, slop));
        assertEquals(-1, LockShadeState.evaluateArmedMove(0f, -30f, slop));
        assertEquals(-1, LockShadeState.evaluateArmedMove(35f, 10f, slop));
        assertEquals(-1, LockShadeState.evaluateArmedMove(-35f, 10f, slop));

        // Optional non-split full-width status-bar capture when Control Center split is off
        assertTrue(LockShadeState.shouldCaptureStatusBarDown(900f, 1200, 0, 0, false, false, false));
        assertFalse(LockShadeState.shouldCaptureStatusBarDown(900f, 1200, 0, 0, false, false, true));
    }

    @Test
    public void backdropMaterialAndWallpaperCacheKeysRespectConfigAndOrientation() {
        LockShadeConfig defCfg = LockShadeConfig.DEFAULT;
        assertEquals(40, defCfg.effectiveCurtainBlurRadius());
        assertEquals("system:port", com.os4.musiccover.shade.LockShadeWallpaper.buildCacheKey(defCfg, false));
        assertEquals("system:land", com.os4.musiccover.shade.LockShadeWallpaper.buildCacheKey(defCfg, true));

        LockShadeConfig softGlassSplit = new LockShadeConfig(
                true, 0.90f, 80, LockShadeConfig.MATERIAL_SOFT_GLASS,
                60, 144, 1.35f, LockShadeConfig.BG_CUSTOM, true, 4, false, true);
        assertEquals(144, softGlassSplit.effectiveCurtainBlurRadius());
        assertEquals("portrait", com.os4.musiccover.shade.LockShadeWallpaper.resolveCustomSlot(softGlassSplit, false));
        assertEquals("landscape", com.os4.musiccover.shade.LockShadeWallpaper.resolveCustomSlot(softGlassSplit, true));
        assertEquals("custom:portrait:4", com.os4.musiccover.shade.LockShadeWallpaper.buildCacheKey(softGlassSplit, false));
        assertEquals("custom:landscape:4", com.os4.musiccover.shade.LockShadeWallpaper.buildCacheKey(softGlassSplit, true));

        LockShadeConfig sharedCustom = new LockShadeConfig(
                true, 0.90f, 80, LockShadeConfig.MATERIAL_BLUR,
                90, 120, 1.0f, LockShadeConfig.BG_CUSTOM, false, 2, false, true);
        assertEquals(90, sharedCustom.effectiveCurtainBlurRadius());
        assertEquals("shared", com.os4.musiccover.shade.LockShadeWallpaper.resolveCustomSlot(sharedCustom, true));
        assertEquals("custom:shared:2", com.os4.musiccover.shade.LockShadeWallpaper.buildCacheKey(sharedCustom, true));
    }

    @Test
    public void lockShadeGlassParamsAndBlendSelectorsHold() {
        float[] rowUnlocked = com.os4.musiccover.shade.LockShadeMaterial.selectGlassParams(
                true, 0, null, null, null);
        float[] focusUnlocked = com.os4.musiccover.shade.LockShadeMaterial.selectGlassParams(
                true, 2, null, null, null);
        float[] keyguard = com.os4.musiccover.shade.LockShadeMaterial.selectGlassParams(
                false, 0, null, null, null);
        assertEquals(0.67f, rowUnlocked[0], 1e-4f);
        assertEquals(0.16f, rowUnlocked[1], 1e-4f);
        assertEquals(0.60f, focusUnlocked[0], 1e-4f);
        assertEquals(0.22f, focusUnlocked[1], 1e-4f);
        assertEquals(0.0f, keyguard[0], 1e-4f);
        assertEquals(2.0f, keyguard[1], 1e-4f);

        int[] mediaBlends = com.os4.musiccover.shade.LockShadeMaterial.selectBlendColors(
                true, com.os4.musiccover.shade.LockShadeMaterial.STYLE_GLASS, 1,
                null, null, null, null, null, null);
        int[] keyguardBlurBlends = com.os4.musiccover.shade.LockShadeMaterial.selectBlendColors(
                false, com.os4.musiccover.shade.LockShadeMaterial.STYLE_BLUR, 0,
                null, null, null, null, null, null);
        assertEquals(6, mediaBlends.length);
        assertEquals(0x7a000000, mediaBlends[4]);
        assertEquals(3, mediaBlends[5]);
        assertEquals(4, keyguardBlurBlends.length);
    }

    @Test
    public void springIsCriticallyDampedAndScalesCloseSpeedWithVelocity() {
        // Critically damped open from 0 with initial velocity settles monotonically without >1.01 overshoot.
        LockShadeSpring open = new LockShadeSpring();
        open.snap(0f);
        open.retarget(1f, 0.8f);
        float maxVal = 0f;
        boolean settledOpen = false;
        for (int i = 0; i < 180; i++) {
            boolean done = open.step(1f / 120f);
            if (open.value > maxVal) maxVal = open.value;
            if (done) {
                settledOpen = true;
                break;
            }
        }
        assertTrue(settledOpen);
        assertTrue("open spring should remain critically damped (max=" + maxVal + ")", maxVal <= 1.005f);
        assertEquals(1f, open.value, 1e-4f);

        // Adaptive close: faster negative release velocity settles strictly faster than idle drop.
        LockShadeSpring slowClose = new LockShadeSpring();
        slowClose.snap(1f);
        slowClose.retarget(0f, 0f);
        int slowFrames = 0;
        while (slowFrames < 240 && !slowClose.step(1f / 120f)) slowFrames++;

        LockShadeSpring fastClose = new LockShadeSpring();
        fastClose.snap(1f);
        fastClose.retarget(0f, -4.5f);
        int fastFrames = 0;
        float minVal = 1f;
        while (fastFrames < 240) {
            boolean done = fastClose.step(1f / 120f);
            fastFrames++;
            if (fastClose.value < minVal) minVal = fastClose.value;
            if (done) break;
        }
        assertTrue("fast close should not undershoot below -0.005 (min=" + minVal + ")", minVal >= -0.005f);
        assertTrue("fast close (" + fastFrames + ") should finish faster than slow close (" + slowFrames + ")",
                fastFrames < slowFrames);
        assertEquals(0f, fastClose.value, 1e-4f);
    }

    @Test
    public void interruptionAnchoringVelocityEstimatorProjectedReleaseAndDualSpringWork() {
        // Origin-aware projected thresholds (0.36 pull / 0.68 dismiss / 0.50 catch)
        assertEquals(0f, LockShadeState.decideReleaseTargetProjected(0.65f, 0f, LockShadeState.ORIGIN_DISMISS, true), 0f);
        assertEquals(1f, LockShadeState.decideReleaseTargetProjected(0.70f, 0f, LockShadeState.ORIGIN_DISMISS, true), 0f);
        assertEquals(1f, LockShadeState.decideReleaseTargetProjected(0.38f, 0f, LockShadeState.ORIGIN_PULL, true), 0f);
        assertEquals(0f, LockShadeState.decideReleaseTargetProjected(0.30f, 0f, LockShadeState.ORIGIN_PULL, true), 0f);
        assertEquals(1f, LockShadeState.decideReleaseTargetProjected(0.52f, 0f, LockShadeState.ORIGIN_CATCH, true), 0f);
        assertEquals(0f, LockShadeState.decideReleaseTargetProjected(0.45f, 0f, LockShadeState.ORIGIN_CATCH, true), 0f);
        // 140ms projection turns a gentle upward drag from 0.72 into close (0.72 + (-0.5 * 0.14) = 0.65 < 0.68)
        assertEquals(0f, LockShadeState.decideReleaseTargetProjected(0.72f, -0.50f, LockShadeState.ORIGIN_DISMISS, true), 0f);
        // Fast fling (>= 0.65 / <= -0.65) overrides position
        assertEquals(1f, LockShadeState.decideReleaseTargetProjected(0.05f, 0.70f, LockShadeState.ORIGIN_PULL, true), 0f);
        assertEquals(0f, LockShadeState.decideReleaseTargetProjected(0.95f, -0.70f, LockShadeState.ORIGIN_DISMISS, true), 0f);

        // Anchored progress: zero jump when y == anchorY, bidirectional smooth deltas
        assertEquals(0.42f, LockShadeState.computeAnchoredProgress(0.42f, 500f, 500f, 1000f), 1e-4f);
        assertEquals(0.62f, LockShadeState.computeAnchoredProgress(0.42f, 700f, 500f, 1000f), 1e-4f);
        assertEquals(0.12f, LockShadeState.computeAnchoredProgress(0.42f, 200f, 500f, 1000f), 1e-4f);
        assertEquals(1f, LockShadeState.computeAnchoredProgress(0.80f, 900f, 500f, 1000f), 1e-4f);
        assertEquals(0f, LockShadeState.computeAnchoredProgress(0.20f, 100f, 500f, 1000f), 1e-4f);

        // Quick tap-flick reversal while settling (+/- 0.65 threshold)
        assertEquals(0f, LockShadeState.evaluateSettlingUpReverse(1f, -0.8f), 1e-4f);
        assertTrue(Float.isNaN(LockShadeState.evaluateSettlingUpReverse(1f, 0.8f)));
        assertEquals(1f, LockShadeState.evaluateSettlingUpReverse(0f, 0.8f), 1e-4f);
        assertTrue(Float.isNaN(LockShadeState.evaluateSettlingUpReverse(0f, -0.3f)));

        // DISMISSING is an active drag state, never autonomous settling
        assertFalse(LockShadeState.isSettling(LockShadeState.DISMISSING));
        assertTrue(LockShadeState.isSettling(LockShadeState.SETTLING_OPEN));
        assertTrue(LockShadeState.isSettling(LockShadeState.SETTLING_CLOSE));

        // Close settle releases touchable window at <= 0.55; active DISMISSING never releases mid-drag
        assertTrue(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_CLOSE, 0.55f, 0f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.SETTLING_CLOSE, 0.60f, 0f));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(LockShadeState.DISMISSING, 0.05f, 0f));

        // 8-sample weighted least-squares velocity estimator with lift-jitter & stale rejection
        LockShadeState.VelocityEstimator est = new LockShadeState.VelocityEstimator();
        est.reset(100f, 1000L);
        est.addSample(140f, 1020L);
        est.addSample(180f, 1040L);
        est.addSample(220f, 1060L); // 2.0 px/ms -> 2.0 travel/sec for travel=1000px
        assertEquals(2.0f, est.computeNormalizedVelocity(1065L, 1000f), 0.05f);
        // Stationary lift jitter (< 4ms & < 0.5px) is dropped instead of zeroing velocity
        est.addSample(220.2f, 1062L);
        assertEquals(2.0f, est.computeNormalizedVelocity(1065L, 1000f), 0.05f);
        // Stale > 100ms returns 0
        assertEquals(0f, est.computeNormalizedVelocity(1200L, 1000f), 1e-4f);

        // Dual-spring mid-flight catch recoil absorbs 22% momentum and decays cleanly back to 0
        LockShadeSpring offset = new LockShadeSpring();
        offset.startOffsetDecay(0f, 4.0f * LockShadeSpring.CATCH_MOMENTUM_RATIO, true);
        assertTrue(offset.isRunning());
        offset.step(1f / 120f);
        assertTrue("catch recoil should initially follow interrupted momentum", offset.value > 0f);
        boolean decayed = false;
        for (int i = 0; i < 180; i++) {
            if (offset.step(1f / 120f)) {
                decayed = true;
                break;
            }
        }
        assertTrue("catch recoil offset must converge back to 0", decayed);
        assertEquals(0f, offset.value, 1e-4f);

        // Entry catch-up offset (-0.08 -> 0) converges monotonically without overshoot
        LockShadeSpring entry = new LockShadeSpring();
        entry.startOffsetDecay(-0.08f, 0f, false);
        boolean entryDone = false;
        for (int i = 0; i < 120; i++) {
            if (entry.step(1f / 120f)) {
                entryDone = true;
                break;
            }
        }
        assertTrue(entryDone);
        assertEquals(0f, entry.value, 1e-4f);

        // Velocity-adaptive open spring settles strictly faster with higher positive release velocity
        LockShadeSpring slowOpen = new LockShadeSpring();
        slowOpen.snap(0.2f);
        slowOpen.retarget(1f, 0f);
        int slowOpenFrames = 0;
        while (slowOpenFrames < 240 && !slowOpen.step(1f / 120f)) slowOpenFrames++;

        LockShadeSpring fastOpen = new LockShadeSpring();
        fastOpen.snap(0.2f);
        fastOpen.retarget(1f, 4.0f);
        int fastOpenFrames = 0;
        while (fastOpenFrames < 240 && !fastOpen.step(1f / 120f)) fastOpenFrames++;
        assertTrue("fast open (" + fastOpenFrames + ") should finish faster than slow open (" + slowOpenFrames + ")",
                fastOpenFrames < slowOpenFrames);

        // Legacy EMA helper still clamps to [-11, 11]
        float v1 = LockShadeState.updateEmaVelocity(1.0f, 20f, 10L); // inst=2.0 -> 1.7
        assertEquals(1.7f, v1, 1e-4f);
        assertEquals(v1, LockShadeState.updateEmaVelocity(v1, 99f, 0L), 1e-4f);
        assertEquals(11f, LockShadeState.normalizeEmaVelocity(20f, 1000f), 1e-4f);
        assertEquals(-11f, LockShadeState.normalizeEmaVelocity(-20f, 1000f), 1e-4f);
    }

    @Test
    public void backdropCurtainStaticSigAndQuantizerIsolatePerFrameScale() {
        LockShadeConfig glass = LockShadeConfig.parse(
                "{\"coverScaleEnabled\":true,\"coverMaterial\":1,\"coverBlurRadius\":100,"
                        + "\"coverGlassBlurRadius\":20,\"coverRefractionRatio\":1.6}");
        LockShadeConfig blur = LockShadeConfig.parse(
                "{\"coverScaleEnabled\":true,\"coverMaterial\":0,\"coverBlurRadius\":100,"
                        + "\"coverGlassBlurRadius\":20,\"coverRefractionRatio\":1.6}");
        LockShadeConfig glassMoreRefraction = LockShadeConfig.parse(
                "{\"coverScaleEnabled\":true,\"coverMaterial\":1,\"coverBlurRadius\":100,"
                        + "\"coverGlassBlurRadius\":20,\"coverRefractionRatio\":2.1}");

        String sigA = LockShadeBackdrop.buildCurtainStaticSig(glass, 100, 20);
        String sigB = LockShadeBackdrop.buildCurtainStaticSig(glass, 100, 20);
        assertEquals(sigA, sigB);
        assertNotEquals(sigA, LockShadeBackdrop.buildCurtainStaticSig(blur, 100, 20));
        assertNotEquals(sigA, LockShadeBackdrop.buildCurtainStaticSig(glassMoreRefraction, 100, 20));
        assertEquals(5, LockShadeBackdrop.quantizeBlurScale(0.10f));
        assertEquals(44, LockShadeBackdrop.quantizeBlurScale(0.92f));
    }

    @Test
    public void softGlassCurtainBoundsAndRefractionParamsPreventShift() {
        assertEquals(0, LockShadeBackdrop.computeSoftGlassCurtainHeightPx(0f, 2400f));
        assertEquals(1200, LockShadeBackdrop.computeSoftGlassCurtainHeightPx(0.5f, 2400f));
        assertEquals(2400, LockShadeBackdrop.computeSoftGlassCurtainHeightPx(1.0f, 2400f));
        assertEquals(2400, LockShadeBackdrop.computeSoftGlassCurtainHeightPx(1.5f, 2400f));

        assertEquals(0f, LockShadeBackdrop.clampCurtainCornerPx(84f, 1080, 0), 1e-4f);
        assertEquals(25f, LockShadeBackdrop.clampCurtainCornerPx(84f, 1080, 50), 1e-4f);
        assertEquals(84f, LockShadeBackdrop.clampCurtainCornerPx(84f, 1080, 1200), 1e-4f);

        // BackdropHostLayout#onLayout preserves managed curtain height and clamps to host height.
        assertEquals(-1, LockShadeBackdrop.resolveCurtainLayoutBottomPx(-1, 2400));
        assertEquals(0, LockShadeBackdrop.resolveCurtainLayoutBottomPx(0, 2400));
        assertEquals(48, LockShadeBackdrop.resolveCurtainLayoutBottomPx(48, 2400));
        assertEquals(2400, LockShadeBackdrop.resolveCurtainLayoutBottomPx(2800, 2400));
        assertEquals(0, LockShadeBackdrop.resolveCurtainLayoutBottomPx(120, 0));

        // Static SDF max size follows host dimensions so per-frame curtain height changes don't re-upload MiGlass.
        assertEquals(2400, LockShadeBackdrop.resolveCurtainSdfMaxSizePx(2400, 600));
        assertEquals(1080, LockShadeBackdrop.resolveCurtainSdfMaxSizePx(1080, 1080));
        assertEquals(600, LockShadeBackdrop.resolveCurtainSdfMaxSizePx(0, 600));
        assertEquals(0, LockShadeBackdrop.resolveCurtainSdfMaxSizePx(0, -10));

        float[] base = new float[42];
        base[21] = 80f;
        base[22] = 1000f;
        base[24] = 0.8f;
        base[32] = 3.0f;

        float[] zero = LockShadeBackdrop.applyCurtainRefractionParams(base, 0f);
        assertNotNull(zero);
        assertEquals(0f, zero[21], 1e-4f);
        assertEquals(0f, zero[22], 1e-4f);
        assertEquals(0f, zero[24], 1e-4f);
        assertEquals(1.0f, zero[32], 1e-4f);
        // Base array must remain untouched
        assertEquals(80f, base[21], 1e-4f);
        assertEquals(0.8f, base[24], 1e-4f);
        assertEquals(3.0f, base[32], 1e-4f);

        float[] unit = LockShadeBackdrop.applyCurtainRefractionParams(base, 1.0f);
        assertEquals(80f, unit[21], 1e-4f);
        assertEquals(1000f, unit[22], 1e-4f);
        assertEquals(0.8f, unit[24], 1e-4f);
        assertEquals(3.0f, unit[32], 1e-4f);

        float[] boosted = LockShadeBackdrop.applyCurtainRefractionParams(base, 1.5f);
        assertEquals(120f, boosted[21], 1e-4f);
        assertEquals(1500f, boosted[22], 1e-4f);
        assertEquals(1.2f, boosted[24], 1e-4f);
        assertEquals(4.0f, boosted[32], 1e-4f);
    }

    private static class BaseHostFixture {
        @SuppressWarnings("unused")
        private int superCounter = 7;
    }

    private static final class ChildHostFixture extends BaseHostFixture {
        @SuppressWarnings("unused")
        private float alphaRatio = 0.5f;
    }

    @Test
    public void reflectionFieldCacheResolvesSuperclassCachesMissesAndClears() {
        LockShadeReflection.clearCache();
        ChildHostFixture fixture = new ChildHostFixture();
        Field f1 = LockShadeReflection.findField(ChildHostFixture.class, "superCounter");
        Field f2 = LockShadeReflection.findField(ChildHostFixture.class, "superCounter");
        assertNotNull(f1);
        assertSame(f1, f2);
        assertTrue(LockShadeReflection.setInt(fixture, "superCounter", 42));
        assertEquals(42, LockShadeReflection.getInt(fixture, "superCounter").intValue());
        assertTrue(LockShadeReflection.setFloat(fixture, "alphaRatio", 0.75f));
        assertEquals(0.75f, LockShadeReflection.getFloat(fixture, "alphaRatio"), 1e-4f);
        assertNull(LockShadeReflection.findField(ChildHostFixture.class, "doesNotExist"));
        assertNull(LockShadeReflection.findField(ChildHostFixture.class, "doesNotExist"));
        LockShadeReflection.clearCache();
        assertNotNull(LockShadeReflection.findField(ChildHostFixture.class, "superCounter"));
    }

    @Test
    public void preDrawSnapGuardVisibilityCurtainUnderBlurAndMiGlassPolicyHold() {
        // Immediate up-swipe interrupts settling to PULLING with pullCapturing=false; UI must follow finger, not snap to 0.
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.PULLING, false, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.DISMISSING, false, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.SETTLING_OPEN, false, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.OPEN, true, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.OPEN, false, true));
        assertTrue(com.os4.musiccover.shade.LockShadeController.shouldSnapOpenInPreDraw(
                LockShadeState.OPEN, false, false));

        // Curtain and unused under-blur layers hide completely at settled OPEN / zero blur radius.
        assertTrue(LockShadeBackdrop.shouldHideCurtain(0f));
        assertTrue(LockShadeBackdrop.shouldHideCurtain(0.0005f));
        assertFalse(LockShadeBackdrop.shouldHideCurtain(0.25f));
        assertTrue(LockShadeBackdrop.shouldHideUnderBlur(true, 0, 20));
        assertTrue(LockShadeBackdrop.shouldHideUnderBlur(false, 80, 20));
        assertTrue(LockShadeBackdrop.shouldHideUnderBlur(true, 80, 0));
        assertFalse(LockShadeBackdrop.shouldHideUnderBlur(true, 80, 20));

        // HyperLight's MiGlassCompat adjustments stay untouched when LOCK_GLASS_UNLOCKED is off.
        assertFalse(com.os4.musiccover.shade.LockShadeMaterial.shouldOverrideMiGlassCompat(
                false, 0));
        assertFalse(com.os4.musiccover.shade.LockShadeMaterial.shouldOverrideMiGlassCompat(
                true, 4));
        assertTrue(com.os4.musiccover.shade.LockShadeMaterial.shouldOverrideMiGlassCompat(
                true, 0));
    }

    @Test
    public void materialLockscreenTagLiveBlurCheckRadiusAndBlurProviderGuardHold() {
        assertTrue(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(true, false, true));
        assertFalse(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(false, false, true));
        assertFalse(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(true, true, true));
        assertFalse(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(true, false, false));
        assertTrue(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(true, false, false, true));
        assertFalse(LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(true, false, true, true));

        assertTrue(LockShadeMaterial.isContainerBlurLive(120, 1, true));
        assertFalse(LockShadeMaterial.isContainerBlurLive(0, 1, true));
        assertFalse(LockShadeMaterial.isContainerBlurLive(120, 0, true));
        assertFalse(LockShadeMaterial.isContainerBlurLive(120, 1, false));

        assertEquals(120, LockShadeMaterial.selectContainerBlurRadius(120, 300, 3f));
        assertEquals(300, LockShadeMaterial.selectContainerBlurRadius(0, 300, 3f));
        assertEquals(102, LockShadeMaterial.selectContainerBlurRadius(-1, -1, 3f));

        assertTrue(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setEnabled", Boolean.FALSE));
        assertTrue(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setPassBlur", Boolean.FALSE));
        assertTrue(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setBlurRatio", 0f));
        assertTrue(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setBlurRatio", 0.5f));
        assertTrue(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "applyGlassBlurBlurRatio", null));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setEnabled", Boolean.TRUE));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setPassBlur", Boolean.TRUE));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "setBlurRatio", 1.0f));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, "updateMaxRadius", 120));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(false, true, "setEnabled", Boolean.FALSE));
        assertFalse(LockShadeMaterial.shouldBlockBlurProviderZeroing(true, false, "setEnabled", Boolean.FALSE));
    }

    @Test
    public void keyguardEffectRedirectMappingAndFallbackContextPolicyHold() {
        assertEquals("NotificationRowGlassOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowGlassEffect", false));
        assertEquals("NotificationRowGlassOnKeyguardLightWallPaperEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowGlassEffect", true));
        assertEquals("NotificationRowBlurOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowBlurEffect", false));
        assertEquals("FocusNotificationGlassOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("FocusNotificationGlassEffect", false));
        assertEquals("FocusNotificationGlassOnKeyguardLightWallPaperEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("FocusNotificationGlassEffect", true));
        assertEquals("FocusNotificationBlurOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("FocusNotificationBlurEffect", false));
        assertEquals("MediaViewGlassOnKeyguardLightWallPaperEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("MediaViewGlassEffect", true));
        assertEquals("MediaViewBlurOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("MediaViewBlurEffect", true));
        assertEquals("GroupCollapseButtonGlassOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("GroupCollapseButtonGlassEffect", false));
        assertNull(LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowGlassOnKeyguardEffect", false));
        assertNull(LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowGlassFullAodEffect", false));
        assertNull(LockShadeMaterial.keyguardEffectForUnlocked("NotificationRowNormalEffect", false));
        assertNull(LockShadeMaterial.keyguardEffectForUnlocked("FocusNotificationGlassCustomBgEffect", false));

        assertTrue(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                true, false, false, false, 0, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                true, false, false, false, 1, "NotificationRowBlurEffect"));
        assertFalse(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                true, false, true, false, 0, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                true, true, false, false, 0, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                false, false, false, false, 0, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                true, false, false, true, 0, "NotificationRowGlassEffect"));

        assertFalse(LockShadeMaterial.shouldForceDarkFallbackContext(false, LockShadeMaterial.STYLE_GLASS));
        assertFalse(LockShadeMaterial.shouldForceDarkFallbackContext(true, LockShadeMaterial.STYLE_BLUR));
        assertTrue(LockShadeMaterial.shouldForceDarkFallbackContext(true, LockShadeMaterial.STYLE_GLASS));

        assertTrue(LockShadeMaterial.shouldUseLightEffectContext(true, true));
        assertFalse(LockShadeMaterial.shouldUseLightEffectContext(true, false));
        assertFalse(LockShadeMaterial.shouldUseLightEffectContext(false, true));
        assertFalse(LockShadeMaterial.shouldUseLightEffectContext(false, false));

        assertEquals("NotificationRowGlassOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("HeadsUpNotificationGlassEffect", false));
        assertEquals("NotificationRowGlassOnKeyguardLightWallPaperEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("HeadsUpNotificationGlassEffect", true));
        assertEquals("NotificationRowGlassOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("HeadsUpNotificationGlassDarkEffect", false));
        assertEquals("NotificationRowGlassOnKeyguardLightWallPaperEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("HeadsUpNotificationGlassDarkEffect", true));
        assertEquals("NotificationRowBlurOnKeyguardEffect",
                LockShadeMaterial.keyguardEffectForUnlocked("HeadsUpNotificationBlurEffect", false));
    }

    @Test
    public void darkUnlockedGlassCorrectionLivePreservationAndBlurProviderScopingHold() {
        assertTrue(LockShadeMaterial.shouldPreserveLiveDressedRow(false, null, true));
        assertFalse(LockShadeMaterial.shouldPreserveLiveDressedRow(false, null, false));
        assertFalse(LockShadeMaterial.shouldPreserveLiveDressedRow(true, null, true));
        assertFalse(LockShadeMaterial.shouldPreserveLiveDressedRow(false, "NotificationRowNormalEffect", true));

        float[] unlockedNormal = {0.67f, 0.16f};
        float[] unlockedFocusNormal = {0.60f, 0.22f};
        float[] keyguardGlass = {0.0f, 2.0f};
        float[] fullAodGlass = {0.9f, 0.7f};
        float[] brightCustomGlass = {0.5f, 1.0f};

        assertTrue(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(unlockedNormal));
        assertTrue(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(unlockedFocusNormal));
        assertFalse(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(keyguardGlass));
        assertFalse(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(fullAodGlass));
        assertFalse(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(brightCustomGlass));
        assertFalse(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(null));
        assertFalse(LockShadeMaterial.looksLikeUnlockedDarkGlassParams(new float[]{0.67f}));

        assertTrue(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(false, 0, unlockedNormal));
        assertTrue(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(false, 2, unlockedFocusNormal));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(true, 0, unlockedNormal));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(false, 4, unlockedNormal));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(false, 0, keyguardGlass));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(false, 0, fullAodGlass));

        // Cooperate with HyperLight NotificationGlassUnifyHook: do not overwrite when live keyguard
        // array is unified to 0.67/0.16; only correct native 0.67/0.16 when live keyguard is bright.
        assertTrue(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(
                false, 0, unlockedNormal, new float[]{0.25f, 0.80f}));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(
                false, 0, unlockedNormal, unlockedNormal.clone()));
        assertFalse(LockShadeMaterial.shouldCorrectDarkGlassToKeyguard(
                false, 0, unlockedNormal, null));

        // getFixUiModeContext receives true when LockShade is active (unless real lockscreen or unlocked glass).
        assertTrue(LockShadeMaterial.shouldForceKeyguardFixContext(true, false, false, Boolean.FALSE));
        assertFalse(LockShadeMaterial.shouldForceKeyguardFixContext(true, false, false, Boolean.TRUE));
        assertFalse(LockShadeMaterial.shouldForceKeyguardFixContext(true, false, false, null));
        assertFalse(LockShadeMaterial.shouldForceKeyguardFixContext(true, false, true, Boolean.FALSE));
        assertFalse(LockShadeMaterial.shouldForceKeyguardFixContext(true, true, false, Boolean.FALSE));
        assertFalse(LockShadeMaterial.shouldForceKeyguardFixContext(false, false, false, Boolean.FALSE));

        // Post-HyperLight View.setMiGlass classifier: record tuned clone, block stale unlocked bypass, allow clear/native.
        float[] rawIn = {0.67f, 0.16f};
        float[] hlTuned = {0.67f, 0.16f};
        float[] staleDarkReplay = {0.67f, 0.15f};
        assertEquals(LockShadeMaterial.VIEW_GLASS_RECORD_HL_MODIFIED,
                LockShadeMaterial.classifyPostHyperLightViewGlass(rawIn, hlTuned, 5L, -1L, null));
        assertEquals(LockShadeMaterial.VIEW_GLASS_BLOCK_STALE_BYPASS,
                LockShadeMaterial.classifyPostHyperLightViewGlass(
                        staleDarkReplay, staleDarkReplay, 5L, 5L, hlTuned));
        assertEquals(LockShadeMaterial.VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifyPostHyperLightViewGlass(rawIn, rawIn, 5L, -1L, null));
        assertEquals(LockShadeMaterial.VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifyPostHyperLightViewGlass(
                        staleDarkReplay, staleDarkReplay, 6L, 5L, hlTuned));
        assertEquals(LockShadeMaterial.VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifyPostHyperLightViewGlass(
                        hlTuned, hlTuned, 5L, 5L, new float[]{0.67f, 0.16f}));
        assertEquals(LockShadeMaterial.VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifyPostHyperLightViewGlass(rawIn, null, 5L, 5L, hlTuned));

        assertTrue(LockShadeMaterial.shouldAcceptBlurProviderGlassRadii(44, 545));
        assertFalse(LockShadeMaterial.shouldAcceptBlurProviderGlassRadii(100, 100));
        assertFalse(LockShadeMaterial.shouldAcceptBlurProviderGlassRadii(0, 545));
        assertFalse(LockShadeMaterial.shouldAcceptBlurProviderGlassRadii(100, 44));

        assertTrue(LockShadeMaterial.shouldAcceptBlurProviderContainerRadius(true, 300, 120));
        assertTrue(LockShadeMaterial.shouldAcceptBlurProviderContainerRadius(false, 300, -1));
        assertTrue(LockShadeMaterial.shouldAcceptBlurProviderContainerRadius(false, 120, 300));
        assertFalse(LockShadeMaterial.shouldAcceptBlurProviderContainerRadius(false, 300, 120));
        assertFalse(LockShadeMaterial.shouldAcceptBlurProviderContainerRadius(false, 0, -1));
    }

    @Test
    public void settleDurationPredictionAndAdaptiveWallpaperRevealHold() {
        // Early release (p=0.15) takes strictly longer to settle than late release (p=0.80),
        // and estimated duration closely matches actual 120Hz stepping without mutating spring state.
        LockShadeSpring early = new LockShadeSpring();
        early.snap(0.15f);
        early.retarget(1f, 0.2f);
        float earlyEst = early.estimateSettleDurationSeconds();
        assertEquals(0.15f, early.value, 1e-5f); // estimate must not mutate live spring

        int earlyFrames = 0;
        while (earlyFrames < 360 && !early.step(1f / 120f)) earlyFrames++;
        float earlyActual = earlyFrames / 120f;
        assertTrue("earlyEst (" + earlyEst + ") should be close to actual (" + earlyActual + ")",
                Math.abs(earlyEst - earlyActual) <= (2f / 120f));

        LockShadeSpring late = new LockShadeSpring();
        late.snap(0.80f);
        late.retarget(1f, 0.2f);
        float lateEst = late.estimateSettleDurationSeconds();
        assertTrue("early release (" + earlyEst + "s) should settle slower than late release (" + lateEst + "s)",
                earlyEst > lateEst);
        assertTrue("late release should still have positive settle duration", lateEst > 0.05f);

        // Faster downward fling from same release point settles faster than gentle release.
        LockShadeSpring fast = new LockShadeSpring();
        fast.snap(0.15f);
        fast.retarget(1f, 3.5f);
        float fastEst = fast.estimateSettleDurationSeconds();
        assertTrue("fast fling (" + fastEst + "s) should settle faster than gentle release (" + earlyEst + "s)",
                fastEst < earlyEst);

        // At the same elapsed time (e.g. 0.12s), late release fades wallpaper in faster than early release.
        float earlyAt120ms = LockShadeState.settleRevealAlpha(0f, 0.12f, earlyEst);
        float lateAt120ms = LockShadeState.settleRevealAlpha(0f, 0.12f, lateEst);
        assertTrue("late release (" + lateAt120ms + ") should reveal faster than early release (" + earlyAt120ms + ")",
                lateAt120ms > earlyAt120ms);

        // Boundary values: starts at startAlpha, reaches 1.0 exactly at duration, handles mid-flight catch.
        assertEquals(0f, LockShadeState.settleRevealAlpha(0f, 0f, earlyEst), 1e-4f);
        assertEquals(1f, LockShadeState.settleRevealAlpha(0f, earlyEst, earlyEst), 1e-4f);
        assertEquals(0.40f, LockShadeState.settleRevealAlpha(0.40f, 0f, earlyEst), 1e-4f);
        assertEquals(1f, LockShadeState.settleRevealAlpha(0.40f, earlyEst, earlyEst), 1e-4f);
        assertEquals(1f, LockShadeState.settleRevealAlpha(0f, 0f, 0f), 1e-4f);

        // Close fade stays 0 if never revealed, and smoothly fades to 0 if interrupted after partial reveal.
        assertEquals(0f, LockShadeState.settleCloseFadeAlpha(0f, 0.05f, 0.30f), 1e-4f);
        assertEquals(0.50f, LockShadeState.settleCloseFadeAlpha(0.50f, 0f, 0.30f), 1e-4f);
        assertEquals(0.25f, LockShadeState.settleCloseFadeAlpha(0.50f, 0.15f, 0.30f), 1e-3f);
        assertEquals(0f, LockShadeState.settleCloseFadeAlpha(0.50f, 0.30f, 0.30f), 1e-4f);

        // Curtain stays fully opaque (1.0) during drag (wallpaperAlpha == 0) and fades cleanly to 0 at 1.0.
        assertEquals(1f, LockShadeState.curtainAlphaForReveal(0f), 1e-4f);
        assertEquals(1f, LockShadeState.curtainAlphaForReveal(0.35f), 1e-4f);
        float midCurtain = LockShadeState.curtainAlphaForReveal(0.675f);
        assertEquals(0.5f, midCurtain, 1e-2f);
        assertEquals(0f, LockShadeState.curtainAlphaForReveal(1f), 1e-4f);

        // Post-arrival OPEN curtain fade-out smoothly decays from startAlpha to 0 over OPEN_CURTAIN_FADE_OUT_SEC.
        assertEquals(1f, LockShadeState.openCurtainFadeOutAlpha(1f, 0f), 1e-4f);
        assertEquals(0.5f, LockShadeState.openCurtainFadeOutAlpha(1f, LockShadeState.OPEN_CURTAIN_FADE_OUT_SEC * 0.5f), 1e-3f);
        assertEquals(0f, LockShadeState.openCurtainFadeOutAlpha(1f, LockShadeState.OPEN_CURTAIN_FADE_OUT_SEC), 1e-4f);
        assertEquals(0f, LockShadeState.openCurtainFadeOutAlpha(0f, 0f), 1e-4f);

        // Upward dismiss snaps the glass curtain in rapidly (0 at 1.0 -> 1.0 by 0.94) rather than slowly fading.
        assertEquals(0f, LockShadeState.dismissCurtainAlpha(1.0f), 1e-4f);
        assertEquals(0.5f, LockShadeState.dismissCurtainAlpha(0.97f), 1e-2f);
        assertEquals(1f, LockShadeState.dismissCurtainAlpha(0.94f), 1e-4f);
        assertEquals(1f, LockShadeState.dismissCurtainAlpha(0.50f), 1e-4f);

        // Upward dismiss fades wallpaper out faster (1.0 at 1.0 -> 0.0 by 0.75) and caps close settle fade.
        assertEquals(1f, LockShadeState.dismissWallpaperFadeAlpha(1.0f), 1e-4f);
        assertEquals(0.5f, LockShadeState.dismissWallpaperFadeAlpha(0.875f), 1e-2f);
        assertEquals(0f, LockShadeState.dismissWallpaperFadeAlpha(0.75f), 1e-4f);
        assertEquals(0f, LockShadeState.dismissWallpaperFadeAlpha(0.50f), 1e-4f);
        assertEquals(0.08f, LockShadeState.settleCloseWallpaperDuration(0.20f), 1e-4f);
        assertEquals(LockShadeState.SETTLE_CLOSE_WALLPAPER_MAX_SEC,
                LockShadeState.settleCloseWallpaperDuration(0.50f), 1e-4f);

        // Mid-flight catch reverse fade-out: zero jump at/above anchor, smooth fade to 0 on upward motion.
        assertEquals(0.60f, LockShadeState.catchReverseFadeAlpha(0.70f, 0.70f, 0.60f), 1e-4f);
        assertEquals(0.60f, LockShadeState.catchReverseFadeAlpha(0.76f, 0.70f, 0.60f), 1e-4f);
        assertEquals(0.30f, LockShadeState.catchReverseFadeAlpha(0.575f, 0.70f, 0.60f), 1e-3f);
        assertEquals(0f, LockShadeState.catchReverseFadeAlpha(0.45f, 0.70f, 0.60f), 1e-4f);
        assertEquals(0f, LockShadeState.catchReverseFadeAlpha(0.20f, 0.70f, 0.60f), 1e-4f);
        // Low-progress catch (< 0.25) smoothly fades over [0, anchorProgress] and hits 0 at closed.
        assertEquals(0.40f, LockShadeState.catchReverseFadeAlpha(0.16f, 0.16f, 0.40f), 1e-4f);
        assertEquals(0.20f, LockShadeState.catchReverseFadeAlpha(0.08f, 0.16f, 0.40f), 1e-3f);
        assertEquals(0f, LockShadeState.catchReverseFadeAlpha(0f, 0.16f, 0.40f), 1e-4f);
        assertEquals(0f, LockShadeState.catchReverseFadeAlpha(0.50f, 0.70f, 0f), 1e-4f);
        assertEquals(0f, LockShadeState.catchReverseFadeAlpha(0f, 0f, 0.50f), 1e-4f);
    }

    @Test
    public void controlCenterAppearingPrefersAppearanceOverStaleVisibility() {
        // Control Center closing animation: appearance is already false while view/expanded stay true.
        assertFalse(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                Boolean.FALSE, true, true));
        assertFalse(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                Boolean.FALSE, true, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                Boolean.FALSE, false, true));

        // Control Center actively opening/open: appearance is true even if view isn't visible yet.
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                Boolean.TRUE, false, false));
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                Boolean.TRUE, true, true));

        // Reflection unavailable: falls back to legacy viewShown || expanded.
        assertFalse(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                null, false, false));
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                null, true, false));
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterAppearing(
                null, false, true));
    }

    @Test
    public void classicBlurStyleCurvesFadeDesktopBySeventyPercentAndFocusWallpaper() {
        // Wallpaper alpha reaches 1.0 by 70% pull progress (default classicFadeEndPercent).
        assertEquals(0f, LockShadeState.classicWallpaperAlpha(0f, 70), 1e-4f);
        assertEquals(0.5f, LockShadeState.classicWallpaperAlpha(0.35f, 70), 1e-3f);
        assertEquals(1f, LockShadeState.classicWallpaperAlpha(0.70f, 70), 1e-4f);
        assertEquals(1f, LockShadeState.classicWallpaperAlpha(1.0f, 70), 1e-4f);

        // Desktop mask blur ramps up quickly from 0, respects switchFade, and stays bounded.
        assertEquals(0, LockShadeState.classicDesktopBlurRadius(0f, 90, 1f));
        int earlyBlur = LockShadeState.classicDesktopBlurRadius(0.15f, 90, 1f);
        int fullBlur = LockShadeState.classicDesktopBlurRadius(0.40f, 90, 1f);
        assertTrue("early blur should be positive: " + earlyBlur, earlyBlur > 0);
        assertEquals(90, fullBlur);
        assertEquals(0, LockShadeState.classicDesktopBlurRadius(0.40f, 90, 0f));

        // Wallpaper transitional blur is active during pull and clears to 0 before full open.
        assertEquals(0f, LockShadeState.classicWallpaperBlurRadius(0f, 36, 1f), 1e-4f);
        assertEquals(36f, LockShadeState.classicWallpaperBlurRadius(0.20f, 36, 1f), 1e-4f);
        float midWpBlur = LockShadeState.classicWallpaperBlurRadius(0.60f, 36, 1f);
        assertTrue("mid wallpaper blur should be between 0 and 36: " + midWpBlur,
                midWpBlur > 0f && midWpBlur < 36f);
        assertEquals(0f, LockShadeState.classicWallpaperBlurRadius(0.95f, 36, 1f), 1e-4f);
        assertEquals(0f, LockShadeState.classicWallpaperBlurRadius(1.0f, 36, 1f), 1e-4f);

        // Shared integer reveal bottom aligns mask and clipped wallpaper.
        assertEquals(0, LockShadeState.classicRevealBottomPx(0f, 2400));
        assertEquals(1440, LockShadeState.classicRevealBottomPx(0.60f, 2400));
        assertEquals(2400, LockShadeState.classicRevealBottomPx(1.0f, 2400));
    }

    @Test
    public void smoothnessHotPathPoliciesGuardPerFrameWork() {
        // Deferring drag apply during entry/catch offset spring avoids double applyProgress per vsync.
        assertTrue(com.os4.musiccover.shade.LockShadeController.shouldDeferDragApplyToFrame(true, true, true));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldDeferDragApplyToFrame(false, true, true));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldDeferDragApplyToFrame(true, false, true));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldDeferDragApplyToFrame(true, true, false));

        // BlurProvider radii sampling stops once NC container + glass radii are observed, except on updateMaxRadius.
        assertTrue(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "updateMaxRadius", false, 120, true, 44, 545));
        assertFalse(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "setBlurRatio", true, 120, true, 44, 545));
        assertFalse(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "setBlurRatio", false, 120, true, 44, 545));
        // Non-NC provider seen first must still allow NC provider to override observed container radius.
        assertTrue(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "setBlurRatio", true, 300, false, 44, 545));
        assertFalse(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "setBlurRatio", false, 300, false, 44, 545));
        assertTrue(com.os4.musiccover.shade.LockShadeMaterial.shouldSampleBlurProviderRadii(
                "setBlurRatio", false, -1, false, 44, 545));

        // StackScrollAlgorithm StateFlow index check runs on switch boundary / post-switch, not every drag frame.
        assertFalse(com.os4.musiccover.shade.LockShadeHooks.shouldForceLayoutIndexFlowCheck(false, false));
        assertTrue(com.os4.musiccover.shade.LockShadeHooks.shouldForceLayoutIndexFlowCheck(true, false));
        assertTrue(com.os4.musiccover.shade.LockShadeHooks.shouldForceLayoutIndexFlowCheck(false, true));

        // Classic wallpaper RenderEffect quantization snaps <0.5px to 0 and quantizes to 2px steps.
        assertEquals(0, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(0f));
        assertEquals(0, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(0.49f));
        assertEquals(0, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(Float.NaN));
        assertEquals(2, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(0.6f));
        assertEquals(18, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(17.8f));
        assertEquals(36, com.os4.musiccover.shade.LockShadeBackdrop.quantizeWallpaperBlurPx(36f));
    }

    @Test
    public void stockNotificationExpandAnimSuppressionAndPreDrawMaintenancePolicies() {
        // Stock panel expand/appear/stretch/blur animators are suppressed only while built-in
        // LockShade is actively spoofing an unlocked keyguard and not restoring or yielding to CC.
        assertTrue(LockShadeState.shouldSuppressStockPanelAnim(false, true, false, false, false, false));
        assertTrue(LockShadeState.shouldSuppressStockPanelAnim(false, true, false, false, true, true));
        assertFalse(LockShadeState.shouldSuppressStockPanelAnim(true, true, false, false, false, false));
        assertFalse(LockShadeState.shouldSuppressStockPanelAnim(false, false, false, false, false, false));
        assertFalse(LockShadeState.shouldSuppressStockPanelAnim(false, true, true, false, false, false));
        assertFalse(LockShadeState.shouldSuppressStockPanelAnim(false, true, false, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockPanelAnim(false, true, false, false, true, false));

        // Stack entry transitions (topPadding / Folme scroll / numState fade) snap during pull/settle
        // but stay animated once OPEN so interactive scroll, group expand, and swipe dismiss work naturally.
        assertTrue(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.PULLING, true, false, false));
        assertTrue(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.SETTLING_OPEN, true, false, false));
        assertTrue(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.SETTLING_CLOSE, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.OPEN, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.DISMISSING, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.IDLE, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.ARMED, true, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.PULLING, false, false, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.PULLING, true, true, false));
        assertFalse(LockShadeState.shouldSuppressStockStackEntryAnim(LockShadeState.PULLING, true, false, true));

        // ShadeSwitchControllerImpl$notification$1#setTriggerAppeared snaps unless horizontally switching CC.
        assertTrue(LockShadeState.shouldSuppressSwitchTriggerAnim(true, false, false));
        assertFalse(LockShadeState.shouldSuppressSwitchTriggerAnim(false, false, false));
        assertFalse(LockShadeState.shouldSuppressSwitchTriggerAnim(true, true, false));
        assertFalse(LockShadeState.shouldSuppressSwitchTriggerAnim(true, false, true));

        // Heavy PreDraw maintenance is gated exclusively to settled OPEN.
        assertTrue(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.OPEN));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.IDLE));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.ARMED));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.PULLING));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.SETTLING_OPEN));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.SETTLING_CLOSE));
        assertFalse(LockShadeState.shouldRunHeavyPreDrawMaintenance(LockShadeState.DISMISSING));

        // MiuiPanelAnimValueObjectImpl neutral state matches STATE_PANEL_APPEARED (1f) +
        // STATE_EXPAND_INIT/STATE_SLIDE_IN (0f); STATE_PANEL_HIDDEN (0f) is non-neutral.
        assertFalse(com.os4.musiccover.shade.LockShadeController.isPanelAnimNonNeutral(
                false, false, 1f, 1f, 1f, 1f, 0f, 0f, 0f));
        assertTrue(com.os4.musiccover.shade.LockShadeController.isPanelAnimNonNeutral(
                false, false, 1f, 1f, 0f, 0f, 0f, 0f, 0f));
        assertTrue(com.os4.musiccover.shade.LockShadeController.isPanelAnimNonNeutral(
                false, false, 1f, 1f, 1f, 1f, -40f, 0f, 0f));
        assertTrue(com.os4.musiccover.shade.LockShadeController.isPanelAnimNonNeutral(
                false, false, 1f, 1f, 1f, 1f, 0f, 24f, 0f));
        assertTrue(com.os4.musiccover.shade.LockShadeController.isPanelAnimNonNeutral(
                true, false, 1f, 1f, 1f, 1f, 0f, 0f, 0f));

        // Suppressed OverScroller.startFolmeScroll snaps ownScrollY to startY + dy.
        assertEquals(360, com.os4.musiccover.shade.LockShadeHooks.resolveFolmeScrollTargetY(0, 360));
        assertEquals(120, com.os4.musiccover.shade.LockShadeHooks.resolveFolmeScrollTargetY(360, -240));
    }

    @Test
    public void topRightCcPullConfigHitZoneAndOverlayExitPolicy() {
        // Default keeps legacy horizontal NC-CC swipe; JSON round-trips topRightCcPull cleanly.
        assertFalse(LockShadeConfig.DEFAULT.topRightCcPull);
        LockShadeConfig enabledCfg = new LockShadeConfig(
                false, 1.2f, 50, LockShadeConfig.MATERIAL_SOFT_GLASS, 100, 40, 1.5f,
                LockShadeConfig.BG_SYSTEM, false, 0, false, true,
                LockShadeConfig.STYLE_SOFT_GLASS,
                LockShadeConfig.DEFAULT_CLASSIC_DESKTOP_BLUR,
                LockShadeConfig.DEFAULT_CLASSIC_WALLPAPER_BLUR,
                LockShadeConfig.DEFAULT_CLASSIC_FADE_END_PERCENT,
                true);
        LockShadeConfig parsed = LockShadeConfig.parse(enabledCfg.toJson());
        assertTrue(parsed.topRightCcPull);
        assertEquals(enabledCfg, parsed);

        // Missing field in older persisted JSON defaults to false.
        assertFalse(LockShadeConfig.parse("{\"shadeStyle\":1}").topRightCcPull);

        // Top-right pull-down mode keeps LockShade alive under Control Center (lockscreen-like).
        assertFalse(LockShadeState.shouldExitLockShadeOnControlCenter(true, false, true));
        assertFalse(LockShadeState.shouldExitLockShadeOnControlCenter(true, true, true));
        assertFalse(LockShadeState.shouldExitLockShadeOnControlCenter(true, false, false));
        // Legacy horizontal mode still exits LockShade when CC appears outside an active switch.
        assertTrue(LockShadeState.shouldExitLockShadeOnControlCenter(false, false, true));
        assertFalse(LockShadeState.shouldExitLockShadeOnControlCenter(false, true, true));
        assertFalse(LockShadeState.shouldExitLockShadeOnControlCenter(false, false, false));

        // Top-right hit zone (LTR: right half within topZoneHeightPx; RTL: left half).
        assertTrue(LockShadeTouch.isPointInTopRightCcPullZone(900f, 40f, 1080, 120, 0, 0, false, true));
        assertTrue(LockShadeTouch.isPointInTopRightCcPullZone(540f, 120f, 1080, 120, 0, 0, false, true));
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(539f, 40f, 1080, 120, 0, 0, false, true));
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(900f, 121f, 1080, 120, 0, 0, false, true));
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(900f, -1f, 1080, 120, 0, 0, false, true));
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(900f, 40f, 1080, 120, 0, 0, false, false));
        // Safe inset right excludes edge cutout/bezel.
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(1060f, 40f, 1080, 120, 0, 30, false, true));
        // RTL mirrors to top-left half.
        assertTrue(LockShadeTouch.isPointInTopRightCcPullZone(200f, 40f, 1080, 120, 0, 0, true, true));
        assertFalse(LockShadeTouch.isPointInTopRightCcPullZone(900f, 40f, 1080, 120, 0, 0, true, true));

        // Overlaid CC stays active through closing animation even after appearance turns false.
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterVisibleOrAnimating(
                Boolean.TRUE, Boolean.FALSE, 0.4f, 0.3f, true));
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterVisibleOrAnimating(
                Boolean.FALSE, Boolean.FALSE, 0.05f, 0.0f, false));
        assertTrue(com.os4.musiccover.shade.LockShadeController.resolveControlCenterVisibleOrAnimating(
                Boolean.FALSE, Boolean.FALSE, 0.0f, 0.05f, false));
        assertFalse(com.os4.musiccover.shade.LockShadeController.resolveControlCenterVisibleOrAnimating(
                Boolean.FALSE, Boolean.FALSE, 0.0f, 0.0f, false));
    }

    private interface ReflectionFixtureIface {
        default String defaultPing() {
            return "iface-ok";
        }
    }

    private static class ReflectionFixtureBase implements ReflectionFixtureIface {
        private int secretZero() {
            return 42;
        }

        private float widenedFloat(float v) {
            return v * 2f;
        }
    }

    private static final class ReflectionFixtureSub extends ReflectionFixtureBase {
        boolean flag;

        private boolean setFlag(boolean v) {
            flag = v;
            return v;
        }

        private int measureChars(CharSequence cs) {
            return cs.length();
        }

        private int sumTwo(int a, int b) {
            return a + b;
        }
    }

    @Test
    public void reflectionMethodCacheResolvesZeroSingleMultiAndClearsCleanly() throws Exception {
        com.os4.musiccover.shade.LockShadeReflection.clearCache();
        ReflectionFixtureSub target = new ReflectionFixtureSub();

        // Zero-arg superclass private method + interface default method + repeated cache hit.
        assertEquals(42, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "secretZero"));
        assertEquals(42, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "secretZero"));
        assertEquals("iface-ok", com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "defaultPing"));

        // Single-arg primitive unboxing (Boolean -> boolean), numeric widening (Integer -> float),
        // and assignable interface parameter (String -> CharSequence).
        assertEquals(Boolean.TRUE,
                com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "setFlag", Boolean.TRUE));
        assertTrue(target.flag);
        assertEquals(10f,
                ((Float) com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "widenedFloat", 5)),
                1e-4f);
        assertEquals(5, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "measureChars", "hello"));

        // Negative cache miss returns null cleanly without throwing.
        assertEquals(null, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "doesNotExist"));
        assertEquals(null, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "doesNotExist", 1));

        // Multi-arg findMethod caches and returns exact Method instance on repeat lookups.
        java.lang.reflect.Method m1 = com.os4.musiccover.shade.LockShadeReflection.findMethod(
                ReflectionFixtureSub.class, "sumTwo", int.class, int.class);
        java.lang.reflect.Method m2 = com.os4.musiccover.shade.LockShadeReflection.findMethod(
                ReflectionFixtureSub.class, "sumTwo", int.class, int.class);
        assertTrue(m1 != null && m1 == m2);
        assertEquals(7, m1.invoke(target, 3, 4));

        com.os4.musiccover.shade.LockShadeReflection.clearCache();
        assertEquals(42, com.os4.musiccover.shade.LockShadeReflection.callOrNull(target, "secretZero"));
    }

    @Test
    public void packedRowMaterialSignaturesAreDistinctAcrossModesAndKinds() {
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        int[] styles = {LockShadeMaterial.STYLE_NONE, LockShadeMaterial.STYLE_BLUR, LockShadeMaterial.STYLE_GLASS};
        int[] uiModes = {-1, 0x00, 0x10, 0x20};
        int[] kinds = {0, 1, 2, 3, 4};
        for (int s : styles) {
            for (int vm = 0; vm <= 1; vm++) {
                for (int ui : uiModes) {
                    for (int k : kinds) {
                        int packed = LockShadeMaterial.packRowMaterialSig(s, vm, ui, k, 0);
                        assertTrue("collision for style=" + s + " vm=" + vm + " ui=" + ui + " k=" + k,
                                seen.add(packed));
                    }
                }
            }
        }
    }

    @Test
    public void opaqueDimCullingPolicyHidesDimUnderFullWallpaper() {
        assertTrue(LockShadeBackdrop.shouldHideDimUnderOpaqueWallpaper(true, 1f));
        assertTrue(LockShadeBackdrop.shouldHideDimUnderOpaqueWallpaper(true, 0.9995f));
        assertFalse(LockShadeBackdrop.shouldHideDimUnderOpaqueWallpaper(true, 0.95f));
        assertFalse(LockShadeBackdrop.shouldHideDimUnderOpaqueWallpaper(false, 1f));
    }

    @Test
    public void sfgApiViewGlassGuardAndDarkBaseCorrectionWorkAsExpected() {
        float[] sfgTuned = new float[42];
        sfgTuned[0] = 0.67f;
        sfgTuned[34] = 0.48f;
        float[] staleDarkReplay = new float[42];
        staleDarkReplay[0] = 0.67f;
        staleDarkReplay[34] = 0.0f;

        // Matching array for the active session + revision passes through untouched.
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        sfgTuned.clone(), 10L, 4L, 10L, 4L, sfgTuned));
        // Mismatching replay (e.g. HyperLight Lyo2.A/C unlocked-dark replay) is blocked.
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_BLOCK_STALE,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        staleDarkReplay, 10L, 4L, 10L, 4L, sfgTuned));
        // Null clears glass cleanly.
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_ALLOW,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        null, 10L, 4L, 10L, 4L, sfgTuned));
        // First-time direct View.setMiGlass or new session/revision triggers direct SFG tuning.
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_TUNE_DIRECT,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        staleDarkReplay, 10L, 5L, 10L, 4L, sfgTuned));
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_TUNE_DIRECT,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        staleDarkReplay, 11L, 4L, 10L, 4L, sfgTuned));
        assertEquals(LockShadeMaterial.SFG_VIEW_GLASS_TUNE_DIRECT,
                LockShadeMaterial.classifySfgViewSetMiGlass(
                        staleDarkReplay, 10L, 4L, -1L, Long.MIN_VALUE, null));

        // When unifyEnabled=false, dark unlocked input (0.67/0.16) is corrected to bright keyguard base.
        float[] unlockedDark = {0.67f, 0.16f};
        float[] keyguardBright = {0.0f, 2.0f};
        assertEquals(keyguardBright,
                LockShadeMaterial.selectSfgBaseGlassParams(false, 0, unlockedDark, keyguardBright));
        // When unifyEnabled=true, tuneGlassParams handles unifiedBaseParams + offsetLockscreen directly.
        assertEquals(unlockedDark,
                LockShadeMaterial.selectSfgBaseGlassParams(true, 0, unlockedDark, keyguardBright));
        // Bright keyguard input or custom-bg focus rows are preserved as-is.
        assertEquals(keyguardBright,
                LockShadeMaterial.selectSfgBaseGlassParams(false, 0, keyguardBright, keyguardBright));
        assertEquals(unlockedDark,
                LockShadeMaterial.selectSfgBaseGlassParams(false, 4, unlockedDark, keyguardBright));

        // Exit restore must run even when rows were only live-dressed / SFG-isolated (DRESSED_ROWS empty).
        assertFalse(LockShadeMaterial.shouldScheduleRowRestore(0, 0, 0));
        assertTrue(LockShadeMaterial.shouldScheduleRowRestore(1, 0, 0));
        assertTrue(LockShadeMaterial.shouldScheduleRowRestore(0, 1, 0));
        assertTrue(LockShadeMaterial.shouldScheduleRowRestore(0, 0, 1));
    }

    @Test
    public void nativeUnlockedShadeRestorePoliciesAvoidDarkContainerAndStaleOverrides() {
        // Unlocked restore uses non-heads-up fix context (false); keyguard dressing uses true.
        assertFalse(LockShadeMaterial.shouldUseKeyguardFixContextMode(false));
        assertTrue(LockShadeMaterial.shouldUseKeyguardFixContextMode(true));

        // Once LockShade is inactive, native unlocked ViewEffect rebinds clear pending exit restore
        // so the 32ms fallback does not clobber fresh SystemUI + HyperLight material state.
        assertTrue(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, false, false, "NotificationRowGlassEffect"));
        assertTrue(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, false, false, "FocusNotificationGlassEffect"));
        assertFalse(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, false, false, "NotificationRowGlassOnKeyguardEffect"));
        assertFalse(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                true, false, false, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, true, false, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, false, true, "NotificationRowGlassEffect"));
        assertFalse(LockShadeMaterial.shouldClearPendingRestoreOnNativeEffect(
                false, false, false, null));

        // Native unlocked shade entry (e.g. CC -> swipe left under topRightCcPull) flushes only
        // when LockShade is inactive, unlocked, and container blur or pending rows are still dirty.
        assertFalse(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, false, false, 0, 0, 0));
        assertTrue(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, false, true, 0, 0, 0));
        assertTrue(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, false, false, 1, 0, 0));
        assertTrue(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, false, false, 0, 1, 0));
        assertTrue(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, false, false, 0, 0, 1));
        assertFalse(LockShadeMaterial.shouldFlushNativeUnlockedShade(true, false, true, 1, 1, 1));
        assertFalse(LockShadeMaterial.shouldFlushNativeUnlockedShade(false, true, true, 1, 1, 1));
    }

    @Test
    public void phoneLandscapeBlockingPolicyAndReservedConfigSwitchHold() {
        // Default config disables LockShade in phone landscape while preserving JSON round-trip.
        assertFalse(LockShadeConfig.DEFAULT.phoneLandscapeEnabled);
        LockShadeConfig enabledCfg = LockShadeConfig.parse("{\"phoneLandscapeEnabled\":true}");
        assertTrue(enabledCfg.phoneLandscapeEnabled);
        assertEquals(enabledCfg, LockShadeConfig.parse(enabledCfg.toJson()));
        assertFalse(LockShadeConfig.parse("{}").phoneLandscapeEnabled);

        // System characteristics token parser for ro.build.characteristics.
        assertFalse(LockShadeState.hasTabletCharacteristic(null));
        assertFalse(LockShadeState.hasTabletCharacteristic(""));
        assertFalse(LockShadeState.hasTabletCharacteristic("default,nosdcard"));
        assertFalse(LockShadeState.hasTabletCharacteristic("notatablet"));
        assertTrue(LockShadeState.hasTabletCharacteristic("tablet"));
        assertTrue(LockShadeState.hasTabletCharacteristic("nosdcard, tablet "));
        assertTrue(LockShadeState.hasTabletCharacteristic("TABLET,nosdcard"));

        // Tablet / unfolded large-screen detection.
        assertTrue(LockShadeState.isTabletFormFactor(true, 400));
        assertTrue(LockShadeState.isTabletFormFactor(false, 600));
        assertTrue(LockShadeState.isTabletFormFactor(false, 840));
        assertFalse(LockShadeState.isTabletFormFactor(false, 392));
        assertFalse(LockShadeState.isTabletFormFactor(false, 599));
        assertFalse(LockShadeState.isTabletFormFactor(false, 0));

        // Blocking matrix: only phones in landscape are blocked when switch is off.
        assertTrue(LockShadeState.shouldBlockForPhoneLandscape(false, true, false));
        assertFalse(LockShadeState.shouldBlockForPhoneLandscape(false, false, false));
        assertFalse(LockShadeState.shouldBlockForPhoneLandscape(false, true, true));
        assertFalse(LockShadeState.shouldBlockForPhoneLandscape(false, false, true));
        // Reserved switch enabled allows phone landscape.
        assertFalse(LockShadeState.shouldBlockForPhoneLandscape(true, true, false));
        assertFalse(LockShadeState.shouldBlockForPhoneLandscape(true, false, false));
    }

    @Test
    public void topFadeMaskAndInteractiveScrollEaseBypassPoliciesHold() {
        // Closed shade never enables top fade mask.
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(false, true, 120f, 100));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(false, false, Float.NaN, 100));

        // Open shade with expanded cover: mask follows pushed cover block top.
        assertTrue(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(true, true, 120f, null));
        assertTrue(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(true, true, -40f, null));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(true, true, Float.NaN, 100));

        // Open shade without cover: mask follows OEM clockTopPushedByNotifFlow.
        assertTrue(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(true, false, Float.NaN, 140));
        assertFalse(com.os4.musiccover.shade.LockShadeController.shouldShowTopFadeMask(true, false, Float.NaN, null));

        // ClockRoom bypasses 300ms ease during interactive drag/fling scrolling.
        assertFalse(com.os4.musiccover.clock.ClockRoomPolicy.shouldBypassRoomEase(false, false, false));
        assertTrue(com.os4.musiccover.clock.ClockRoomPolicy.shouldBypassRoomEase(true, false, false));
        assertTrue(com.os4.musiccover.clock.ClockRoomPolicy.shouldBypassRoomEase(false, true, false));
        assertTrue(com.os4.musiccover.clock.ClockRoomPolicy.shouldBypassRoomEase(false, false, true));
    }

    @Test
    public void realKeyguardGuardsPreventEmptyTouchableInsetsAndStaleIntercepts() {
        // Unlocked SETTLING_CLOSE releases touchable region below threshold, but real keyguard NEVER does.
        assertTrue(LockShadeState.shouldReleaseTouchableOnDismiss(
                LockShadeState.SETTLING_CLOSE, 0.20f, 0f, false));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(
                LockShadeState.SETTLING_CLOSE, 0.20f, 0f, true));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(
                LockShadeState.IDLE, 0f, 0f, true));
        assertFalse(LockShadeState.shouldReleaseTouchableOnDismiss(
                LockShadeState.ARMED, 0f, 0f, true));

        // Window touch dispatch must never route to LockShade while real keyguard is locked.
        assertFalse(LockShadeState.shouldAllowLockShadeTouchIntercept(true, true, true, true, true));
        assertFalse(LockShadeState.shouldAllowLockShadeTouchIntercept(true, false, true, false, false));
        assertFalse(LockShadeState.shouldAllowLockShadeTouchIntercept(true, false, false, true, false));
        assertFalse(LockShadeState.shouldAllowLockShadeTouchIntercept(true, false, false, false, true));
        assertTrue(LockShadeState.shouldAllowLockShadeTouchIntercept(false, true, false, false, false));
        assertTrue(LockShadeState.shouldAllowLockShadeTouchIntercept(false, false, true, false, false));
        assertTrue(LockShadeState.shouldAllowLockShadeTouchIntercept(false, false, false, true, false));
        assertTrue(LockShadeState.shouldAllowLockShadeTouchIntercept(false, false, false, false, true));
        assertFalse(LockShadeState.shouldAllowLockShadeTouchIntercept(false, false, false, false, false));

        // Cleanup trigger detects any residual flag even when state == IDLE.
        assertFalse(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, false, false, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.OPEN, false, false, false, false, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, true, false, false, false, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, true, false, false, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, true, false, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, false, true, false, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, false, false, true, false, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, false, false, false, true, false));
        assertTrue(LockShadeState.needsKeyguardCleanup(
                LockShadeState.IDLE, false, false, false, false, false, false, true));
    }
}
