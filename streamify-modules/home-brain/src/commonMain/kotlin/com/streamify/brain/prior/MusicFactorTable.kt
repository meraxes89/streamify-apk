package com.streamify.brain.prior

import kotlin.math.sqrt

/**
 * Optional weak MUSIC-factor prototypes (Rentfrow et al., 2011: Mellow, Unpretentious,
 * Sophisticated, Intense, Contemporary) from `SPRA v1` Section 3.
 * Strictly shadow-gated behind `psychologyWeight > 0.0` and never used for mood inference.
 */
object MusicFactorTable {
    val DIMENSIONS = listOf("Mellow", "Unpretentious", "Sophisticated", "Intense", "Contemporary")

    fun cosineSimilarity(
        a: FloatArray,
        b: FloatArray,
    ): Double {
        if (a.size != 5 || b.size != 5) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until 5) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-9) (dot / denom).coerceIn(0.0, 1.0) else 0.0
    }

    fun shadowGenreSimilarity(
        asset: PublicPriorAsset?,
        genreIdxA: Int,
        genreIdxB: Int,
        psychologyWeight: Double,
    ): Double {
        if (asset == null || psychologyWeight <= 0.0) return 0.0
        val vecA = asset.musicPrototype(genreIdxA) ?: return 0.0
        val vecB = asset.musicPrototype(genreIdxB) ?: return 0.0
        return cosineSimilarity(vecA, vecB)
    }
}