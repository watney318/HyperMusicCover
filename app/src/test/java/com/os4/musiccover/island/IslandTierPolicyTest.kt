package com.os4.musiccover.island

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IslandTierPolicyTest {
    @Test
    fun musicAndImmersiveScenesAreTier1() {
        assertTrue(IslandTierPolicy.isTier1(MUSIC_ISLAND, hasImmersiveScene = false))
        assertTrue(IslandTierPolicy.isTier1("0|com.android.deskclock|1|null|1000", hasImmersiveScene = true))
        assertTrue(IslandTierPolicy.isTier1("0|com.autonavi.minimap|2|null|1000", hasImmersiveScene = true))
    }

    @Test
    fun ordinaryFocusNotificationsAreTier2() {
        assertFalse(IslandTierPolicy.isTier1("0|com.android.mms|10|null|1000", hasImmersiveScene = false))
        assertFalse(IslandTierPolicy.isTier1("0|com.android.calendar|11|null|1000", hasImmersiveScene = false))
    }

    @Test
    fun tier1ReplacesOnlyDifferentExpandedTier1() {
        val countdown = "0|com.android.deskclock|1|null|1000"
        assertTrue(IslandTierPolicy.shouldExchangeOnExpand(countdown, openingIsTier1 = true, expandedTier1Key = MUSIC_ISLAND))
        assertTrue(IslandTierPolicy.shouldExchangeOnExpand(MUSIC_ISLAND, openingIsTier1 = true, expandedTier1Key = countdown))
        assertFalse(IslandTierPolicy.shouldExchangeOnExpand(MUSIC_ISLAND, openingIsTier1 = true, expandedTier1Key = MUSIC_ISLAND))
        assertFalse(IslandTierPolicy.shouldExchangeOnExpand(countdown, openingIsTier1 = true, expandedTier1Key = null))
    }

    @Test
    fun tier2NeverDisplacesTier1OrOtherTier2() {
        val smsCode = "0|com.android.mms|10|null|1000"
        val countdown = "0|com.android.deskclock|1|null|1000"
        assertFalse(IslandTierPolicy.shouldExchangeOnExpand(smsCode, openingIsTier1 = false, expandedTier1Key = MUSIC_ISLAND))
        assertFalse(IslandTierPolicy.shouldExchangeOnExpand(smsCode, openingIsTier1 = false, expandedTier1Key = countdown))
        assertFalse(IslandTierPolicy.shouldExchangeOnExpand(smsCode, openingIsTier1 = false, expandedTier1Key = null))
    }
}
