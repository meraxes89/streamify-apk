package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * api.lrc.cx — a keyless aggregator that returns Apple-style TTML when it has
 * it (word timings) and plain LRC otherwise. Adapted from vivizzz007/vivi-music
 * (GPL-3.0; see THIRD_PARTY_NOTICES.md), narrowed to the ladder's contract:
 * TTML is preferred inside the duration-compatible pool, and the chosen
 * recording is handed back with its metadata for [LyricsMatchGate].
 */
internal object LrcCxLyricsProvider {
    private const val BASE = "https://api.lrc.cx/jsonapi"
    private const val DURATION_TOLERANCE_SECONDS = 5.0

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): ProviderHit? {
        val url =
            LyricsHttp.url(
                BASE,
                "title" to query.title,
                "artist" to query.artist,
                *listOfNotNull(query.album?.takeIf { it.isNotBlank() }?.let { "album" to it }).toTypedArray(),
            )
        val body = http.get(url) ?: return null
        val hits = runCatching { LyricsHttp.json.decodeFromString<List<Hit>>(body) }.getOrNull().orEmpty()
        val usable =
            hits.filter { hit ->
                hit.hasContent() &&
                    durationCompatible(hit.durationMs(), query.durationMs) &&
                    LyricsMatchGate.accept(
                        query,
                        LyricsCandidate(
                            providerId = "LrcCx",
                            title = hit.title.orEmpty(),
                            artist = hit.artist.orEmpty(),
                            durationMs = hit.durationMs(),
                            strictDuration = !hit.lrcTtml.isNullOrBlank(),
                            syncTier = if (!hit.lrcTtml.isNullOrBlank()) SyncTier.WORD else SyncTier.LINE,
                            lines = emptyList(),
                        ),
                    )
            }
        val chosen = usable.firstOrNull { !it.lrcTtml.isNullOrBlank() } ?: usable.firstOrNull() ?: return null

        val lines =
            chosen.lrcTtml
                ?.takeIf { it.isNotBlank() }
                ?.let(TtmlLyrics::parse)
                ?.takeIf { it.isNotEmpty() }
                ?: chosen.lrc
                    ?.takeIf { it.isNotBlank() }
                    ?.let(ProviderLyrics::parse)
                    ?.takeIf { it.isNotEmpty() }
                ?: return null
        return ProviderHit(
            lines = lines,
            candidate =
                LyricsCandidate(
                    providerId = "LrcCx",
                    title = chosen.title.orEmpty(),
                    artist = chosen.artist.orEmpty(),
                    durationMs = chosen.durationMs(),
                    // TTML answers come with upstream-exact durations; a plain
                    // mirrored LRC is only as exact as the community mirror.
                    strictDuration = LyricsMatchGate.tierOf(lines) == SyncTier.WORD,
                    syncTier = LyricsMatchGate.tierOf(lines),
                    lines = lines,
                ),
        )
    }

    /** api.lrc.cx durations arrive in seconds or milliseconds depending on upstream. */
    private fun Hit.durationMs(): Long? = duration?.takeIf { it > 0.0 }?.let { if (it > 10_000.0) it.toLong() else (it * 1000).toLong() }

    private fun durationCompatible(
        hitMs: Long?,
        queryMs: Long,
    ): Boolean {
        if (queryMs <= 0L || hitMs == null) return true
        return abs(hitMs - queryMs) / 1000.0 <= DURATION_TOLERANCE_SECONDS
    }

    private fun Hit.hasContent(): Boolean = !lrcTtml.isNullOrBlank() || !lrc.isNullOrBlank()

    @Serializable
    private data class Hit(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val duration: Double? = null,
        val lrc: String? = null,
        @kotlinx.serialization.SerialName("lrc_ttml") val lrcTtml: String? = null,
    )
}