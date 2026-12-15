package com.streamify.analytics

import com.maxrave.common.MERGING_DATA_TYPE
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultFile
import com.streamify.vault.bridge.buildVaultPrivateMediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackOriginQuarantineTest {
    private data class RecordedInsert(
        val videoId: String,
        val listenedSecond: Long,
    )

    private class FakeWalStore : PendingPlaybackWalStore {
        val entries = linkedMapOf<String, PendingPlaybackWalEntry>()

        override suspend fun upsert(entry: PendingPlaybackWalEntry) {
            entries[entry.sessionKey] = entry
        }

        override suspend fun remove(sessionKey: String) {
            entries.remove(sessionKey)
        }

        override suspend fun readAll(): List<PendingPlaybackWalEntry> = entries.values.toList()

        override suspend fun clear() {
            entries.clear()
        }
    }

    @Test
    fun vaultPrivateMediaNeverWritesPlaybackEventsOrWalWhileSealingPriorCatalogTrack() =
        runTest {
            val inserts = mutableListOf<RecordedInsert>()
            val wal = FakeWalStore()
            val gate = PlaybackOriginGate()
            var nowMs = 1_000L

            val recorder =
                PlaybackAnalyticsRecorder(
                    isTrackingEnabled = { true },
                    lookupSong = { null },
                    insertEvent = { videoId, _, _, _, listenedSecond ->
                        inserts += RecordedInsert(videoId, listenedSecond)
                    },
                    invalidationBus = AnalyticsInvalidationBus(),
                    walStore = wal,
                    scope = CoroutineScope(coroutineContext),
                    monotonicNowMs = { nowMs },
                )
            val multiplexer = StreamifyTelemetryMultiplexer(recorder, gate)

            // 1. Play normal catalog track past qualification threshold
            multiplexer.onTrackChanged("catalog_track_1", 200_000L)
            multiplexer.onIsPlayingChanged(true, 200_000L)
            nowMs += 40_000L

            // 2. Switch to VAULT_PRIVATE file: catalog track should finalize, Vault track must be quarantined
            gate.enterVaultPrivate("file-abc-123")
            multiplexer.onTrackChanged(PlaybackOriginGate.vaultMediaId("file-abc-123"), 300_000L)
            multiplexer.onIsPlayingChanged(true, 300_000L)
            nowMs += 120_000L
            multiplexer.onTrackEnded(PlaybackOriginGate.vaultMediaId("file-abc-123"), 300_000L)
            advanceUntilIdle()

            assertEquals(1, inserts.size, "Only the preceding catalog track may emit telemetry")
            assertEquals("catalog_track_1", inserts.single().videoId)
            assertTrue(wal.entries.isEmpty(), "Vault private playback must leave 0 WAL entries")
        }

    @Test
    fun originGateIdentifiesVaultMediaPrefixAndTransitionsCleanly() {
        val gate = PlaybackOriginGate()
        assertEquals(PlaybackOrigin.CATALOG, gate.currentOrigin())
        assertFalse(gate.isVaultPrivateMedia("yt_video_123"))

        gate.enterVaultPrivate("vault-file-99")
        assertEquals(PlaybackOrigin.VAULT_PRIVATE, gate.currentOrigin())
        assertTrue(gate.isVaultPrivateMedia("yt_video_123"))
        assertTrue(PlaybackOriginGate.isVaultPrivateMediaId("vault_private://vault-file-99"))
        assertEquals("vault-file-99", PlaybackOriginGate.extractVaultFileId("vault_private://vault-file-99"))

        gate.enterCatalog()
        assertEquals(PlaybackOrigin.CATALOG, gate.currentOrigin())
        assertFalse(gate.isVaultPrivateMedia("yt_video_123"))
        assertTrue(gate.isVaultPrivateMedia("vault_private://vault-file-99"))
    }

    private fun vaultFile(category: MediaCategory) =
        VaultFile(
            fileId = "file-1",
            folderId = null,
            name = "clip.mp4",
            sizeBytes = 10L,
            mimeType = "video/mp4",
            mediaCategory = category,
            chunkCount = 1,
            blake3Hex = "abc123",
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 1L,
        )

    @Test
    fun vaultPrivateMediaItemCarriesLocalFileUriAndVideoDescription() {
        val video = buildVaultPrivateMediaItem(vaultFile(MediaCategory.VIDEO), "/data/vault/offline/file-1_clip.mp4")

        assertEquals(PlaybackOriginGate.vaultMediaId("file-1"), video.mediaId)
        // The file:// uri is what both player stacks serve vault_private:// ids from.
        assertEquals("file:///data/vault/offline/file-1_clip.mp4", video.uri)
        assertEquals(MERGING_DATA_TYPE.VIDEO, video.metadata.description)

        val audio = buildVaultPrivateMediaItem(vaultFile(MediaCategory.AUDIO), "/data/vault/offline/file-1_song.mp3")
        assertEquals(null, audio.metadata.description)
        assertEquals("file:///data/vault/offline/file-1_song.mp3", audio.uri)
    }
}