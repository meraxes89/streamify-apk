package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube

/**
 * Fallback default wired before Koin installs [AndroidVideoExtractionRuntime] onto
 * [YouTube.videoStreamExtractor]. Keeps exactly one [InnerTubeXVideoExtractor] instance
 * backed by a canonical [DefaultVisitorDataSession] and falls through to
 * [DirectInnerTubeVideoExtractor] (which carries the PipePipe/BravePipe fallback).
 */
internal actual fun createDefaultVideoStreamExtractor(youTube: YouTube): VideoStreamExtractor {
    val visitorSession =
        DefaultVisitorDataSession(
            initialVisitorData = { youTube.visitorData },
            fetcher = { youTube.visitorData() },
            onVisitorDataUpdated = { updated -> youTube.visitorData = updated },
        )
    val primary =
        InnerTubeXVideoExtractor(
            cookieProvider = { youTube.cookie },
            visitorDataProvider = { visitorSession.ensureVisitorData().takeIf { it.isNotBlank() } },
            localeProvider = { youTube.locale.gl to youTube.locale.hl },
        )
    return TieredVideoStreamExtractor(
        primary = primary,
        fallback = DirectInnerTubeVideoExtractor(youTube),
    )
}
