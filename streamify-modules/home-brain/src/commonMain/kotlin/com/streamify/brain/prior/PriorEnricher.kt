package com.streamify.brain.prior

import com.streamify.brain.spi.IdentityResolver

/**
 * Bridges [PublicPriorAsset] with [IdentityResolver] for ambiguity-aware veto safety and
 * prior lookups without allocating String tables.
 */
internal class PriorEnricher(
    private val identityResolver: IdentityResolver,
) {
    fun isAmbiguousArtistName(
        rawName: String,
        asset: PublicPriorAsset?,
    ): Boolean {
        if (asset == null || rawName.isBlank()) return false
        val norm = identityResolver.normalizeArtist(rawName)
        if (norm.isEmpty()) return false
        return asset.lookupArtist(norm)?.isAmbiguous == true
    }
}