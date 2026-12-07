package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.DeviceFormFactor
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.PlaybackContextFact
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.UtilityScope
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Pillar1ResilienceTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun v2V3LegacyReplayAndUnknownEnumGate() {
        val legacyJson = """
            {
              "cursor": 42,
              "schemaVersion": 3,
              "signal": {
                "type": "com.streamify.brain.api.Signal.Played",
                "id": "legacy-1",
                "atEpochMs": 1700000000000,
                "localHourOfDay": 20,
                "trackKey": {"value": "yt:abc"},
                "playedMs": 180000,
                "durationMs": 200000,
                "engagedLyrics": true
              }
            }
        """.trimIndent()
        val decoded = json.decodeFromString(SignalEnvelope.serializer(), legacyJson)
        assertEquals(42L, decoded.cursor)
        val played = decoded.signal as Signal.Played
        assertEquals(null, played.playbackContext)
        assertEquals(null, played.lyricsInteraction)
        assertEquals(null, played.surfaceFacts)
        assertEquals(0, played.consecutiveSameTrackLoopIndex)

        // Unknown enum wire value maps cleanly to UNKNOWN fallback
        val futureSpace = json.decodeFromString(AcousticSpace.serializer(), "\"HOLOGRAPHIC_POD\"")
        assertEquals(AcousticSpace.UNKNOWN, futureSpace)
        val futureForm = json.decodeFromString(DeviceFormFactor.serializer(), "\"SMART_GLASSES\"")
        assertEquals(DeviceFormFactor.UNKNOWN, futureForm)
    }

    @Test
    fun crashMidSessionHindsightGate() {
        val pipeline = Pillar1Pipeline()
        val tail = (1..10).map { i ->
            SignalEnvelope(
                cursor = 100L + i,
                signal = Signal.Played(
                    id = "crash-$i",
                    atEpochMs = 50_000_000L + i * 200_000L,
                    localHourOfDay = 1,
                    trackKey = TrackKey("night-pop-$i"),
                    playedMs = 200_000L,
                    durationMs = 200_000L,
                    playbackContext = PlaybackContextFact(
                        acousticSpaceAtStart = AcousticSpace.PRIVATE_BUBBLE,
                        acousticSpaceAtEnd = AcousticSpace.PRIVATE_BUBBLE,
                        screenInteractiveAtEnd = false,
                    ),
                ),
            )
        }
        val (reconciledState, interpreted) = pipeline.reconcileOnBoot(
            tailEnvelopes = tail,
            state = Pillar1PersistedState(lastCursorSeq = 100L),
        )
        assertEquals(10, interpreted.size)
        assertTrue(interpreted.all { it.utilityScope == UtilityScope.SLEEP })
        assertTrue(interpreted.all { it.effectivePrivateTasteWeight == 0.0f })
        assertEquals(110L, reconciledState.lastCursorSeq)
    }

    @Test
    fun clockSkewAndFuzzGate() {
        val pipeline = Pillar1Pipeline()
        var state = Pillar1PersistedState()
        val env1 = SignalEnvelope(
            cursor = 1L,
            signal = Signal.Played(
                id = "t1",
                atEpochMs = 10_000_000L,
                localHourOfDay = 12,
                trackKey = TrackKey("a"),
                playedMs = 180_000L,
                durationMs = 180_000L,
            ),
        )
        val (s1, _) = pipeline.stageSignal(
            env1,
            state,
            com.streamify.brain.config.Pillar1Config(),
            com.streamify.brain.config.WeightPolicy(),
        )
        state = s1

        // Backward clock jump (-3_600_000L) + huge duration
        val env2 = SignalEnvelope(
            cursor = 2L,
            signal = Signal.Played(
                id = "t2",
                atEpochMs = 6_400_000L,
                localHourOfDay = 11,
                trackKey = TrackKey("b"),
                playedMs = Long.MAX_VALUE,
                durationMs = Long.MAX_VALUE,
            ),
        )
        val (s2, _) = pipeline.stageSignal(
            env2,
            state,
            com.streamify.brain.config.Pillar1Config(),
            com.streamify.brain.config.WeightPolicy(),
        )
        val (s3, interpreted) = pipeline.flushSession(s2)
        assertTrue(s3.clockSkewResets >= 1)
        assertTrue(interpreted.all { it.effectivePrivateTasteWeight.isFinite() })
        assertFalse(interpreted.any { it.effectivePrivateTasteWeight.isNaN() })
    }

    @Test
    fun memoryAndSerializationBudgetGate() {
        var table = ArtistLanguageTable()
        for (i in 1..3_000) {
            table = table.record("artist-$i", LinguisticDomain.HI, i.toLong())
        }
        assertTrue(table.entries.size <= ArtistLanguageTable.MAX_ENTRIES)

        var blocklist = emptyList<SocialCollisionEntry>()
        for (i in 1..300) {
            blocklist = AcousticSpaceIsolator.recordSocialMismatch(
                blocklist,
                "track-$i",
                AcousticSpace.VEHICLE,
                1_000_000L + i,
            )
        }
        assertTrue(blocklist.size <= AcousticSpaceIsolator.MAX_SOCIAL_BLOCKLIST)

        val state = Pillar1PersistedState(
            artistLanguageTable = table,
            socialCollisionBlocklist = blocklist,
        )
        val encoded = json.encodeToString(Pillar1PersistedState.serializer(), state)
        assertTrue(encoded.length <= 160 * 1024, "Expected compact serialized state, got ${encoded.length} chars")
    }
}
