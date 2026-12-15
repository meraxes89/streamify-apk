package com.streamify.playback.session.shadow

import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.core.activePlaybackQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The read-only Shadow Mode comparator (issue #657 acceptance): an aligned
 * legacy feed produces zero divergences, while epoch drift and quality flips
 * the shadow could not mirror are reported through the structured sink.
 */
class PlaybackEngineShadowTest {
    private var now = 10_000L
    private val clock = { now }

    private class Collector : ShadowDivergenceSink {
        val divergences = mutableListOf<ShadowDivergence>()

        override fun onDivergence(divergence: ShadowDivergence) {
            divergences += divergence
        }
    }

    private fun comparator(collector: Collector): PlaybackEngineShadowComparator =
        PlaybackEngineShadowComparator(
            config = com.streamify.playback.core.PlaybackEngineConfig(),
            sink = collector,
            clockMs = clock,
        )

    private fun key(
        mediaId: String,
        variant: String,
    ) = ContentKey(StreamProvider.YOUTUBE, mediaId, variant)

    private fun snapshot(
        mediaId: String,
        playing: Boolean,
        contentKey: ContentKey,
        positionMs: Long = 0L,
        queueIndex: Int = 0,
    ) = LivePlaybackSnapshot(
        mediaId = mediaId,
        queueIndex = queueIndex,
        isPlaying = playing,
        positionMs = positionMs,
        activeContentKey = contentKey,
        activeBitrateBps = contentKey.variant.toIntOrNull(),
    )

    private fun trackChangedEvent(
        mediaId: String,
        epochValue: Long,
        queueIndex: Int = 0,
    ) = PlaybackDomainEvent.LogicalTrackChanged(
        epoch = EpochId(epochValue),
        mediaId = mediaId,
        queueIndex = queueIndex,
        reason = com.streamify.playback.contract.TrackChangeReason.USER_SELECT,
    )

    @Test
    fun alignedLegacyFeedProducesNoDivergences() {
        val collector = Collector()
        val shadow = comparator(collector)

        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251"), positionMs = 0L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251"), positionMs = 5_000L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = false, contentKey = key("track-1", "251"), positionMs = 7_000L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251"), positionMs = 7_000L))

        assertTrue(collector.divergences.isEmpty(), collector.divergences.joinToString { it.asLogLine() })
        // While playing, the shadow honours #606: exactly one PRIMARY owning the lease.
        val primary = shadow.state.primarySlot
        assertEquals(SlotRole.PRIMARY, primary?.role)
        assertEquals(primary?.slotId, shadow.state.audioLease?.ownerSlot)
        assertEquals(1, shadow.state.slots.count { it.role != SlotRole.IDLE })
    }

    @Test
    fun legacyQualityFlipIsMirroredThroughTheRealUpgradeCycle() {
        val collector = Collector()
        val shadow = comparator(collector)

        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))

        // The legacy stack hot-swaps to a 320 kbps rendition: the shadow must replay
        // the full ticket -> staging -> commit cycle, not a shortcut.
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "320000"), positionMs = 1_000L))

        assertTrue(collector.divergences.isEmpty(), collector.divergences.joinToString { it.asLogLine() })
        val quality = shadow.state.activePlaybackQuality
        assertEquals(key("track-1", "320000"), quality?.key)
        assertEquals(320_000, quality?.bitrateBps)
        // Post-commit the engine holds the promoted PRIMARY plus the old rendition
        // demoted to a paused 10 s OUTGOING_WATCH (#575) — 2 non-IDLE slots.
        assertEquals(1, shadow.state.slots.count { it.role == SlotRole.PRIMARY })
        assertEquals(1, shadow.state.slots.count { it.role == SlotRole.OUTGOING_WATCH })

        // Past the watch window, the next live tick expires the watched slot.
        now += 10_000L
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "320000"), positionMs = 1_000L))

        assertTrue(collector.divergences.isEmpty(), collector.divergences.joinToString { it.asLogLine() })
        assertEquals(1, shadow.state.slots.count { it.role != SlotRole.IDLE })
        assertEquals(key("track-1", "320000"), shadow.state.activePlaybackQuality?.key)
    }

    @Test
    fun epochDriftBehindHealsByReloadAndAheadIsReportedOnce() {
        val collector = Collector()
        val shadow = comparator(collector)

        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))
        assertTrue(collector.divergences.isEmpty())

        // The legacy fence advances to 2 while snapshots still show track-1
        // (missed transition in the mirror): the shadow heals by reloading the
        // mirrored track onto its own epoch-2 instance instead of reporting
        // the same drift forever.
        shadow.onLiveDomainEvent(trackChangedEvent("track-2", epochValue = 2L, queueIndex = 1))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))
        assertEquals(EpochId(2L), shadow.state.epoch)
        assertTrue(collector.divergences.isEmpty(), collector.divergences.joinToString { it.asLogLine() })

        // The announced track-2 now actually appears: the shadow loads it (its
        // fence runs one ahead of the live count) — reported exactly once even
        // though the snapshot repeats.
        shadow.onLiveSnapshot(snapshot("track-2", playing = true, contentKey = key("track-2", "251"), queueIndex = 1))
        shadow.onLiveSnapshot(snapshot("track-2", playing = true, contentKey = key("track-2", "251"), queueIndex = 1))

        val epochDivergences = collector.divergences.filter { it.kind == ShadowDivergenceKind.EPOCH }
        assertEquals(1, epochDivergences.size)
        assertEquals("2", epochDivergences.single().live)
        assertEquals("3", epochDivergences.single().shadow)
    }

    @Test
    fun unmirroredTrackChangeIsReportedAsEpochDrift() {
        val collector = Collector()
        val shadow = comparator(collector)

        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))

        // A snapshot reveals a mediaId the live events never announced: the shadow
        // mirrors the load (its fence advances to 2) while the live fence stays at 1.
        shadow.onLiveSnapshot(snapshot("track-2", playing = true, contentKey = key("track-2", "251"), queueIndex = 1))

        val epochDivergences = collector.divergences.filter { it.kind == ShadowDivergenceKind.EPOCH }
        assertEquals(1, epochDivergences.size)
        assertEquals("1", epochDivergences.single().live)
        assertEquals("2", epochDivergences.single().shadow)
    }

    @Test
    fun qualityFlipWhilePausedIsReported() {
        val collector = Collector()
        val shadow = comparator(collector)

        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = false, contentKey = key("track-1", "251")))
        assertTrue(collector.divergences.isEmpty())

        // The legacy stack upgraded while paused; the shadow's upgrade path is
        // gated on active playback, so the projection cannot follow — exactly the
        // divergence Shadow Mode exists to record.
        shadow.onLiveSnapshot(snapshot("track-1", playing = false, contentKey = key("track-1", "320000")))

        val qualityDivergences = collector.divergences.filter { it.kind == ShadowDivergenceKind.QUALITY }
        assertEquals(1, qualityDivergences.size)
        assertEquals("yt:track-1:320000", qualityDivergences.single().live)
        assertEquals("yt:track-1:251", qualityDivergences.single().shadow)
    }

    @Test
    fun resetClearsShadowState() {
        val collector = Collector()
        val shadow = comparator(collector)
        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))

        shadow.reset()

        assertEquals(0L, shadow.state.epoch.value)
        assertEquals(0, shadow.state.slots.count { it.role != SlotRole.IDLE })
        // After reset the comparator re-mirrors from scratch with no divergence.
        shadow.onLiveDomainEvent(trackChangedEvent("track-1", epochValue = 1L))
        shadow.onLiveSnapshot(snapshot("track-1", playing = true, contentKey = key("track-1", "251")))
        assertTrue(collector.divergences.isEmpty(), collector.divergences.joinToString { it.asLogLine() })
    }
}
