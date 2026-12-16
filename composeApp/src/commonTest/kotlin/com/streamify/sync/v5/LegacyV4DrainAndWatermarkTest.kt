package com.streamify.sync.v5

import com.streamify.sync.v5.planeb.PendingPlaybackEvent
import com.streamify.sync.v5.planeb.PersistentPlaybackEventStorage
import com.streamify.sync.v5.planeb.PlaybackQueueState
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LegacyV4DrainAndWatermarkTest {
    @Test
    fun persistentPlaybackEventStorageSurvivesRestartAndRecoversInFlight() = runTest {
        var disk = ""
        val firstProcess = PersistentPlaybackEventStorage(
            readSnapshot = { disk },
            writeSnapshot = { disk = it },
        )
        firstProcess.upsert(
            PendingPlaybackEvent(
                clientEventId = "ev-101",
                trackId = "vid-1",
                playedAtIso = "2026-12-16T12:00:00Z",
                listenedSec = 35,
                state = PlaybackQueueState.IN_FLIGHT,
            ),
        )
        assertTrue(disk.isNotBlank())

        val secondProcess = PersistentPlaybackEventStorage(
            readSnapshot = { disk },
            writeSnapshot = { disk = it },
        )
        val recovered = secondProcess.getById("ev-101")
        assertNotNull(recovered)
        assertEquals(PlaybackQueueState.PENDING, recovered.state)
        assertEquals(35, recovered.listenedSec)
        assertEquals(1, secondProcess.pendingCount())
    }

    @Test
    fun legacyV4DrainBarrierMarksCheckpointOnceAndIsIdempotent() = runTest {
        val store = InMemorySyncV5Store()
        val barrier = LegacyV4DrainBarrier(store = store, coreBridge = null)

        barrier.ensureDrained(userId = "u-1", deviceId = "dev-1")
        val cp = store.getCheckpoint("u-1")
        assertNotNull(cp)
        assertTrue(cp.v4Drained)

        // Second call short-circuits cleanly without overwriting existing cursor fields.
        store.saveCheckpoint(cp.copy(pullCursorRev = 42L, activityCursorRev = 9L))
        barrier.ensureDrained(userId = "u-1", deviceId = "dev-1")
        val after = store.getCheckpoint("u-1")
        assertEquals(42L, after?.pullCursorRev)
        assertEquals(9L, after?.activityCursorRev)
        assertTrue(after?.v4Drained == true)
    }
}
