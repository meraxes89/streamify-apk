package com.streamify.brain.prior

/**
 * Result of an O(log N) binary-search lookup in [PublicPriorAsset] with zero String allocations.
 */
data class ArtistPriorLookup(
    val canonicalIdx: Int,
    val isAmbiguous: Boolean,
    val isHighConfidence: Boolean,
    val primaryGenreIdx: Int,
)

/**
 * Zero-String, hash-indexed Compressed Sparse Row (CSR) public music prior (`SPRA v1`).
 * Built offline in GitHub Actions from public MusicBrainz / Discogs dumps (`<= 650 KB` compressed,
 * `<= 2.2 MB` decoded RAM).
 */
class PublicPriorAsset(
    val priorVersion: Long,
    val flags: Int,
    val artistCount: Int,
    val aliasCount: Int,
    val genreCount: Int,
    val edgeCount: Int,
    val payloadSha256: ByteArray,
    private val aliasHash64: LongArray,
    private val canonicalIdIdx: IntArray,
    private val artistConfBits: ByteArray,
    private val artistPrimaryGenre: ShortArray,
    private val genreRowOffsets: IntArray,
    private val edgeTargetGenre: ShortArray,
    private val edgeWeightQ8: ByteArray,
    private val genreMusicQ8: ByteArray = ByteArray(0),
) {
    fun lookupArtist(normalizedName: String): ArtistPriorLookup? {
        if (aliasCount == 0 || normalizedName.isBlank()) return null
        val targetHash = SipHash24.hash64Utf8(normalizedName)
        var lo = 0
        var hi = aliasCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val h = aliasHash64[mid]
            when {
                h < targetHash -> {
                    lo = mid + 1
                }
                h > targetHash -> {
                    hi = mid - 1
                }
                else -> {
                    val cIdx = canonicalIdIdx[mid]
                    if (cIdx !in 0 until artistCount) return null
                    val bits = artistConfBits[cIdx].toInt() and 0xFF
                    return ArtistPriorLookup(
                        canonicalIdx = cIdx,
                        isAmbiguous = (bits and FLAG_AMBIGUOUS_NAME) != 0,
                        isHighConfidence = (bits and FLAG_HIGH_CONFIDENCE) != 0,
                        primaryGenreIdx = artistPrimaryGenre[cIdx].toInt(),
                    )
                }
            }
        }
        return null
    }

    fun genreSimilarity(
        genreIdxA: Int,
        genreIdxB: Int,
    ): Float {
        if (genreIdxA == genreIdxB && genreIdxA in 0 until genreCount) return 1.0f
        if (genreIdxA !in 0 until genreCount || genreIdxB !in 0 until genreCount) return 0.0f
        val start = genreRowOffsets[genreIdxA]
        val end = genreRowOffsets[genreIdxA + 1]
        for (e in start until end) {
            if (edgeTargetGenre[e].toInt() == genreIdxB) {
                return (edgeWeightQ8[e].toInt() and 0xFF) / 255.0f
            }
        }
        return 0.0f
    }

    fun musicPrototype(genreIdx: Int): FloatArray? {
        if ((flags and FLAG_HAS_MUSIC_PROTOTYPES) == 0) return null
        if (genreIdx !in 0 until genreCount) return null
        val base = genreIdx * 5
        if (base + 5 > genreMusicQ8.size) return null
        return FloatArray(5) { d -> (genreMusicQ8[base + d].toInt() and 0xFF) / 255.0f }
    }

    fun estimatedRamBytes(): Long =
        aliasHash64.size * 8L +
            canonicalIdIdx.size * 4L +
            artistConfBits.size.toLong() +
            artistPrimaryGenre.size * 2L +
            genreRowOffsets.size * 4L +
            edgeTargetGenre.size * 2L +
            edgeWeightQ8.size.toLong() +
            genreMusicQ8.size.toLong() +
            payloadSha256.size.toLong()

    companion object {
        const val FLAG_AMBIGUOUS_NAME = 1 shl 0
        const val FLAG_HIGH_CONFIDENCE = 1 shl 1
        const val FLAG_HAS_MUSIC_PROTOTYPES = 1 shl 2
        const val MAX_RAM_BUDGET_BYTES = 2_200_000L
    }
}