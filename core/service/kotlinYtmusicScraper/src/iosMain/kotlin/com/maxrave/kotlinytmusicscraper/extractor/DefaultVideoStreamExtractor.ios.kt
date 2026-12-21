package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube

internal actual fun createDefaultVideoStreamExtractor(youTube: YouTube): VideoStreamExtractor =
    DirectInnerTubeVideoExtractor(youTube)
