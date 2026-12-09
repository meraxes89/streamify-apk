package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FullWidthItemsAccessibilityTest {
    @Test
    fun buildSongRowStateDescriptionFormatsPlayingAndDownloadedStates() {
        assertNull(
            buildSongRowStateDescription(
                isPlaying = false,
                isDownloaded = false,
                playingLabel = "Playing",
                downloadedLabel = "Downloaded",
            ),
        )
        assertEquals(
            "Playing",
            buildSongRowStateDescription(
                isPlaying = true,
                isDownloaded = false,
                playingLabel = "Playing",
                downloadedLabel = "Downloaded",
            ),
        )
        assertEquals(
            "Downloaded",
            buildSongRowStateDescription(
                isPlaying = false,
                isDownloaded = true,
                playingLabel = "Playing",
                downloadedLabel = "Downloaded",
            ),
        )
        assertEquals(
            "Playing, Downloaded",
            buildSongRowStateDescription(
                isPlaying = true,
                isDownloaded = true,
                playingLabel = "Playing",
                downloadedLabel = "Downloaded",
            ),
        )
    }
}
