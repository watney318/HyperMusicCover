package com.os4.musiccover.island

/**
 * Pure policy for super-island expansion tiers shared by lock screen and built-in LockShade.
 *
 * - Tier 1: islands whose expansion owns the full-screen cover / immersive page (music and any
 *   focus notification backed by an [com.os4.musiccover.immersive.ImmersiveScene], such as
 *   countdown, Amap navigation, or Amap transit). At most one Tier 1 island is expanded at a time;
 *   expanding another Tier 1 island replaces the currently expanded Tier 1 island.
 * - Tier 2: ordinary focus notification islands (verification codes, calendar, etc.). Expanding a
 *   Tier 2 island never displaces Tier 1, multiple Tier 2 cards coexist, and Tier 2 cards stay
 *   below any expanded Tier 1 card.
 */
internal object IslandTierPolicy {
    fun isTier1(key: String, hasImmersiveScene: Boolean): Boolean =
        key == MUSIC_ISLAND || hasImmersiveScene

    /**
     * Whether expanding [openingKey] should trigger a mutual-replacement exchange against
     * [expandedTier1Key]. Only Tier 1 -> different Tier 1 replaces; Tier 2 never replaces Tier 1
     * or other Tier 2 cards, and Tier 1 never replaces already-expanded Tier 2 cards.
     */
    fun shouldExchangeOnExpand(
        openingKey: String,
        openingIsTier1: Boolean,
        expandedTier1Key: String?,
    ): Boolean = openingIsTier1 && expandedTier1Key != null && expandedTier1Key != openingKey
}
