package com.maxrave.domain.mediaservice.version

/** Persisted user preference for companion video resolution selection. */
sealed interface VideoQualityPreference {
    /** Caps at 480p on metered networks and 1080p (HW-accelerated) on unmetered networks. */
    data object Auto : VideoQualityPreference

    /** Targets the highest available variant at or below [maxHeight] (e.g. 2160, 1440, 1080, 720, 480, 360). */
    data class Fixed(
        val maxHeight: Int,
    ) : VideoQualityPreference

    fun toStorageValue(): String =
        when (this) {
            Auto -> STORAGE_AUTO
            is Fixed -> "${maxHeight}p"
        }

    companion object {
        const val STORAGE_AUTO = "AUTO"

        /** Parses stored DataStore values, staying compatible with legacy `"1080p"`, `"720p"`, `"360p"`. */
        fun fromStorageValue(raw: String?): VideoQualityPreference {
            if (raw.isNullOrBlank() || raw.equals(STORAGE_AUTO, ignoreCase = true)) {
                return Auto
            }
            val parsedHeight =
                raw
                    .trim()
                    .lowercase()
                    .removeSuffix("p")
                    .toIntOrNull()
            return if (parsedHeight != null && parsedHeight > 0) {
                Fixed(parsedHeight)
            } else {
                Auto
            }
        }
    }
}

/** Unified UI & engine quality state owned by `VideoCompanionEngine`. */
data class VideoQualityState(
    val availableHeights: List<Int> = emptyList(),
    val preference: VideoQualityPreference = VideoQualityPreference.Auto,
    val activeVariant: VideoVariant? = null,
    val isMeteredAutoCapActive: Boolean = false,
)

/** Hardware-accelerated video decoder ceiling per codec, scanned once on device boot. */
data class DeviceVideoCapabilities(
    val maxHardwareHeightByCodec: Map<VideoCodec, Int> = DEFAULT_HARDWARE_CAPS,
) {
    /** Returns the max hardware-supported height for [codec], or 0 if only software decoding exists. */
    fun maxHardwareHeight(codec: VideoCodec): Int = maxHardwareHeightByCodec[codec] ?: 0

    companion object {
        val DEFAULT_HARDWARE_CAPS: Map<VideoCodec, Int> =
            mapOf(
                VideoCodec.H264 to 1080,
                VideoCodec.VP9 to 1080,
            )
    }
}

/**
 * Pure-Kotlin deterministic variant selector (BitChord parity):
 * - Excludes session-blacklisted `(height, codec)` pairs that failed decoding.
 * - `Auto + metered`: caps at `480p` and picks the lowest-bitrate hardware-supported codec.
 * - `Auto + unmetered`: picks highest hardware-supported tier up to `1080p`.
 * - `Fixed(maxHeight)`: picks highest available variant `<= maxHeight` (falling back to lowest
 *   available if all exceed `maxHeight`), preferring `H264` on height ties.
 */
object VideoFormatSelector {
    const val METERED_AUTO_MAX_HEIGHT = 480
    const val UNMETERED_AUTO_MAX_HEIGHT = 1080

    fun availableHeights(manifest: ResolvedVideoManifest): List<Int> =
        manifest.variants
            .map { it.height }
            .filter { it > 0 }
            .distinct()
            .sortedDescending()

    fun select(
        manifest: ResolvedVideoManifest,
        preference: VideoQualityPreference,
        isMetered: Boolean,
        capabilities: DeviceVideoCapabilities = DeviceVideoCapabilities(),
        blacklistedVariants: Set<Pair<Int, VideoCodec>> = emptySet(),
    ): VideoVariant? {
        val nonBlacklisted =
            manifest.variants.filter { variant ->
                (variant.height to variant.codecFamily) !in blacklistedVariants
            }
        val pool = nonBlacklisted.ifEmpty { return null }

        return when (preference) {
            VideoQualityPreference.Auto -> {
                if (isMetered) {
                    selectMeteredAuto(pool, capabilities)
                } else {
                    selectUnmeteredAuto(pool, capabilities)
                }
            }

            is VideoQualityPreference.Fixed -> {
                selectFixed(pool, preference.maxHeight, capabilities)
            }
        }
    }

    private fun selectMeteredAuto(
        pool: List<VideoVariant>,
        capabilities: DeviceVideoCapabilities,
    ): VideoVariant? {
        val capped = pool.filter { it.height <= METERED_AUTO_MAX_HEIGHT }.ifEmpty { pool }
        val hwSupported = capped.filter { it.height <= capabilities.maxHardwareHeight(it.codecFamily) }
        val candidates = hwSupported.ifEmpty { capped }
        // Lowest-bitrate hardware-supported codec at the best height under the 480p cap.
        return candidates.minWithOrNull(
            compareBy<VideoVariant> { if (it.height == candidates.maxOf { c -> c.height }) 0 else 1 }
                .thenBy { it.bitrateBps },
        )
    }

    private fun selectUnmeteredAuto(
        pool: List<VideoVariant>,
        capabilities: DeviceVideoCapabilities,
    ): VideoVariant? {
        val capped = pool.filter { it.height <= UNMETERED_AUTO_MAX_HEIGHT }.ifEmpty { pool }
        val hwSupported = capped.filter { it.height <= capabilities.maxHardwareHeight(it.codecFamily) }
        val candidates = hwSupported.ifEmpty { capped }
        return candidates.maxWithOrNull(
            compareBy<VideoVariant> { it.height }
                .thenBy { autoCodecRank(it.codecFamily) }
                .thenBy { it.fps }
                .thenBy { it.bitrateBps },
        )
    }

    private fun selectFixed(
        pool: List<VideoVariant>,
        maxHeight: Int,
        capabilities: DeviceVideoCapabilities,
    ): VideoVariant? {
        val underCap = pool.filter { it.height <= maxHeight }
        val targetPool =
            if (underCap.isNotEmpty()) {
                underCap
            } else {
                // If every variant exceeds requested maxHeight, fall back to lowest available tier.
                val minHeight = pool.minOf { it.height }
                pool.filter { it.height == minHeight }
            }
        val bestHeight = targetPool.maxOf { it.height }
        val atHeight = targetPool.filter { it.height == bestHeight }
        return atHeight.maxWithOrNull(
            compareBy<VideoVariant> { if (it.height <= capabilities.maxHardwareHeight(it.codecFamily)) 1 else 0 }
                .thenBy { fixedCodecRank(it.codecFamily) }
                .thenBy { it.fps }
                .thenBy { it.bitrateBps },
        )
    }

    private fun autoCodecRank(codec: VideoCodec): Int =
        when (codec) {
            VideoCodec.H264 -> 3
            VideoCodec.VP9 -> 2
            VideoCodec.AV1 -> 1
            VideoCodec.UNKNOWN -> 0
        }

    private fun fixedCodecRank(codec: VideoCodec): Int =
        when (codec) {
            VideoCodec.H264 -> 3
            VideoCodec.VP9 -> 2
            VideoCodec.AV1 -> 1
            VideoCodec.UNKNOWN -> 0
        }
}