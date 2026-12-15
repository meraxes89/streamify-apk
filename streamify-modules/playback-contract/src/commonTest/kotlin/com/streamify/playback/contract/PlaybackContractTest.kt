package com.streamify.playback.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackContractTest {
    @Test
    fun contentKeyFormatsAndParsesRoundTrip() {
        val yt = ContentKey(StreamProvider.YOUTUBE, "dQw4w9WgXcQ", "251")
        assertEquals("yt:dQw4w9WgXcQ:251", yt.cacheKey)
        assertEquals(yt, ContentKey.parse(yt.cacheKey))

        val saavn = ContentKey(StreamProvider.SAAVN, "id2gRF_H", "320000")
        assertEquals("saavn:id2gRF_H:320000", saavn.cacheKey)
        assertEquals(saavn, ContentKey.parse(saavn.cacheKey))

        assertNotEquals(yt.cacheKey, saavn.cacheKey)
    }

    @Test
    fun contentKeyRejectsMalformedInputs() {
        assertFailsWith<IllegalArgumentException> {
            ContentKey(StreamProvider.YOUTUBE, "", "251")
        }
        assertFailsWith<IllegalArgumentException> {
            ContentKey(StreamProvider.SAAVN, "abc:def", "320")
        }
        assertFailsWith<IllegalArgumentException> {
            ContentKey(StreamProvider.SAAVN, "abc", "320:aac")
        }

        assertNull(ContentKey.parse("bare_video_id"))
        assertNull(ContentKey.parse("bogus:abc:123"))
        assertNull(ContentKey.parse("yt::251"))
        assertNull(ContentKey.parse("yt:abc:"))
        assertNull(ContentKey.parse("yt:a:b:c"))
    }

    @Test
    fun epochIdIsNonNegativeAndMonotonic() {
        val e0 = EpochId.INITIAL
        val e1 = e0.next()
        val e2 = e1.next()
        assertEquals(0L, e0.value)
        assertEquals(1L, e1.value)
        assertEquals(2L, e2.value)
        assertFailsWith<IllegalArgumentException> { EpochId(-1L) }
    }

    @Test
    fun streamPlanEventsExposeLeaseEpochAndMediaId() {
        val epoch = EpochId(7L)
        val initialLease =
            StreamLease(
                epoch = epoch,
                mediaId = "track-1",
                contentKey = ContentKey(StreamProvider.YOUTUBE, "track-1", "251"),
                uri = "https://example.com/yt.webm",
                format = AudioFormatDescriptor(mimeType = "audio/webm", bitrateBps = 160_000),
            )
        val upgradeLease =
            StreamLease(
                epoch = epoch,
                mediaId = "track-1",
                contentKey = ContentKey(StreamProvider.SAAVN, "saavn-99", "320000"),
                uri = "https://example.com/saavn.mp4",
                format = AudioFormatDescriptor(mimeType = "audio/mp4", bitrateBps = 320_000),
            )

        val initialEvent: StreamPlanEvent = StreamPlanEvent.InitialLease(initialLease)
        val upgradeEvent: StreamPlanEvent = StreamPlanEvent.UpgradeCandidateLease(upgradeLease)

        assertEquals(epoch, initialEvent.epoch)
        assertEquals("track-1", initialEvent.mediaId)
        assertEquals(epoch, upgradeEvent.epoch)
        assertEquals("track-1", upgradeEvent.mediaId)
    }

    @Test
    fun slotTargetSpecEnforcesIdleAndVolumeInvariants() {
        assertFailsWith<IllegalArgumentException> {
            SlotTargetSpec(
                slotId = SlotId(0),
                role = SlotRole.IDLE,
                lease = null,
                playWhenReady = true,
                volume = 0f,
                ownsDspSink = false,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SlotTargetSpec(
                slotId = SlotId(0),
                role = SlotRole.IDLE,
                lease = null,
                playWhenReady = false,
                volume = 0f,
                ownsDspSink = true,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SlotTargetSpec(
                slotId = SlotId(0),
                role = SlotRole.PRIMARY,
                lease = null,
                playWhenReady = false,
                volume = 1.5f,
                ownsDspSink = true,
            )
        }
    }

    @Test
    fun domainEventsSeparateLogicalTrackChangeFromQualityUpgrade() {
        val epoch = EpochId(3L)
        val ytKey = ContentKey(StreamProvider.YOUTUBE, "v1", "251")
        val saavnKey = ContentKey(StreamProvider.SAAVN, "s1", "320000")

        val events: List<PlaybackDomainEvent> =
            listOf(
                PlaybackDomainEvent.LogicalTrackChanged(
                    epoch = epoch,
                    mediaId = "v1",
                    queueIndex = 0,
                    reason = TrackChangeReason.USER_SELECT,
                ),
                PlaybackDomainEvent.StreamQualityUpgraded(
                    epoch = epoch,
                    mediaId = "v1",
                    previousKey = ytKey,
                    newKey = saavnKey,
                    verifiedBitrateBps = 320_000,
                ),
            )

        assertEquals(1, events.count { it is PlaybackDomainEvent.LogicalTrackChanged })
        assertTrue(events.last() is PlaybackDomainEvent.StreamQualityUpgraded)
    }
}
