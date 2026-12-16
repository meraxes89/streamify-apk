package com.streamify.sync.playlist

import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGPlaylistMetaDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.PlaneGTrackDto
import kotlinx.coroutines.flow.flowOf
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
                        "getCursor" -> {
                            savedCursor
                        }
                        "upsertCursor" -> {
                            savedCursor = args?.get(0) as? PlaylistSyncCursorEntity
                            Unit
                        }
                        "getPlaylistBySyncId" -> {
                            LocalPlaylistEntity(id = 7L, title = "Roadtrip", syncId = "pl-1")
                        }
                        "insertPlaylist" -> {
                            7L
                        }
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { insertedPairs.add(it) }
                            Unit
                        }
                        "getPendingOutboxOps" -> {
                            emptyList<PlaylistOutboxOpEntity>()
                        }
                        "getAllPendingOutboxOps" -> {
                            emptyList<PlaylistOutboxOpEntity>()
                        }
                        "getDeadLetterOps" -> {
                            emptyList<PlaylistOutboxOpEntity>()
                        }
                        "resetForAccountSwitch" -> {
                            resetUserId = args?.get(0) as? String
                            Unit
                        }
                        else -> {
                            Unit
                        }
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

    @Test
    fun applySnapshotAndDeltaPreInsertMissingSongsBeforeInsertingPairs() =
        runTest {
            val songs =
                mutableMapOf(
                    "existing-1" to
                        SongEntity(
                            videoId = "existing-1",
                            title = "Already Hydrated",
                            duration = "",
                            durationSeconds = 0,
                            isAvailable = true,
                            isExplicit = false,
                            likeStatus = "INDIFFERENT",
                            videoType = "MUSIC_VIDEO_TYPE_ATV",
                            category = null,
                            resultType = null,
                        ),
                )
            val events = mutableListOf<String>()

            val songRepo =
                Proxy.newProxyInstance(
                    SongRepository::class.java.classLoader,
                    arrayOf(SongRepository::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getSongById" -> {
                            val id = args?.get(0) as String
                            flowOf(songs[id])
                        }
                        "insertSong" -> {
                            val entity = args?.get(0) as SongEntity
                            songs[entity.videoId] = entity
                            events.add("insertSong:${entity.videoId}")
                            flowOf(1L)
                        }
                        else -> {
                            Unit
                        }
                    }
                } as SongRepository

            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> {
                            LocalPlaylistEntity(id = 7L, title = "Roadtrip", syncId = "pl-1")
                        }
                        "insertPlaylist" -> {
                            7L
                        }
                        "insertPair" -> {
                            val pair = args?.get(0) as PairSongLocalPlaylist
                            check(pair.songId in songs) {
                                "FOREIGN KEY constraint failed: ${pair.songId} missing from song table"
                            }
                            events.add("insertPair:${pair.songId}")
                            Unit
                        }
                        else -> {
                            Unit
                        }
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao, songRepository = songRepo, nowMs = { 1234L })
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "editor",
                    snapshotSeq = 10L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-1", ownerId = "u1", name = "Roadtrip"),
                    tracks =
                        listOf(
                            PlaneGTrackDto(trackId = "existing-1", sortKey = "U", entryEpoch = 1L),
                            PlaneGTrackDto(trackId = "missing-1", sortKey = "V", entryEpoch = 2L),
                            PlaneGTrackDto(trackId = "", sortKey = "W", entryEpoch = 3L),
                        ),
                ),
            )

            assertEquals("Already Hydrated", songs["existing-1"]?.title)
            assertTrue("missing-1" in songs)
            assertEquals(
                listOf("insertSong:missing-1", "insertPair:existing-1", "insertPair:missing-1"),
                events,
            )

            val added =
                store.applyDeltaOp(
                    "pl-1",
                    PlaneGOplogEntryDto(
                        seq = 11L,
                        actorId = "u2",
                        opKind = "track_added",
                        targetKey = "missing-2",
                        payload = buildJsonObject { put("sort_key", "X") },
                    ),
                )
            assertTrue(added)
            assertTrue("missing-2" in songs)
            assertEquals(
                listOf(
                    "insertSong:missing-1",
                    "insertPair:existing-1",
                    "insertPair:missing-1",
                    "insertSong:missing-2",
                    "insertPair:missing-2",
                ),
                events,
            )
        }
}