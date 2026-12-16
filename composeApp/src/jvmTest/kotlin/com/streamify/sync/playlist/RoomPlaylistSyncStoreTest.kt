package com.streamify.sync.playlist

import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGPlaylistMetaDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.PlaneGTrackDto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomPlaylistSyncStoreTest {
    @Test
    fun applySnapshotAndDeltaDelegateToPlaylistCollabDao() =
        runTest {
            var savedCursor: PlaylistSyncCursorEntity? = null
            val insertedPairs = mutableListOf<PairSongLocalPlaylist>()
            var resetUserId: String? = "unset"

            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getCursor" -> savedCursor
                        "upsertCursor" -> {
                            savedCursor = args?.get(0) as? PlaylistSyncCursorEntity
                            Unit
                        }
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 7L, title = "Roadtrip", syncId = "pl-1")
                        "insertPlaylist" -> 7L
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { insertedPairs.add(it) }
                            Unit
                        }
                        "getPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getAllPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "resetForAccountSwitch" -> {
                            resetUserId = args?.get(0) as? String
                            Unit
                        }
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao, nowMs = { 1234L })
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "editor",
                    snapshotSeq = 42L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-1", ownerId = "u1", name = "Roadtrip", isCollaborative = true, memberCount = 2),
                    members = listOf(PlaneGMemberDto(userId = "u2", role = "editor", displayName = "Bob")),
                    tracks = listOf(PlaneGTrackDto(trackId = "trk-1", sortKey = "V", entryEpoch = 5L, addedBy = "u2")),
                ),
            )
            assertEquals(42L, store.getCursor("pl-1"))
            assertEquals(1, insertedPairs.size)
            assertEquals("trk-1", insertedPairs.single().songId)

            val deltaApplied =
                store.applyDeltaOp(
                    "pl-1",
                    PlaneGOplogEntryDto(
                        seq = 43L,
                        actorId = "u2",
                        opKind = "track_added",
                        targetKey = "trk-2",
                        payload = buildJsonObject { put("sort_key", "W") },
                    ),
                )
            assertTrue(deltaApplied)

            val needsSnapshot =
                store.applyDeltaOp(
                    "pl-1",
                    PlaneGOplogEntryDto(seq = 44L, opKind = "member_joined", targetKey = "u3"),
                )
            assertFalse(needsSnapshot)

            store.resetForAccountSwitch("u-new")
            assertEquals("u-new", resetUserId)
        }
}
