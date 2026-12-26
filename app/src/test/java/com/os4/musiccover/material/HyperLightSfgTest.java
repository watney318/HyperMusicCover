package com.os4.musiccover.material;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HyperLightSfgTest {

    @Test
    public void policyIsStrictlyMutuallyExclusiveAndFallsBackWhenUnavailable() {
        assertTrue(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(false));
        assertFalse(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(true));

        assertFalse(HyperLightSfgBridge.shouldUseApiMaterial(false, true, true));
        assertFalse(HyperLightSfgBridge.shouldUseApiMaterial(true, false, true));
        assertFalse(HyperLightSfgBridge.shouldUseApiMaterial(true, true, false));
        assertTrue(HyperLightSfgBridge.shouldUseApiMaterial(true, true, true));

        // Fallback-aware legacy compat policy avoids the both-modes-dead dark gap:
        // - API mode OFF -> legacy compat ON
        assertTrue(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(false, false, false, false));
        assertTrue(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(false, true, true, false));
        // - API mode ON + snapshot available + softGlass ON -> strict SFG API (no legacy tag)
        assertFalse(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(true, true, true, false));
        // - API mode ON + snapshot unavailable (boot race / IPC miss) -> safe legacy fallback
        assertTrue(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(true, false, false, false));
        // - API mode ON + liquid glass active (softGlass OFF) -> legacy lockscreen tag fallback
        assertTrue(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(true, true, false, true));
        // - API mode ON + both softGlass and liquidGlass OFF -> no HyperLight material active
        assertFalse(HyperLightSfgBridge.shouldUseLegacyMaterialCompat(true, true, false, false));
    }

    @Test
    public void tuneGlassParamsAppliesSlotOffsetsSceneBrightnessAndTint() {
        float[] offsets = new float[HyperLightSoftGlassClient.GLASS_PARAMS_SIZE];
        offsets[4] = 10f;  // luminanceAmount: base 0.24 * (1 + 10/10) = 0.48
        offsets[35] = 0.7f; // burn: base 0.0 -> direct assign 0.7

        HyperLightSoftGlassClient.Snapshot snap = new HyperLightSoftGlassClient.Snapshot(
                true, 1, 3L, 125, true, false, false, true, "built_in_balanced", true,
                HyperLightSoftGlassClient.DEFAULT_SLOT_MASK,
                offsets,
                HyperLightSoftGlassClient.defaultUnifiedBase(),
                50, 150, 0xFF0D8000,
                0.1f, 0.2f, -0.4f, 0f, 0f, 0f, 0f, 0f, 0f, -0.5f,
                true, 0.3f, 0.48f, 0.2f, 0.3f, 0.6f, 1.0f,
                new HyperLightSoftGlassClient.TintSpec(true, 0xFFFF0000, 0.5f),
                new HyperLightSoftGlassClient.TintSpec(false, 0xFFFFFFFF, 0f),
                null
        );

        float[] tunedLock = HyperLightSoftGlassClient.tuneGlassParams(
                snap,
                null,
                HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                HyperLightSoftGlassClient.Tint.NOTIFICATION,
                0.5f,
                false,
                true);

        assertEquals(0.48f, tunedLock[4], 1e-4f);
        assertEquals(0.7f, tunedLock[35], 1e-4f);
        // LOCKSCREEN with doze=0.5: mix(0.2, -0.4, 0.5) = -0.1, plus unify offset 0.48 = 0.38
        assertEquals(0.38f, tunedLock[34], 1e-4f);
        // Tint red @ 0.5 mixes [11..13] from (1,1,1) toward (1,0,0)
        assertEquals(1.0f, tunedLock[11], 1e-4f);
        assertEquals(0.5f, tunedLock[12], 1e-4f);
        assertEquals(0.5f, tunedLock[13], 1e-4f);
        assertEquals(0.1f, tunedLock[15], 1e-4f);
        assertEquals(0.65f, tunedLock[16], 1e-4f);

        int[] glassRadii = HyperLightSoftGlassClient.tuneGlassBlurRadius(snap, 36, 500);
        assertEquals(18, glassRadii[0]);
        assertEquals(250, glassRadii[1]);
        assertEquals(180, HyperLightSoftGlassClient.tuneBackgroundBlurRadius(snap, 120));
    }

    @Test
    public void tuneInterleavedBlendsPreservesOddBlendModes() {
        HyperLightSoftGlassClient.Snapshot snap = new HyperLightSoftGlassClient.Snapshot(
                true, 1, 1L, 125, true, false, false, false, "", false,
                HyperLightSoftGlassClient.DEFAULT_SLOT_MASK,
                new float[HyperLightSoftGlassClient.GLASS_PARAMS_SIZE],
                HyperLightSoftGlassClient.defaultUnifiedBase(),
                100, 100, 0xFF0D8000,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -0.5f,
                false, 0.3f, 0.48f, 0.2f, 0.3f, 0.6f, 1.0f,
                new HyperLightSoftGlassClient.TintSpec(true, 0xFF00FF00, 1.0f),
                new HyperLightSoftGlassClient.TintSpec(false, 0xFFFFFFFF, 0f),
                null
        );

        int[] input = {0x80102030, 107, 0x40405060, 106, 0x7a000000, 3};
        int[] out = HyperLightSoftGlassClient.tuneInterleavedBlends(
                snap, input, HyperLightSoftGlassClient.Tint.NOTIFICATION);

        assertEquals(0xFF00FF00, out[0]);
        assertEquals(107, out[1]);
        assertEquals(0xFF00FF00, out[2]);
        assertEquals(106, out[3]);
        assertEquals(0xFF00FF00, out[4]);
        assertEquals(3, out[5]);
    }
}
