package com.streamify.notifications

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DataStoreNotificationStoreTest {
    @Test
    fun commitSyncSuccessPersistsPayloadSeqPollDiagnosticsAndPerOriginEtag() = runTest {
        val store = DataStoreNotificationStore(dataStoreManager = null)
        val origin1 = "https://notifications.streamify.app/v1/notification.json"
        val origin2 = "https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/announcement/notification.json"

        store.commitSyncSuccess(
            origin = origin1,
            etag = "\"etag-1\"",
            seq = 7L,
            payloadJson = """{"seq":7}""",
            pollIntervalHours = 4,
            diagnostics = NotificationDiagnosticsSnapshot(
                lastSyncAtEpochMs = 1000L,
                lastSyncOrigin = origin1,
                lastHttpStatus = 200,
                verifiedKeyId = "notif-2026-primary",
                currentSeq = 7L,
                pollIntervalHours = 4,
            ),
        )
        store.commitSyncSuccess(
            origin = origin2,
            etag = "\"etag-2\"",
            seq = 8L,
            payloadJson = """{"seq":8}""",
            pollIntervalHours = 12,
            diagnostics = NotificationDiagnosticsSnapshot(currentSeq = 8L, pollIntervalHours = 12),
        )

        assertEquals(mapOf(origin1 to "\"etag-1\"", origin2 to "\"etag-2\""), store.getEtags())
        assertEquals(8L, store.getState(todayEpochDay = 20_000L).lastAcceptedSeq)
        assertEquals("""{"seq":8}""", store.getLatestPayloadJson())
        assertEquals(12, store.getPollIntervalHours())
        assertEquals(8L, store.getDiagnostics().currentSeq)
    }

    @Test
    fun updateActiveAndScheduledAppliesAtomicDeltas() = runTest {
        val store = DataStoreNotificationStore(dataStoreManager = null)
        store.updateActiveAndScheduled(
            addActiveIds = setOf("a1", "a2"),
            addScheduledIds = setOf("s1", "s2"),
        )
        store.updateActiveAndScheduled(
            removeActiveIds = setOf("a1"),
            addActiveIds = setOf("s1"),
            removeScheduledIds = setOf("s1"),
            addScheduledIds = setOf("s3"),
        )

        val state = store.getState(todayEpochDay = 20_000L)
        assertEquals(setOf("a2", "s1"), state.activeTrayIds)
        assertEquals(setOf("s2", "s3"), state.scheduledIds)
    }

    @Test
    fun markDeliveredResetsDailyCapWhenLocalDayAdvances() = runTest {
        val store = DataStoreNotificationStore(dataStoreManager = null)
        store.markDelivered("n1", nowEpochMs = 1000L, todayEpochDay = 20_000L)
        store.markDelivered("n2", nowEpochMs = 2000L, todayEpochDay = 20_000L)
        assertEquals(2, store.getState(todayEpochDay = 20_000L).deliveredTodayCount)

        // Next local day starts with 0 before any delivery, then 1 after first delivery
        assertEquals(0, store.getState(todayEpochDay = 20_001L).deliveredTodayCount)
        store.markDelivered("n3", nowEpochMs = 90_000_000L, todayEpochDay = 20_001L)
        val nextState = store.getState(todayEpochDay = 20_001L)
        assertEquals(1, nextState.deliveredTodayCount)
        assertEquals(setOf("n1", "n2", "n3"), nextState.deliveredIds)
    }
}
