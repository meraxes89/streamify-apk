package com.maxrave.simpmusic.ui.screen.player.content

import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.ActivePlaybackQuality
import com.maxrave.domain.repository.QualityUpgradePhase
import com.maxrave.simpmusic.viewModel.deriveExtractSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the single-authority badge mapping (ADR-028): the tier reads only the
 * engine-published [ActivePlaybackQuality] — a catalog row at 320 kbps can
 * never resurrect "High quality" over 128k YouTube audio after an aborted
 * swap, because that row is not an input here at all.
 */
class QualityBadgeTest {
    private fun active(
        phase: QualityUpgradePhase = QualityUpgradePhase.IDLE,
        source: ActiveAudioSource = ActiveAudioSource.YOUTUBE,
        bitrateBps: Int? = null,
    ) = ActivePlaybackQuality(
        playbackEpoch = 1L,
        mediaId = "video-a",
        source = source,
        phase = phase,
        verifiedBitrateBps = bitrateBps,
    )

    @Test
    fun resolvingAndPreparingShowUpgrading() {
        assertEquals(QualityBadge.Upgrading, qualityBadge(active(phase = QualityUpgradePhase.RESOLVING)))
        assertEquals(
            QualityBadge.Upgrading,
            qualityBadge(active(phase = QualityUpgradePhase.PREPARING_SWAP, bitrateBps = 320_000)),
        )
        assertEquals(
            QualityBadge.Upgrading,
            qualityBadge(active(phase = QualityUpgradePhase.RESOLVING, bitrateBps = 128_000)),
        )
    }

    @Test
    fun highQualityAtOrAbove256FromLiveEngine() {
        assertEquals(QualityBadge.HighQuality, qualityBadge(active(bitrateBps = 256_000)))
        assertEquals(
            QualityBadge.HighQuality,
            qualityBadge(
                active(
                    phase = QualityUpgradePhase.LIVE_UPGRADED,
                    source = ActiveAudioSource.SAAVN,
                    bitrateBps = 320_000,
                ),
            ),
        )
    }

    @Test
    fun abortedSwapStaysHiddenOnYouTubeAudio() {
        // G5a: the Saavn row landed in the catalog, the swap aborted, and the
        // engine honestly reports YouTube/128k — no false "High quality".
        assertEquals(
            QualityBadge.Hidden,
            qualityBadge(active(source = ActiveAudioSource.YOUTUBE, bitrateBps = 128_000)),
        )
    }

    @Test
    fun belowThresholdUnknownAndMissingStayHidden() {
        assertEquals(QualityBadge.Hidden, qualityBadge(active(bitrateBps = 255_000)))
        assertEquals(QualityBadge.Hidden, qualityBadge(active(bitrateBps = 160_000)))
        assertEquals(QualityBadge.Hidden, qualityBadge(active(bitrateBps = null)))
        assertEquals(QualityBadge.Hidden, qualityBadge(active(bitrateBps = -1)))
        assertEquals(QualityBadge.Hidden, qualityBadge(active(bitrateBps = 0)))
        assertEquals(QualityBadge.Hidden, qualityBadge(null))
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
        assertEquals("JioSaavn · 320 kbps AAC", deriveExtractSource(format(itag = 0, bitrate = 320_000)))
        assertEquals("JioSaavn · AAC", deriveExtractSource(format(itag = 0)))
        assertEquals(
            "JioSaavn · 320 kbps AAC",
            deriveExtractSource(format(itag = 140, bitrate = 320_000, audioUrl = "https://aac.saavncdn.com/x.mp4")),
        )
        assertEquals("YouTube", deriveExtractSource(format(itag = 140, bitrate = 128_000)))
        assertEquals("YouTube", deriveExtractSource(format(itag = 251)))
        assertNull(deriveExtractSource(null))
    }
}
