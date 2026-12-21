package com.streamify.sync.playlist

import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.sync.PlaylistMemberCacheEntity
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGPlaylistMetaDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import com.streamify.supabase.v5.PlaneGTrackDto
import kotlinx.coroutines.flow.first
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
                        "getOrderedPairs" -> {
                            emptyList<PairSongLocalPlaylist>()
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
                        "getSongsByListVideoId" -> {
                            @Suppress("UNCHECKED_CAST")
                            val ids = args?.get(0) as? List<String> ?: emptyList()
                            flowOf(ids.mapNotNull { songs[it] })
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
                        "getPendingOutboxOps", "getAllPendingOutboxOps", "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getOrderedPairs" -> emptyList<PairSongLocalPlaylist>()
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

    @Test
    fun applySnapshotRunsInsideTransactionAndChunksBulkSongLookups() =
        runTest {
            var transactionCount = 0
            val bulkQuerySizes = mutableListOf<Int>()
            val songRepo =
                Proxy.newProxyInstance(
                    SongRepository::class.java.classLoader,
                    arrayOf(SongRepository::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getSongsByListVideoId" -> {
                            @Suppress("UNCHECKED_CAST")
                            val ids = args?.get(0) as? List<String> ?: emptyList()
                            bulkQuerySizes.add(ids.size)
                            flowOf(emptyList<SongEntity>())
                        }
                        "insertSong" -> flowOf(1L)
                        else -> Unit
                    }
                } as SongRepository
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, _ ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> null
                        "insertPlaylist" -> 11L
                        "getPendingOutboxOps", "getAllPendingOutboxOps", "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getOrderedPairs" -> emptyList<PairSongLocalPlaylist>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val tracks = (1..550).map { idx -> PlaneGTrackDto(trackId = "trk-$idx", sortKey = "V$idx", entryEpoch = 1L) }
            val store =
                RoomPlaylistSyncStore(
                    dao = dao,
                    songRepository = songRepo,
                    runInTransaction = { block ->
                        transactionCount++
                        block()
                    },
                )

            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "owner",
                    snapshotSeq = 5L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-bulk", ownerId = "u1", name = "Bulk"),
                    tracks = tracks,
                ),
            )

            assertEquals(1, transactionCount)
            assertEquals(listOf(500, 50), bulkQuerySizes)
        }

    @Test
    fun orderRebalancedValidatesAllKeysBeforeMutatingAndObserveDeadLetterEmits() =
        runTest {
            val insertedPairs = mutableListOf<PairSongLocalPlaylist>()
            var deadLetters = emptyList<PlaylistOutboxOpEntity>()
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 9L, title = "Mix", syncId = "pl-9")
                        "getOrderedPairs" ->
                            listOf(
                                PairSongLocalPlaylist(playlistId = 9L, songId = "trk-1", position = 0, sortKey = "A"),
                                PairSongLocalPlaylist(playlistId = 9L, songId = "trk-2", position = 1, sortKey = "B"),
                            )
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { insertedPairs.add(it) }
                            Unit
                        }
                        "markPlaylistOutboxDeadLetter" -> {
                            deadLetters =
                                listOf(
                                    PlaylistOutboxOpEntity(
                                        mutationId = "m-1",
                                        playlistSyncId = "pl-9",
                                        opKind = "track_added",
                                        targetKey = "trk-1",
                                        payloadJson = "{}",
                                        hlc = 1L,
                                        deviceId = "dev-1",
                                        status = QueuedPlaylistOp.STATUS_DEAD_LETTER,
                                        errorCode = "FORBIDDEN_TRACK",
                                        createdAtEpochMs = 1L,
                                    ),
                                )
                            Unit
                        }
                        "getDeadLetterOps" -> deadLetters
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao)
            val ok =
                store.applyDeltaOp(
                    "pl-9",
                    PlaneGOplogEntryDto(
                        seq = 2L,
                        opKind = "order_rebalanced",
                        payload = buildJsonObject { put("keys", buildJsonObject { put("trk-1", "0001") }) },
                    ),
                )
            assertFalse(ok)
            assertTrue(insertedPairs.isEmpty())

            assertEquals(0, store.observeDeadLetterCount("pl-9").first())
            store.markPlaylistDeadLetter("pl-9", "FORBIDDEN_TRACK")
            assertEquals(1, store.observeDeadLetterCount("pl-9").first())
        }

    @Test
    fun applySnapshotPreservesPendingLocalTrackAddsAndEmitsTrackAdders() =
        runTest {
            val insertedPairs = mutableListOf<PairSongLocalPlaylist>()
            val ensuredSongs = mutableSetOf("trk-server")
            val songRepo =
                Proxy.newProxyInstance(
                    SongRepository::class.java.classLoader,
                    arrayOf(SongRepository::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getSongsByListVideoId" ->
                            flowOf(
                                ensuredSongs.map {
                                    SongEntity(
                                        videoId = it,
                                        title = it,
                                        duration = "",
                                        durationSeconds = 0,
                                        isAvailable = true,
                                        isExplicit = false,
                                        likeStatus = "INDIFFERENT",
                                        videoType = "MUSIC_VIDEO_TYPE_ATV",
                                        category = null,
                                        resultType = null,
                                    )
                                },
                            )
                        "insertSong" -> {
                            val song = args?.get(0) as SongEntity
                            ensuredSongs.add(song.videoId)
                            flowOf(1L)
                        }
                        else -> Unit
                    }
                } as SongRepository
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 3L, title = "Sync", syncId = "pl-3")
                        "insertPlaylist" -> 3L
                        "getPendingOutboxOps" ->
                            listOf(
                                PlaylistOutboxOpEntity(
                                    mutationId = "m-local",
                                    playlistSyncId = "pl-3",
                                    opKind = "track_added",
                                    targetKey = "trk-local-pending",
                                    payloadJson = """{"sort_key":"Z"}""",
                                    hlc = 99L,
                                    deviceId = "dev-1",
                                    createdAtEpochMs = 1L,
                                ),
                            )
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { insertedPairs.add(it) }
                            Unit
                        }
                        "getOrderedPairs" -> insertedPairs.toList()
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao, songRepository = songRepo)
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "editor",
                    snapshotSeq = 5L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-3", ownerId = "u1", name = "Sync"),
                    tracks = listOf(PlaneGTrackDto(trackId = "trk-server", sortKey = "V", addedBy = "u1", entryEpoch = 1L)),
                ),
            )

            assertEquals(listOf("trk-server", "trk-local-pending"), insertedPairs.map { it.songId })
            val collabState = store.observeCollabState("pl-3").first()
            assertEquals("u1", collabState?.trackAdders?.get("trk-server"))
        }

    @Test
    fun applyDeltaOpNotifiesCollabStateAndApplySnapshotCachesOwnerSeparatelyFromMembers() =
        runTest {
            val cachedMembers = mutableListOf<PlaylistMemberCacheEntity>()
            val pairs = mutableListOf<PairSongLocalPlaylist>()
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 5L, title = "Og PL", syncId = "pl-5", ownerId = "owner-1", isCollaborative = true, memberCount = 2)
                        "insertPlaylist" -> 5L
                        "deleteMemberCacheForPlaylist" -> {
                            cachedMembers.clear()
                            Unit
                        }
                        "upsertMembers" -> {
                            @Suppress("UNCHECKED_CAST")
                            cachedMembers.addAll(args?.get(0) as List<PlaylistMemberCacheEntity>)
                            Unit
                        }
                        "getMemberCache" -> cachedMembers.toList()
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { pairs.add(it) }
                            Unit
                        }
                        "getOrderedPairs" -> pairs.toList()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao)
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "owner",
                    snapshotSeq = 1L,
                    playlist = PlaneGPlaylistMetaDto(
                        id = "pl-5",
                        ownerId = "owner-1",
                        ownerDisplayName = "Owner Name",
                        ownerAvatarUrl = "https://img/owner.png",
                        name = "Og PL",
                        isCollaborative = true,
                        memberCount = 2,
                    ),
                    members = listOf(PlaneGMemberDto(userId = "ed-1", role = "editor", displayName = "Editor", avatarUrl = "https://img/ed.png")),
                    tracks = emptyList(),
                ),
            )

            val initial = store.observeCollabState("pl-5").first()!!
            assertEquals("owner-1", initial.ownerId)
            assertEquals("Owner Name", initial.ownerDisplayName)
            assertEquals("https://img/owner.png", initial.ownerAvatarUrl)
            assertEquals(listOf("ed-1"), initial.members.map { it.userId })

            val applied =
                store.applyDeltaOp(
                    "pl-5",
                    PlaneGOplogEntryDto(
                        seq = 2L,
                        actorId = "ed-1",
                        opKind = "track_added",
                        targetKey = "trk-new",
                        payload = buildJsonObject { put("sort_key", "V") },
                    ),
                )
            assertTrue(applied)

            val updated = store.observeCollabState("pl-5").first()!!
            assertEquals("ed-1", updated.trackAdders["trk-new"])
        }

    @Test
    fun applyDeltaOpWrapsTrackReplacementInTransaction() =
        runTest {
            var txCalls = 0
            val ops = mutableListOf<String>()
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, _ ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 9L, title = "TxTest", syncId = "pl-9")
                        "getOrderedPairs" -> emptyList<PairSongLocalPlaylist>()
                        "deletePairBySong" -> {
                            ops.add("delete")
                            Unit
                        }
                        "insertPair" -> {
                            ops.add("insert")
                            Unit
                        }
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store =
                RoomPlaylistSyncStore(
                    dao = dao,
                    runInTransaction = { block ->
                        txCalls++
                        block()
                    },
                )

            val applied =
                store.applyDeltaOp(
                    "pl-9",
                    PlaneGOplogEntryDto(
                        seq = 1L,
                        actorId = "u1",
                        opKind = "track_added",
                        targetKey = "trk-tx",
                        payload = buildJsonObject { put("sort_key", "V1") },
                    ),
                )
            assertTrue(applied)
            assertEquals(1, txCalls)
            assertEquals(listOf("delete", "insert"), ops)
        }

    @Test
    fun applySnapshotPreservesServerAddedAtTimestamp() =
        runTest {
            val insertedPairs = mutableListOf<PairSongLocalPlaylist>()
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 10L, title = "SortTest", syncId = "pl-10")
                        "insertPlaylist" -> 10L
                        "getPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { insertedPairs.add(it) }
                            Unit
                        }
                        "getOrderedPairs" -> insertedPairs.toList()
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao)
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "editor",
                    snapshotSeq = 2L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-10", ownerId = "u1", name = "SortTest"),
                    tracks =
                        listOf(
                            PlaneGTrackDto(
                                trackId = "trk-old",
                                sortKey = "A1",
                                addedBy = "u1",
                                addedAt = "2026-01-01T10:00:00Z",
                                entryEpoch = 1L,
                            ),
                            PlaneGTrackDto(
                                trackId = "trk-new",
                                sortKey = "B1",
                                addedBy = "u2",
                                addedAt = "2026-06-01T10:00:00Z",
                                entryEpoch = 2L,
                            ),
                        ),
                ),
            )

            assertEquals(2, insertedPairs.size)
            assertTrue(
                insertedPairs[0].inPlaylist < insertedPairs[1].inPlaylist,
                "Expected server added_at ordering to be preserved in inPlaylist",
            )
        }

    @Test
    fun parseAddedAtOrNullHandlesPostgresAndIsoOffsetsInUtc() {
        val isoUtc = RoomPlaylistSyncStore.parseAddedAtOrNull("2026-12-19T10:00:00Z")
        val pgSpace = RoomPlaylistSyncStore.parseAddedAtOrNull("2026-12-19 10:00:00.123456+00")
        val istOffset = RoomPlaylistSyncStore.parseAddedAtOrNull("2026-12-19T15:30:00+05:30")
        val nullVal = RoomPlaylistSyncStore.parseAddedAtOrNull(null)
        val blankVal = RoomPlaylistSyncStore.parseAddedAtOrNull("   ")
        val badVal = RoomPlaylistSyncStore.parseAddedAtOrNull("not-a-timestamp")

        assertEquals(isoUtc, istOffset, "UTC Z and +05:30 representing the same instant must match")
        assertTrue(pgSpace != null && isoUtc != null && pgSpace > isoUtc, "Postgres space/+00 timestamp must parse losslessly")
        assertEquals(null, nullVal)
        assertEquals(null, blankVal)
        assertEquals(null, badVal)
    }

    @Test
    fun applySnapshotPreservesExistingInPlaylistWhenAddedAtIsNull() =
        runTest {
            val originalTime = RoomPlaylistSyncStore.parseAddedAtOrNull("2025-03-14T09:26:53Z")!!
            val pairs =
                mutableListOf(
                    PairSongLocalPlaylist(
                        id = 1,
                        playlistId = 11L,
                        songId = "trk-keep",
                        position = 0,
                        inPlaylist = originalTime,
                        sortKey = "A1",
                    ),
                )
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> LocalPlaylistEntity(id = 11L, title = "KeepTs", syncId = "pl-11")
                        "insertPlaylist" -> 11L
                        "getPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getOrderedPairs" -> pairs.toList()
                        "deleteAllPairsForPlaylist" -> {
                            pairs.clear()
                            Unit
                        }
                        "insertPair" -> {
                            (args?.get(0) as? PairSongLocalPlaylist)?.let { pairs.add(it) }
                            Unit
                        }
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao)
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "editor",
                    snapshotSeq = 3L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-11", ownerId = "u1", name = "KeepTs"),
                    tracks =
                        listOf(
                            PlaneGTrackDto(
                                trackId = "trk-keep",
                                sortKey = "A1",
                                addedBy = "u1",
                                addedAt = null,
                                entryEpoch = 1L,
                            ),
                        ),
                ),
            )

            assertEquals(1, pairs.size)
            assertEquals(originalTime, pairs[0].inPlaylist)
        }

    @Test
    fun applySnapshotPreservesLocalCoverWhenRemoteCoverUrlIsBlank() =
        runTest {
            var stored =
                LocalPlaylistEntity(
                    id = 12L,
                    title = "Custom Cover",
                    thumbnail = "https://custom.example/cover.jpg",
                    syncId = "pl-12",
                    tracks = listOf("legacy-1"),
                )
            val dao =
                Proxy.newProxyInstance(
                    PlaylistCollabDao::class.java.classLoader,
                    arrayOf(PlaylistCollabDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getPlaylistBySyncId" -> stored
                        "insertPlaylist" -> {
                            stored = args?.get(0) as LocalPlaylistEntity
                            stored.id
                        }
                        "getPendingOutboxOps" -> emptyList<PlaylistOutboxOpEntity>()
                        "getOrderedPairs" -> emptyList<PairSongLocalPlaylist>()
                        "getMemberCache" -> emptyList<PlaylistMemberCacheEntity>()
                        "getDeadLetterOps" -> emptyList<PlaylistOutboxOpEntity>()
                        else -> Unit
                    }
                } as PlaylistCollabDao

            val store = RoomPlaylistSyncStore(dao)
            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "owner",
                    snapshotSeq = 1L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-12", ownerId = "u1", name = "Custom Cover", coverUrl = null),
                ),
            )
            assertEquals("https://custom.example/cover.jpg", stored.thumbnail)
            assertEquals(null, stored.tracks)

            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "owner",
                    snapshotSeq = 2L,
                    playlist = PlaneGPlaylistMetaDto(id = "pl-12", ownerId = "u1", name = "Custom Cover", coverUrl = ""),
                ),
            )
            assertEquals("https://custom.example/cover.jpg", stored.thumbnail)
            assertEquals(null, stored.tracks)

            store.applySnapshot(
                PlaneGSnapshotResponse(
                    status = "OK",
                    role = "owner",
                    snapshotSeq = 3L,
                    playlist =
                        PlaneGPlaylistMetaDto(
                            id = "pl-12",
                            ownerId = "u1",
                            name = "Custom Cover",
                            coverUrl = "https://remote.example/new.jpg",
                        ),
                ),
            )
            assertEquals("https://remote.example/new.jpg", stored.thumbnail)
            assertEquals(null, stored.tracks)
        }
}