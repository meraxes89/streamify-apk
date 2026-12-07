package com.streamify.brain.affect

import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.TrackKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SignalV3MigrationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun v2PlayedRecordDeserializesWithV3Defaults() {
        val current = SignalEnvelope(
            cursor = 7,
            signal = Signal.Played(
                id = "p",
                atEpochMs = 1,
                localHourOfDay = 8,
                trackKey = TrackKey("v"),
                playedMs = 1_000,
                durationMs = 2_000,
            ),
        )
        val v2 = json.encodeToString(current)
            .replace(Regex("\"schemaVersion\":\\d+"), "\"schemaVersion\":2")
            .replace(",\"isExplicitReplay\":false", "")
            .replace(",\"savedOrQueued\":false", "")
            .replace(",\"lyricsEngagedSec\":0", "")
            .replace(",\"audioRouteClass\":\"UNKNOWN\"", "")
            .replace(",\"isPrivateSession\":false", "")

        val decoded = json.decodeFromString<SignalEnvelope>(v2)
        val played = decoded.signal as Signal.Played

        assertEquals(2, decoded.schemaVersion)
        assertFalse(played.isExplicitReplay)
        assertFalse(played.savedOrQueued)
        assertEquals(0, played.lyricsEngagedSec)
        assertEquals(AudioRouteClass.UNKNOWN, played.audioRouteClass)
        assertFalse(played.isPrivateSession)
        assertNull(played.seekBackTargetFraction)
        assertNull(played.stableRouteVolumeDeltaDb)
    }
}
