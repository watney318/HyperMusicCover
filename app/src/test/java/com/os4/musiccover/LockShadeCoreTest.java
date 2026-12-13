package com.os4.musiccover;

import com.os4.musiccover.shade.LockShadeBackdrop;
import com.os4.musiccover.shade.LockShadeConfig;
import com.os4.musiccover.shade.LockShadeMaterial;
import com.os4.musiccover.shade.LockShadeReflection;
import com.os4.musiccover.shade.LockShadeSpring;
import com.os4.musiccover.shade.LockShadeState;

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
        assertTrue(def.usesSoftGlass());

        String raw = "{\"coverScaleEnabled\":true,\"coverScaleRatio\":5.0,"
                + "\"bgBlurRadius\":250,\"coverMaterial\":0,\"coverBlurRadius\":-10,"
                + "\"coverGlassBlurRadius\":140,\"coverRefractionRatio\":5.5,"
                + "\"bgSource\":1,\"bgSplit\":true,\"bgRev\":7,\"noSink\":true,\"clearAll\":false}";
        LockShadeConfig parsed = LockShadeConfig.parse(raw);
        assertTrue(parsed.coverScaleEnabled);
        assertEquals(4.0f, parsed.coverScaleRatio, 1e-4f);
        assertEquals(150, parsed.bgBlurRadius);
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
        assertTrue(!parsed.clearAll);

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
        assertEquals(1.0f, LockShadeState.coverUnderlayerScale(0.5f, zoomCfg), 1e-4f);
        assertEquals(0.09f, LockShadeState.blurScaleRatio(1.0f, zoomCfg), 1e-4f);
        assertEquals(0.045f, LockShadeState.blurScaleRatio(0.5f, zoomCfg), 1e-4f);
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
}
