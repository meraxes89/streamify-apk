package com.maxrave.data.repository

import com.maxrave.common.QUALITY

/**
 * Pure gate/win policy for the JioSaavn provider (#541), separated from
 * `StreamRepositoryImpl` so every rule is unit-testable without a player or
 * a network. The win rule mirrors BitChord's `worthSwapping`: a matched
 * JioSaavn stream replaces the YouTube format only when it clears the
 * usable floor and gains at least [UPGRADE_MIN_GAIN_KBPS] over the format
 * YouTube actually served — 320 kbps AAC displaces ~160 kbps Opus and never
 * Premium 256 kbps Opus, and a rendition of unknown bitrate never wins.
 */
internal object JioSaavnPolicy {
    /** How long resolution may wait on JioSaavn before the race is conceded to YouTube. */
    const val TIMEOUT_MS = 2_500L

    /**
     * Tighter bound for the sequential ask (no local song row to race at
     * keypress time): that path delays first audio directly, so it gets
     * roughly half the parallel budget.
     */
    const val SEQUENTIAL_TIMEOUT_MS = 1_500L

    /** Renditions at or below this only downgrade the YouTube stream they replace. */
    const val MIN_USABLE_KBPS = 96

    /** Minimum bitrate gain over the served YouTube format for a swap. */
    const val UPGRADE_MIN_GAIN_KBPS = 96

    /** Cached JioSaavn rows live an hour; their CDN URLs are not YouTube's signed kind. */
    const val CACHE_SECONDS = 3_600L

    /**
     * Whether to attempt resolution at all: preference on, audio-only
     * progressive playback, and a quality setting above Low/Medium (the
     * effective label for the request — download quality when downloading).
     */
    fun shouldTry(
        enabled: Boolean,
        isVideo: Boolean,
        muxed: Boolean,
        effectiveQualityLabel: String?,
    ): Boolean {
        if (!enabled || isVideo || muxed) return false
        val label = QUALITY.normalize(effectiveQualityLabel)
        return label != QUALITY.items[0].toString() && label != QUALITY.items[1].toString()
    }

    /** BitChord's swap bar; a null bitrate on either side is answered on the JioSaavn side only. */
    fun saavnWins(
        saavnKbps: Int?,
        youtubeBitrateBps: Int?,
    ): Boolean {
        val kbps = saavnKbps?.takeIf { it > MIN_USABLE_KBPS } ?: return false
        val youtubeKbps = youtubeBitrateBps?.let { it / 1000 } ?: return true
        return kbps - youtubeKbps >= UPGRADE_MIN_GAIN_KBPS
    }

    /**
     * JioSaavn CDN URLs must never go through the YouTube `is403Url` HEAD
     * probe: a 4xx or a refused HEAD there reads as "dead URL" and the
     * players fall back, discarding a perfectly playable stream.
     */
    fun isSaavnUrl(url: String): Boolean = url.contains("saavncdn.com", ignoreCase = true)

    /**
     * Whether the one-time stale-YouTube-cache purge (#551) should run: JioSaavn
     * is on and the purge has not completed yet. Rows written before JioSaavn
     * existed pin tracks to ~150 kbps YouTube streams (a cached serve never
     * re-races), so they are deleted once; JioSaavn rows (itag 0) always survive.
     */
    fun shouldPurgeYouTubeCache(
        jioSaavnEnabled: Boolean,
        alreadyPurged: Boolean,
    ): Boolean = jioSaavnEnabled && !alreadyPurged
}