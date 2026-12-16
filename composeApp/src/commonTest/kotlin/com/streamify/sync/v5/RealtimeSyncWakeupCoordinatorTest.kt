package com.streamify.sync.v5

import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RealtimeSyncWakeupCoordinatorTest {
    @Test
    fun doorbellTriggersOnlyWhenRemoteRevsExceedLocalCursors() = runTest {
        val store = InMemorySyncV5Store()
        store.saveCheckpoint(
            SyncCheckpointRow(
                userId = "u-1",
                deviceId = "dev-1",
                pullCursorRev = 10L,
                activityCursorRev = 5L,
            ),
        )

        var planeASyncCalls = 0
        val dummySocketFactory = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                override suspend fun sendText(text: String) = Unit
                override suspend fun receiveTextOrNull(): String? = null
                override suspend fun close(reason: String) = Unit
            }
        }
        val rtClient = SupabaseRealtimeClient(
            socketFactory = dummySocketFactory,
            networkMonitor = InMemoryNetworkMonitor(),
        )
        val coordinator = RealtimeSyncWakeupCoordinator(
            realtimeClient = rtClient,
            store = store,
            planeBClient = PlaneBEventClient(SupabaseRpcExecutor.default()),
            triggerPlaneASync = { planeASyncCalls++ },
        )

        // Equal revisions -> 0 pulls
        coordinator.handleDoorbell("u-1", "dev-1", remoteLibraryRev = 10L, remoteActivityRev = 5L)
        assertEquals(0, planeASyncCalls)

        // Higher library rev -> triggers Plane A sync
        coordinator.handleDoorbell("u-1", "dev-1", remoteLibraryRev = 11L, remoteActivityRev = 5L)
        assertEquals(1, planeASyncCalls)
    }
}
