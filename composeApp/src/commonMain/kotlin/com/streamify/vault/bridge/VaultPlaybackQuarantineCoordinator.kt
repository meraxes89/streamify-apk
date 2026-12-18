package com.streamify.vault.bridge

import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate
import com.streamify.sync.StreamifySyncEngine
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.data.DefaultVaultApi
import kotlinx.coroutines.flow.firstOrNull

/**
 * Coordinates [PlaybackOrigin.VAULT_PRIVATE] isolation across Streamify's player,
 * telemetry pipeline, cold-start queue scrubber, and [VaultApi.lockEvents].
 */
class VaultPlaybackQuarantineCoordinator(
    private val vaultApi: VaultApi,
    private val originGate: PlaybackOriginGate = PlaybackOriginGate.shared,
    private val analyticsRecorder: PlaybackAnalyticsRecorder? = null,
    private val listenTogetherRepository: ListenTogetherRepository? = null,
    private val dataStoreManager: DataStoreManager? = null,
    private val songRepository: SongRepository? = null,
    private val commandArbiter: PlaybackCommandArbiter? = null,
) {
    /**
     * Purges any orphaned plaintext previews from a prior process kill and strips any
     * stray `vault_private://` entry from cold-start recovery stores.
     */
    suspend fun performColdStartHygiene() {
        runCatching { (vaultApi as? DefaultVaultApi)?.purgeOrphanedPreviewsOnColdStart() }
        scrubSavedQueueArtifacts()
    }

    /**
     * Launches an offline-cached Vault audio or video file under [PlaybackOrigin.VAULT_PRIVATE]:
     * - Finalizes any pending catalog telemetry session before switching origin.
     * - Leaves active Listen Together jam room so private files never broadcast to peers.
     * - Acquires an eviction lease on [file].
     * - Bypasses `songRepository`, `setQueueData`, and `getRelated` completely.
     */
    suspend fun launchVaultPrivateMedia(
        file: VaultFile,
        mediaPlayerHandler: MediaPlayerHandler,
    ): Result<Unit> {
        val offlinePath =
            file.localOfflinePath?.takeIf {
                file.state == VaultItemState.ACTIVE && file.isOfflineCached && it.isNotBlank()
            } ?: return Result.failure(IllegalStateException("File must be downloaded offline before playback"))
        if (!vaultApi.localFileExists(offlinePath)) {
            return Result.failure(IllegalStateException("Offline vault file is missing; download it again"))
        }

        // 1. Seal any active catalog telemetry cleanly before entering VAULT_PRIVATE
        runCatching { analyticsRecorder?.onTrackChanged(null, 0L) }
        runCatching { StreamifySyncEngine.flushActivePlaybackSession() }

        // 2. Ensure Listen Together does not broadcast private Vault playback
        val ltRepo = listenTogetherRepository
        if (ltRepo?.room?.value?.inRoom == true) {
            runCatching { ltRepo.leaveRoom() }
        }

        // 3. Switch origin gate and hold active playback lease so evictOfflineCopy refuses deletion
        val previousVaultFileId = originGate.currentVaultFileId()
        if (previousVaultFileId != null && previousVaultFileId != file.fileId) {
            runCatching { vaultApi.releasePlaybackLease(previousVaultFileId) }
        }
        originGate.enterVaultPrivate(file.fileId)
        vaultApi.acquirePlaybackLease(file.fileId)

        val mediaItem = buildVaultPrivateMediaItem(file, offlinePath)

        commandArbiter?.dispatch(
            CommandEnvelope(CommandSource.VAULT, PlaybackCommand.AcquireLease(PlaybackLease.VAULT_QUARANTINE)),
        )
        val dispatchReplace = {
            mediaPlayerHandler.resetSongAndQueue()
            mediaPlayerHandler.addMediaItem(mediaItem, playWhenReady = true)
        }
        if (commandArbiter != null) {
            commandArbiter.dispatch(
                CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReplaceQueue(listOf(mediaItem))),
                execute = dispatchReplace,
            )
        } else {
            dispatchReplace()
        }
        return Result.success(Unit)
    }

    /**
     * Immediately stops active private playback, clears player items/notification, releases leases,
     * and scrubs any residual queue artifacts when Vault locks or user stops private playback.
     */
    suspend fun stopAndClearVaultPlayback(
        mediaPlayerHandler: MediaPlayerHandler?,
        onUiStateCleared: () -> Unit = {},
    ) {
        val activeFileId = originGate.currentVaultFileId()
        val currentMediaId = mediaPlayerHandler?.getCurrentMediaItem()?.mediaId
        val wasPrivate =
            originGate.currentOrigin() == PlaybackOrigin.VAULT_PRIVATE ||
                PlaybackOriginGate.isVaultPrivateMediaId(currentMediaId)

        if (activeFileId != null) {
            runCatching { vaultApi.releasePlaybackLease(activeFileId) }
        }
        originGate.enterCatalog()

        if (wasPrivate && mediaPlayerHandler != null) {
            runCatching {
                if (commandArbiter != null) {
                    commandArbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.Stop))
                }
                mediaPlayerHandler.onPlayerEvent(PlayerEvent.Stop)
            }
            runCatching {
                if (commandArbiter != null) {
                    commandArbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ClearQueue)) {
                        mediaPlayerHandler.resetSongAndQueue()
                    }
                } else {
                    mediaPlayerHandler.resetSongAndQueue()
                }
            }
            onUiStateCleared()
        }
        commandArbiter?.dispatch(
            CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReleaseLease(PlaybackLease.VAULT_QUARANTINE)),
        )
        scrubSavedQueueArtifacts()
    }

    suspend fun scrubSavedQueueArtifacts() {
        val dsm = dataStoreManager ?: return
        runCatching {
            val savedId = dsm.recentMediaId.firstOrNull()
            if (PlaybackOriginGate.isVaultPrivateMediaId(savedId)) {
                dsm.saveRecentSong("", 0L)
            }
        }
        val repo = songRepository ?: return
        runCatching {
            val savedQueue = repo.getSavedQueue().firstOrNull().orEmpty()
            if (savedQueue.any { queue -> queue.listTrack.any { PlaybackOriginGate.isVaultPrivateMediaId(it.videoId) } }) {
                repo.removeQueue()
            }
        }
    }
}

/**
 * Builds the quarantined player item for a decrypted offline vault file. The
 * `file://` [GenericMediaItem.uri] is load-bearing: both player stacks serve
 * `vault_private://` mediaIds from that URI directly (core patch 0039) and must
 * never re-resolve them as catalog ids. Video files carry
 * [MERGING_DATA_TYPE.VIDEO] as the description so `GenericMediaItem.isVideo()`
 * and the merge source factory treat them as video (there is no mimeType field
 * on [GenericMediaMetadata] to propagate instead).
 */
internal fun buildVaultPrivateMediaItem(
    file: VaultFile,
    offlinePath: String,
): GenericMediaItem {
    val thumbUri = file.localThumbPath?.takeIf { it.isNotBlank() }?.let { toVaultFileUri(it) }
    return GenericMediaItem(
        mediaId = PlaybackOriginGate.vaultMediaId(file.fileId),
        uri = toVaultFileUri(offlinePath),
        metadata =
            GenericMediaMetadata(
                title = file.name,
                artist = "Streamify Vault",
                artworkUri = thumbUri,
                description =
                    if (file.mediaCategory == MediaCategory.VIDEO) MERGING_DATA_TYPE.VIDEO else null,
            ),
        customCacheKey = null,
    )
}

private fun toVaultFileUri(path: String): String =
    if (path.startsWith("file://") || path.startsWith("content://")) {
        path
    } else {
        val normalized = path.replace('\\', '/')
        if (normalized.startsWith("/")) "file://$normalized" else "file:///$normalized"
    }