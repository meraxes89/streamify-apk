package com.maxrave.media3.di

import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.ActivePlaybackQuality
import com.maxrave.domain.repository.QualityUpgradePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Pins the badge-authority holder (ADR-028): resolver writes adopt the
 * adapter's epoch, stale-epoch publishes are dropped, and provenance updates
 * preserve the published phase.
 */
class ActivePlaybackQualityStateTest {
    @Before
    fun resetHolder() {
        ActivePlaybackQualityState.clear()
        ActivePlaybackQualityState.setAdapterEpoch(0L)
    }

    private fun quality(
        epoch: Long = 1L,
        mediaId: String = "track-a",
        source: ActiveAudioSource = ActiveAudioSource.YOUTUBE,
        phase: QualityUpgradePhase = QualityUpgradePhase.RESOLVING,
        bitrateBps: Int? = null,
    ) = ActivePlaybackQuality(epoch, mediaId, source, phase, bitrateBps)

    @Test
    fun resolverPublishAdoptsAdapterEpoch() {
        ActivePlaybackQualityState.clear()
        ActivePlaybackQualityState.setAdapterEpoch(7L)

        ActivePlaybackQualityState.publishFromResolver(
            mediaId = "track-a",
            source = ActiveAudioSource.YOUTUBE,
            phase = QualityUpgradePhase.RESOLVING,
            verifiedBitrateBps = null,
        )

        val published = ActivePlaybackQualityState.flow.value
        assertEquals(7L, published?.playbackEpoch)
        assertEquals(QualityUpgradePhase.RESOLVING, published?.phase)
    }

    @Test
    fun staleEpochPublishIsDropped() {
        ActivePlaybackQualityState.clear()
        ActivePlaybackQualityState.setAdapterEpoch(3L)
        ActivePlaybackQualityState.publish(quality(epoch = 3L))

        ActivePlaybackQualityState.publish(quality(epoch = 2L, phase = QualityUpgradePhase.IDLE))

        assertEquals(3L, ActivePlaybackQualityState.flow.value?.playbackEpoch)
        assertEquals(QualityUpgradePhase.RESOLVING, ActivePlaybackQualityState.flow.value?.phase)
    }

    @Test
    fun stalePublishDroppedEvenAfterClear() {
        // ADR-029 review: the drop floor is adapterEpoch itself, so a delayed
        // write from a superseded instance cannot resurrect after clear().
        ActivePlaybackQualityState.setAdapterEpoch(5L)
        ActivePlaybackQualityState.publish(quality(epoch = 5L))
        ActivePlaybackQualityState.clear()

        ActivePlaybackQualityState.publish(quality(epoch = 4L, phase = QualityUpgradePhase.IDLE))

        assertNull(ActivePlaybackQualityState.flow.value)
    }

    @Test
    fun resolverPublishForOtherTrackDroppedWhileEpochOwned() {
        // Precache chunk-0 writes for the next track must not overwrite the
        // playing track's badge within the same epoch (ADR-029 review).
        ActivePlaybackQualityState.setAdapterEpoch(2L)
        ActivePlaybackQualityState.publish(quality(epoch = 2L, mediaId = "track-a"))

        ActivePlaybackQualityState.publishFromResolver(
            mediaId = "track-b",
            source = ActiveAudioSource.SAAVN,
            phase = QualityUpgradePhase.RESOLVING,
            verifiedBitrateBps = null,
        )

        assertEquals("track-a", ActivePlaybackQualityState.flow.value?.mediaId)
    }

    @Test
    fun provenanceUpdatePreservesPhaseAndFillsBitrate() {
        ActivePlaybackQualityState.clear()
        ActivePlaybackQualityState.setAdapterEpoch(1L)
        ActivePlaybackQualityState.publish(quality())

        ActivePlaybackQualityState.updateProvenance("track-a", ActiveAudioSource.YOUTUBE, 160_000)

        val updated = ActivePlaybackQualityState.flow.value
        assertEquals(QualityUpgradePhase.RESOLVING, updated?.phase)
        assertEquals(160_000, updated?.verifiedBitrateBps)

        // A provenance update for another track never touches the holder.
        ActivePlaybackQualityState.updateProvenance("track-b", ActiveAudioSource.SAAVN, 320_000)
        assertEquals(160_000, ActivePlaybackQualityState.flow.value?.verifiedBitrateBps)
    }

    @Test
    fun clearEmptiesHolder() {
        ActivePlaybackQualityState.setAdapterEpoch(1L)
        ActivePlaybackQualityState.publish(quality())
        ActivePlaybackQualityState.clear()
        assertNull(ActivePlaybackQualityState.flow.value)
    }
}
