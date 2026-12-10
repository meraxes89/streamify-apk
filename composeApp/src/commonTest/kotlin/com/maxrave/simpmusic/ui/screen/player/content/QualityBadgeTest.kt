package com.maxrave.simpmusic.ui.screen.player.content

import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.simpmusic.viewModel.deriveExtractSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QualityBadgeTest {
    @Test
    fun upgradingWinsOverKnownBitrate() {
        assertEquals(QualityBadge.Upgrading, qualityBadge(320_000, isUpgrading = true))
        assertEquals(QualityBadge.Upgrading, qualityBadge(null, isUpgrading = true))
        assertEquals(QualityBadge.Upgrading, qualityBadge(128_000, isUpgrading = true))
    }

    @Test
    fun highQualityAtAndAbove256kbpsOnly() {
        assertEquals(QualityBadge.HighQuality, qualityBadge(256_000, isUpgrading = false))
        assertEquals(QualityBadge.HighQuality, qualityBadge(320_000, isUpgrading = false))
        assertEquals(QualityBadge.Hidden, qualityBadge(255_000, isUpgrading = false))
        assertEquals(QualityBadge.Hidden, qualityBadge(160_000, isUpgrading = false))
        assertEquals(QualityBadge.Hidden, qualityBadge(null, isUpgrading = false))
        assertEquals(QualityBadge.Hidden, qualityBadge(-1, isUpgrading = false))
        assertEquals(QualityBadge.Hidden, qualityBadge(0, isUpgrading = false))
    }

    private fun format(
        itag: Int,
        bitrate: Int? = null,
        audioUrl: String? = null,
    ) = NewFormatEntity(
        videoId = "vid",
        itag = itag,
        mimeType = "audio/mp4",
        codecs = "mp4a.40.2",
        bitrate = bitrate,
        sampleRate = null,
        contentLength = null,
        loudnessDb = null,
        lengthSeconds = 200,
        playbackTrackingVideostatsPlaybackUrl = null,
        playbackTrackingAtrUrl = null,
        playbackTrackingVideostatsWatchtimeUrl = null,
        cpn = null,
        audioUrl = audioUrl,
    )

    @Test
    fun deriveSourceFromCachedRow() {
        // JioSaavn rows carry itag 0; the label claims bitrate only when the row has one.
        assertEquals("JioSaavn \u00b7 320 kbps AAC", deriveExtractSource(format(itag = 0, bitrate = 320_000)))
        assertEquals("JioSaavn \u00b7 AAC", deriveExtractSource(format(itag = 0)))
        assertEquals(
            "JioSaavn \u00b7 320 kbps AAC",
            deriveExtractSource(format(itag = 140, bitrate = 320_000, audioUrl = "https://aac.saavncdn.com/x.mp4")),
        )
        assertEquals("YouTube", deriveExtractSource(format(itag = 140, bitrate = 128_000)))
        assertEquals("YouTube", deriveExtractSource(format(itag = 251)))
        assertNull(deriveExtractSource(null))
    }
}