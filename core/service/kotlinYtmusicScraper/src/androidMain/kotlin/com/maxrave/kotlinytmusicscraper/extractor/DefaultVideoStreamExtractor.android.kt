package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube

internal actual fun createDefaultVideoStreamExtractor(youTube: YouTube): VideoStreamExtractor {
    val cookieProvider: () -> String? = { youTube.cookie }
    val visitorDataProvider: suspend () -> String? = { youTube.visitorData }
    val localeProvider: () -> Pair<String, String> = { youTube.locale.gl to youTube.locale.hl }
    return HedgedVideoExtractionPipeline(
        primaryExtractor =
            InnerTubeXVideoExtractor(
                cookieProvider = cookieProvider,
                visitorDataProvider = visitorDataProvider,
                localeProvider = localeProvider,
            ),
        hedgeExtractor =
            InnerTubeXVideoExtractor(
                cookieProvider = cookieProvider,
                visitorDataProvider = visitorDataProvider,
                localeProvider = localeProvider,
                clientOverrideId = InnerTubeXVideoExtractor.VISIONOS_CLIENT,
            ),
        fallbackExtractor = DirectInnerTubeVideoExtractor(youTube),
    )
}
