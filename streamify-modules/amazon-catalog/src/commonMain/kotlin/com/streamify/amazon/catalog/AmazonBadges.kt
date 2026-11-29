package com.streamify.amazon.catalog

data class AmazonBadgeMetadataInput(
    val contentEncoding: List<String> = emptyList(),
    val isAtmos: Boolean = false,
    val isUltraHd: Boolean = false,
    val isHd: Boolean = true
)

/**
 * Inspects Amazon track/album metadata and contentEncodings to detect audiophile
 * tiers (Ultra HD, HD, Dolby Atmos, 360 Reality Audio) — 1:1 port of `badges.mjs`.
 */
object AmazonBadges {
    fun detectAudioBadges(input: AmazonBadgeMetadataInput?): AmazonAudioBadgesResult {
        if (input == null) {
            return AmazonAudioBadgesResult(
                tier = AmazonAudioTier.STANDARD,
                badges = emptyList(),
                isLossless = false,
                isHiRes = false,
                isSpatial = false,
                specLabel = "16-bit / 44.1 kHz Standard"
            )
        }

        val encodings = input.contentEncoding
        val hasAtmos = "atmosAvailable" in encodings || input.isAtmos
        val has360Ra = "ra360Available" in encodings
        val hasUltraHd = "uhdAvailable" in encodings || input.isUltraHd
        val hasHd = "hdAvailable" in encodings || input.isHd

        val badges = mutableListOf<AmazonBadge>()

        if (hasAtmos) {
            badges.add(
                AmazonBadge(
                    id = "dolby_atmos",
                    label = "Dolby Atmos",
                    type = "spatial",
                    icon = "atmos"
                )
            )
        }

        if (has360Ra) {
            badges.add(
                AmazonBadge(
                    id = "360_ra",
                    label = "360 Reality Audio",
                    type = "spatial",
                    icon = "spatial_360"
                )
            )
        }

        var specLabel = "16-bit / 44.1 kHz HD"
        var tier = AmazonAudioTier.HD
        var isHiRes = false

        if (hasUltraHd) {
            tier = AmazonAudioTier.ULTRA_HD
            isHiRes = true
            specLabel = "24-bit / 96 kHz Ultra HD"
            badges.add(
                AmazonBadge(
                    id = "ultra_hd",
                    label = "Ultra HD",
                    type = "hi-res",
                    bitDepth = 24,
                    sampleRateKhz = 96.0
                )
            )
        } else if (hasHd) {
            badges.add(
                AmazonBadge(
                    id = "hd",
                    label = "HD",
                    type = "lossless",
                    bitDepth = 16,
                    sampleRateKhz = 44.1
                )
            )
        }

        return AmazonAudioBadgesResult(
            tier = tier,
            badges = badges,
            isLossless = hasHd || hasUltraHd,
            isHiRes = isHiRes,
            isSpatial = hasAtmos || has360Ra,
            specLabel = specLabel
        )
    }
}
