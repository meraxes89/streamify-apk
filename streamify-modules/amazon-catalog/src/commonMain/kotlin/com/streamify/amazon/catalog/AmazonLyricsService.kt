package com.streamify.amazon.catalog

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Synchronized lyrics service wired to the tokenless YouTube Music ATV provider
 * (1:1 port of `amazon-catalog-engine/src/lyrics.mjs`).
 */
class AmazonLyricsService(
    private val ytmProvider: YouTubeMusicAtvLyricsProvider
) {
    private val cacheMutex = Mutex()
    private val cache = mutableMapOf<String, AmazonLyricsResult>()

    suspend fun getLyrics(
        track: String,
        artist: String = "",
        durationSeconds: Int? = null,
        videoId: String? = null
    ): AmazonLyricsResult {
        if (track.isBlank()) {
            throw IllegalArgumentException("Track title is required for lyrics lookup")
        }

        val cacheKey = if (!videoId.isNullOrBlank()) {
            "vid:$videoId"
        } else {
            "${track.lowercase()}:${artist.lowercase()}"
        }
        cacheMutex.withLock {
            cache[cacheKey]?.let { return it }
        }

        val syncedLyrics =
            ytmProvider.getTimedLyrics(
                title = track,
                artist = artist,
                videoId = videoId,
                durationSeconds = durationSeconds
            ) ?: if (!videoId.isNullOrBlank()) {
                // If the specific videoId lacks an MPLYt_* tab, fall back to ATV search.
                ytmProvider.getTimedLyrics(
                    title = track,
                    artist = artist,
                    videoId = null,
                    durationSeconds = durationSeconds
                )
            } else {
                null
            }

        val cues = if (!syncedLyrics.isNullOrBlank()) parseLrc(syncedLyrics) else emptyList()
        val plainLyrics = if (cues.isNotEmpty()) cues.joinToString("\n") { it.text } else null

        val result = AmazonLyricsResult(
            track = track,
            artist = artist.ifBlank { null },
            durationSeconds = durationSeconds,
            syncedLyrics = syncedLyrics,
            plainLyrics = plainLyrics,
            instrumental = false,
            cues = cues,
            source = "ytm-atv"
        )

        if (cues.isNotEmpty()) {
            cacheMutex.withLock {
                cache[cacheKey] = result
            }
        }
        return result
    }

    internal fun parseLrc(lrc: String): List<AmazonLyricCue> {
        val cues = mutableListOf<AmazonLyricCue>()
        for (line in lrc.split('\n')) {
            val m = LRC_LINE_REGEX.find(line) ?: continue
            val min = m.groupValues[1].toLongOrNull() ?: continue
            val sec = m.groupValues[2].toLongOrNull() ?: continue
            val frac = m.groupValues[3]
            val fracNum = frac.toLongOrNull() ?: 0L
            val ms = if (frac.length == 2) fracNum * 10L else fracNum
            val text = m.groupValues[4].trim()
            if (text.isEmpty()) continue
            cues.add(AmazonLyricCue(startMs = (min * 60L + sec) * 1000L + ms, text = text))
        }
        return cues.sortedBy { it.startMs }
    }

    companion object {
        private val LRC_LINE_REGEX = Regex("""\[(\d{2}):(\d{2})\.(\d{2,3})](.*)""")
    }
}
