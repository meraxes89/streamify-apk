package com.streamify.graphics.governor

/**
 * Display pixel-rate workload model used to keep GPU-bound glass effects
 * within the display's frame budget across phones, high-res tablets, and desktop.
 */
data class DisplayGpuWorkload(
    val pixelCount: Long,
    val refreshRateHz: Double,
) {
    val safePixelCount: Long = pixelCount.coerceAtLeast(0L)
    val safeRefreshRateHz: Double = if (refreshRateHz.isFinite() && refreshRateHz > 0.0) refreshRateHz else 60.0

    /** Millions of pixels pushed per second (`width * height * hz / 1e6`). */
    val mpixPerSec: Double = (safePixelCount * safeRefreshRateHz) / 1_000_000.0

    /** Total per-frame VSYNC budget in milliseconds. */
    val frameBudgetMs: Double = 1000.0 / safeRefreshRateHz

    /** True on >= 1440p high-refresh displays (`>= 250 Mpix/s`, e.g. 2560x1600@90Hz = 368.6 Mpix/s). */
    val isHighPixelRate: Boolean = mpixPerSec >= HIGH_PIXEL_RATE_MPIX_PER_SEC

    companion object {
        const val HIGH_PIXEL_RATE_MPIX_PER_SEC = 250.0
    }
}

enum class GpuBandClass {
    SOFTWARE,
    ENTRY_OR_LEGACY,
    MID_TIER_BANDWIDTH_CONSTRAINED,
    FLAGSHIP_OR_DESKTOP,
}

data class GpuWorkloadRecommendation(
    val bandClass: GpuBandClass,
    val workload: DisplayGpuWorkload,
    val ceilingTier: RenderTier,
    val preferScrollFastPath: Boolean,
)

/**
 * Pure KMP classifier across the Android GPU spectrum (Mali, Adreno, PowerVR,
 * Xclipse, software rasterizers) and Desktop/Apple/Web targets.
 *
 * Ensures flagship GPUs keep full Liquid Glass fidelity while protecting
 * bandwidth-constrained GPUs driving high-pixel-rate panels from DRAM bus
 * saturation during active scrolling.
 */
object GpuProfileClassifier {
    private val SOFTWARE_MARKERS = listOf(
        "swiftshader",
        "llvmpipe",
        "softpipe",
        "swrast",
        "warp",
        "basic render driver",
        "rdpbus",
    )

    private val ENTRY_MARKERS = listOf(
        "powervr",
        "adreno (tm) 5",
        "adreno 5",
        "adreno (tm) 610",
        "adreno 610",
        "adreno (tm) 612",
        "adreno 612",
        "adreno (tm) 613",
        "adreno 613",
        "mali-g52",
        "mali-g31",
        "mali-t",
        "mali-g57 mc1",
    )

    private val MID_TIER_MARKERS = listOf(
        "mali-g57",
        "mali-g68 mc2",
        "mali-g68",
        "adreno (tm) 618",
        "adreno 618",
        "adreno (tm) 619",
        "adreno 619",
        "adreno (tm) 620",
        "adreno 620",
        "adreno (tm) 630",
        "adreno 630",
        "adreno (tm) 642",
        "adreno 642",
        "xclipse 530",
    )

    fun classify(
        rendererDescription: String,
        pixelCount: Long,
        refreshRateHz: Double,
        apiLevel: Int,
    ): GpuWorkloadRecommendation {
        val workload = DisplayGpuWorkload(pixelCount = pixelCount, refreshRateHz = refreshRateHz)
        val norm = rendererDescription.trim().lowercase()

        if (norm.isNotEmpty() && SOFTWARE_MARKERS.any { it in norm }) {
            return GpuWorkloadRecommendation(
                bandClass = GpuBandClass.SOFTWARE,
                workload = workload,
                ceilingTier = RenderTier.Tier4_Safe,
                preferScrollFastPath = true,
            )
        }

        if (apiLevel in 26..30 || (norm.isNotEmpty() && ENTRY_MARKERS.any { it in norm })) {
            return GpuWorkloadRecommendation(
                bandClass = GpuBandClass.ENTRY_OR_LEGACY,
                workload = workload,
                ceilingTier = RenderTier.Tier3_Legacy,
                preferScrollFastPath = true,
            )
        }

        val isHighCoreMaliG57 = "mali-g57" in norm && listOf("mc3", "mc4", "mc5", "mc6", "mc7", "mc8").any { it in norm }
        val isMidTier = !isHighCoreMaliG57 && norm.isNotEmpty() && MID_TIER_MARKERS.any { it in norm }
        if (isMidTier) {
            val ceiling = if (workload.isHighPixelRate) RenderTier.Tier3_Legacy else RenderTier.Tier2_Balanced
            return GpuWorkloadRecommendation(
                bandClass = GpuBandClass.MID_TIER_BANDWIDTH_CONSTRAINED,
                workload = workload,
                ceilingTier = ceiling,
                preferScrollFastPath = true,
            )
        }

        return GpuWorkloadRecommendation(
            bandClass = GpuBandClass.FLAGSHIP_OR_DESKTOP,
            workload = workload,
            ceilingTier = RenderTier.Tier1_Ultra,
            preferScrollFastPath = false,
        )
    }
}
