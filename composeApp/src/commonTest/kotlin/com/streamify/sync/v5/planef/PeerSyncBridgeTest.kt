package com.streamify.sync.v5.planef

import com.streamify.sync.v5.DefaultSyncSessionLifecycle
import com.streamify.sync.v5.InMemorySyncV5Store
import com.streamify.sync.v5.SyncV5Store
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Peer-transfer state machine (#622): mode selection (same-account hydration
 * vs cross-account clone vs offline guest import), duplicate skipping,
 * outbox enqueueing only for cross-account clones, playlist remapping to
 * fresh UUIDs only on clone, and FractionalIndex sort keys strictly ascending
 * inside each imported playlist.
 */
class PeerSyncBridgeTest {

    /** Context-element guard mirroring the platform actuals. */
    private class ContextSyncWriteGuard : com.streamify.sync.v5.SyncWriteGuard {
        override suspend fun <T> withRemoteApply(block: suspend () -> T): T =
            withContext(com.streamify.sync.v5.StreamifyRemoteApplyContext) { block() }

        override suspend fun isRemoteApplying(): Boolean = com.streamify.sync.v5.hasRemoteApplyContext()
    }

    /** Records every call; answers queries from in-memory sets. */
    private class RecordingLocalStorage : PeerLocalStorage {
        val likes = mutableSetOf<String>()
        val library = mutableSetOf<String>()
        val playlists = mutableMapOf<String, Pair<String, String?>>() // id -> (name, description)
        val playlistTracks = mutableListOf<Triple<String, String, String>>() // (playlistId, trackId, sortKey)
        val appliedSettings = mutableMapOf<String, String>()
        val allowlistedApplied = mutableListOf<Map<String, String>>()

        override suspend fun existingLikedIds(): Set<String> = likes
        override suspend fun existingLibraryIds(): Set<String> = library
        override suspend fun insertLike(trackId: String) {
            likes.add(trackId)
        }
        override suspend fun insertLibraryTrack(trackId: String) {
            library.add(trackId)
        }
        override suspend fun insertPlaylist(id: String, name: String, description: String?) {
            playlists[id] = name to description
        }
        override suspend fun insertPlaylistTrack(playlistId: String, trackId: String, sortKey: String) {
            playlistTracks.add(Triple(playlistId, trackId, sortKey))
        }
        override suspend fun applyAllowlistedSettings(settings: Map<String, String>) {
            allowlistedApplied.add(settings)
            appliedSettings.putAll(settings)
        }
    }

    private fun bridge(
        storage: RecordingLocalStorage,
        store: SyncV5Store = InMemorySyncV5Store(),
        currentUserId: () -> String? = { null },
    ): PeerSyncBridge {
        val lifecycle = DefaultSyncSessionLifecycle(
            store = store,
            writeGuard = ContextSyncWriteGuard(),
        )
        return DefaultPeerSyncBridge(
            lifecycle = lifecycle,
            writeGuard = ContextSyncWriteGuard(),
            store = store,
            localStorage = storage,
            currentUserIdProvider = currentUserId,
            localDeviceIdProvider = { "device-1" },
        )
    }

    private fun payload(
        senderUserId: String? = null,
        likes: List<String> = listOf("t1", "t2"),
        library: List<String> = listOf("t3"),
    ) = PeerLibraryPayload(
        senderUserId = senderUserId,
        senderDeviceId = "sender-device",
        likedTrackIds = likes,
        libraryTrackIds = library,
        playlists = listOf(
            PeerPlaylistItem(id = "pl-1", name = "Mix", trackIds = listOf("t1", "t9", "t1" /* dup */)),
        ),
    )

    @Test
    fun offlineGuestImportSkipsDuplicatesAndEnqueuesNothing(): Unit = runBlocking {
        val storage = RecordingLocalStorage().apply {
            likes.add("t1") // already liked -> must be skipped
        }
        val store = InMemorySyncV5Store()
        val b = bridge(storage, store) { null } // no user = OFFLINE_GUEST_IMPORT

        val report = b.importLibraryTransfer(payload())

        assertEquals(PeerTransferMode.OFFLINE_GUEST_IMPORT, report.mode)
        assertEquals(3, report.entitiesImported, "t2 like + t3 library + 1 playlist (t1 skipped)")
        assertEquals(1, report.entitiesSkippedDuplicate, "t1 duplicated like is counted once")
        assertEquals(0, report.outboxMutationsEnqueued, "guest imports never enqueue outbox rows")
        assertEquals(0, report.playlistsRemapped)
        assertEquals(0, store.pendingCount())
        // The playlist imported under its own id with deduped tracks.
        assertTrue(storage.playlistTracks.map { it.second }.containsAll(listOf("t1", "t9")))
        assertEquals(2, storage.playlistTracks.size, "in-playlist duplicate t1 must collapse")
    }

    @Test
    fun sameAccountHydrationKeepsIdsAndEnqueuesNothing(): Unit = runBlocking {
        val storage = RecordingLocalStorage()
        val store = InMemorySyncV5Store()
        val b = bridge(storage, store) { "user-A" }
        val p = payload(senderUserId = "user-A", likes = listOf("t1"), library = emptyList())

        val report = b.importLibraryTransfer(p)

        assertEquals(PeerTransferMode.SAME_ACCOUNT_HYDRATION, report.mode)
        assertEquals(0, report.outboxMutationsEnqueued, "same-account hydration is local-only")
        assertEquals(0, report.playlistsRemapped)
        assertEquals("pl-1", storage.playlistTracks.first().first, "playlist id preserved")
    }

    @Test
    fun crossAccountCloneRemapsPlaylistsAndEnqueuesEverything(): Unit = runBlocking {
        val storage = RecordingLocalStorage()
        val store = InMemorySyncV5Store()
        val b = bridge(storage, store) { "user-B" }
        val p = payload(senderUserId = "user-A", likes = listOf("t1", "t2"), library = listOf("t3"))

        val report = b.importLibraryTransfer(p)

        assertEquals(PeerTransferMode.CROSS_ACCOUNT_CLONE, report.mode)
        assertEquals(1, report.playlistsRemapped)
        // 2 likes + 1 library + 1 playlist + 2 (deduped) playlist tracks = 6 outbox rows.
        assertEquals(6, report.outboxMutationsEnqueued)
        assertEquals(6, store.pendingCount(), "every imported entity must be enqueued for clone mode")
        assertTrue(storage.playlistTracks.first().first != "pl-1", "clone remaps the playlist id to a fresh UUID")

        val types = store.claimPendingBatch(50).map { it.entityType to it.op }
        assertEquals(
            listOf(
                "user_like" to "upsert",
                "user_like" to "upsert",
                "user_library_track" to "upsert",
                "playlist" to "upsert",
                "playlist_track" to "upsert",
                "playlist_track" to "upsert",
            ),
            types,
        )
    }

    @Test
    fun playlistSortKeysAreStrictlyAscendingFractionalIndexes(): Unit = runBlocking {
        val storage = RecordingLocalStorage()
        val b = bridge(storage, InMemorySyncV5Store()) { null }
        val p = PeerLibraryPayload(
            senderUserId = null,
            senderDeviceId = "sd",
            likedTrackIds = emptyList(),
            libraryTrackIds = emptyList(),
            playlists = listOf(
                PeerPlaylistItem(id = "pl-9", name = "Long", trackIds = (1..30).map { "trk-$it" }),
            ),
        )

        b.importLibraryTransfer(p)

        val sortKeys = storage.playlistTracks.map { it.third }
        assertEquals(30, sortKeys.size)
        for (i in 1 until sortKeys.size) {
            assertTrue(sortKeys[i] > sortKeys[i - 1], "sort keys must strictly ascend: #${i - 1}='${sortKeys[i - 1]}' #${i}='${sortKeys[i]}'")
        }
    }

    @Test
    fun importLoginTransferFiltersForbiddenIdentityKeysAndFencesAuth(): Unit = runBlocking {
        val storage = RecordingLocalStorage()
        val store = InMemorySyncV5Store()
        val b = bridge(storage, store) { null }

        b.importLoginTransfer(
            authTransfer = { "user-NEW" },
            allowlistedSettings = mapOf(
                "theme_mode" to "dark",
                "device_id" to "evil-device", // forbidden
                "sync_checkpoint_v5" to "{}", // forbidden
                "localClearEpoch" to "9", // forbidden
            ),
        )

        assertEquals(mapOf("theme_mode" to "dark"), storage.appliedSettings, "only non-identity keys survive the filter")
        assertEquals(1, storage.allowlistedApplied.size)
    }
}
