package com.streamify.sync

import com.maxrave.common.Config
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.BuildKonfig
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PlaylistEntity
import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.data.entities.sync.SyncChangeEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.PodcastRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.CloudEpisodeState
import com.streamify.supabase.CloudListeningHistoryItem
import com.streamify.supabase.CloudLibraryTrack
import com.streamify.supabase.CloudPresence
import com.streamify.supabase.CloudTrack
import com.streamify.supabase.MetadataSanitizer
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.SupabaseConfig
import com.streamify.supabase.SupabaseLibrarySync
import com.streamify.supabase.SyncPullOp
import com.streamify.supabase.SyncPullResult
import com.streamify.supabase.SyncPushResult
import com.streamify.supabase.resolvePlatformDeviceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * High-performance, anti-corruption Hybrid Synchronization Engine.
 * Coordinates bidirectional synchronization between SimpMusic Room SQLite and Streamify Supabase Postgres.
 *
 * Guarantees:
 * 1. Local-first offline-first operations (zero UI latency).
 * 2. Echo suppression via [SyncApplyingKey] ([withSyncApplying]) during Room writes;
 *    [isSyncActive] exposes engine-level sync execution state.
 * 3. Last-Write-Wins (LWW) conflict resolution.
 * 4. Resilient batching: failures on individual entities do not abort or corrupt the database.
 */
object StreamifySyncEngine : KoinComponent {

    private val songRepository: SongRepository by inject()
    private val artistRepository: ArtistRepository by inject()
    private val albumRepository: AlbumRepository by inject()
    private val localPlaylistRepository: LocalPlaylistRepository by inject()
    private val playlistRepository: PlaylistRepository by inject()
    private val dataStoreManager: com.maxrave.domain.manager.DataStoreManager by inject()
    private val analyticsRepository: com.maxrave.domain.repository.AnalyticsRepository by inject()
    private val searchRepository: SearchRepository by inject()
    private val podcastRepository: PodcastRepository by inject()
    private val syncOutboxRepository: SyncOutboxRepository by inject()

    private val mutex = Mutex()
    private val deviceIdMutex = Mutex()
    private val playbackTracker = PlaybackSessionTracker()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private const val TAG = "StreamifySyncEngine"
    private const val TELEMETRY_INTERVAL_MS = 3_600_000L // 1 hour keep-alive floor
    internal const val BOOTSTRAP_DONE = "DONE"
    internal const val MAX_BOOTSTRAP_LIBRARY_SONGS = 2_000

    /**
     * Returns true when initial bootstrap has completed (either a positive server cursor
     * has been persisted or the explicit [BOOTSTRAP_DONE] checkpoint was recorded, e.g.
     * when the server changelog is empty and returns cursor = 0).
     */
    internal fun shouldRunDeltaSync(localCursor: Long, bootstrapCheckpoint: String): Boolean =
        localCursor > 0L || bootstrapCheckpoint == BOOTSTRAP_DONE

    private val SYNCABLE_SETTINGS_KEYS: Set<String>
        get() = SettingsSyncRegistry.keys

    private val settingsObserverStarted = MutableStateFlow(false)
    private val remoteSettingsLock = Any()
    private val pendingRemoteSettings = mutableMapOf<String, String>()

    @Volatile
    private var isApplyingRemoteSetting: Boolean = false

    internal fun markRemoteSettingWrite(key: String, value: String) {
        synchronizedLock(remoteSettingsLock) {
            pendingRemoteSettings[key] = value
        }
    }

    internal fun shouldSuppressRemoteSettingEcho(key: String, value: String): Boolean {
        if (isApplyingRemoteSetting) return true
        return synchronizedLock(remoteSettingsLock) {
            val expected = pendingRemoteSettings[key] ?: return@synchronizedLock false
            if (expected == value) {
                pendingRemoteSettings.remove(key)
                true
            } else {
                pendingRemoteSettings.remove(key)
                false
            }
        }
    }

    /**
     * Observes all [SettingsSyncRegistry.specs] Flows reactively and enqueues changes to
     * [SyncKind.SETTINGS] regardless of which ViewModel or sheet mutated DataStore.
     */
    fun startSettingsObserver() {
        if (!settingsObserverStarted.compareAndSet(expect = false, update = true)) return
        for (spec in SettingsSyncRegistry.specs) {
            scope.launch {
                try {
                    spec.read(dataStoreManager)
                        .drop(1)
                        .distinctUntilChanged()
                        .collect { value ->
                            if (!shouldSuppressRemoteSettingEcho(spec.key, value)) {
                                recordSettingChange(spec.key, value)
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    data class LocalEpisodeState(
        val episodeId: String,
        val podcastId: String = "",
        val positionSec: Int = 0,
        val completed: Boolean = false,
        val modifiedHlc: Long = 0L
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    var isCurrentPlaybackActive: Boolean = false
        private set

    fun setPlaybackActive(active: Boolean) {
        isCurrentPlaybackActive = active
    }

    @Volatile
    var isSyncActive: Boolean = false
        private set

    sealed interface SyncStatus {
        object Idle : SyncStatus
        data class Syncing(val stage: String) : SyncStatus
        data class Success(val likedCount: Int, val timestamp: Long) : SyncStatus
        data class Error(val message: String) : SyncStatus
    }

    private val _syncState = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val syncState: StateFlow<SyncStatus> = _syncState.asStateFlow()

    data class SyncMetrics(
        val lastSyncTimestamp: Long = 0L,
        val pendingOutboxCount: Int = 0,
        val totalAppliedOps: Long = 0L,
        val totalRejectedOps: Long = 0L,
        val totalStaleOps: Long = 0L,
        val currentCursor: Long = 0L,
        val consecutiveFailures: Int = 0,
    )

    private val _syncMetrics = MutableStateFlow(SyncMetrics())
    val syncMetrics: StateFlow<SyncMetrics> = _syncMetrics.asStateFlow()

    @Volatile
    private var backoffUntilMs: Long = 0L

    @Volatile
    private var consecutiveFailures: Int = 0

    private val backoffPolicy = com.maxrave.domain.utils.RetryPolicy(
        maxAttempts = 5,
        initialDelayMs = 1_000L,
        maxDelayMs = 60_000L,
        backoffMultiplier = 2.0,
        fullJitter = true,
    )

    private fun SupervisorJob() = kotlinx.coroutines.SupervisorJob()

    /**
     * Executes the complete 3-phase hybrid synchronization pipeline asynchronously.
     */
    fun triggerSync(userId: String? = null) {
        startSettingsObserver()
        scope.launch {
            syncAll(userId)
        }
    }

    private fun isGuestUserId(userId: String?): Boolean {
        if (userId.isNullOrBlank()) return true
        return userId == "guest" || userId.startsWith("guest")
    }

    /**
     * Triggers asynchronous device and version telemetry sync.
     */
    fun triggerDeviceTelemetry(userId: String? = null) {
        scope.launch {
            if (!SupabaseClient.hasValidUserSession()) return@launch
            val targetUserId = userId ?: SupabaseClient.currentUser.value?.id
            if (!isGuestUserId(targetUserId) && targetUserId != null) {
                val deviceId = getOrCreateDeviceId()
                syncDeviceTelemetryInternal(targetUserId, deviceId)
            }
        }
    }

    suspend fun getOrCreateDeviceId(): String = deviceIdMutex.withLock {
        val existing = dataStoreManager.getString("streamify_device_id_v3").firstOrNull()
        if (!existing.isNullOrBlank()) {
            return@withLock existing
        }
        val newId = "dev_" + HybridLogicalClock.randomUuid()
        dataStoreManager.putString("streamify_device_id_v3", newId)
        newId
    }

    /**
     * Ensures local sync watermarks, cursors, device ID, and dead-letter state are isolated
     * across user switches (#371 Tier 1 #5).
     */
    suspend fun onAuthenticatedUser(userId: String) {
        if (isGuestUserId(userId)) return
        val previousUserId = dataStoreManager.getString("streamify_active_user_id_v3").firstOrNull()
        if (!previousUserId.isNullOrBlank() && previousUserId != userId) {
            resetForAccountSwitch()
        }
        dataStoreManager.putString("streamify_active_user_id_v3", userId)
        startSettingsObserver()
    }

    data class RestoredSyncIdentity(
        val deviceId: String,
        val activeUserId: String,
    )

    /**
     * Captures this device's sync identity before a `.backup` file overwrites DataStore.
     */
    suspend fun captureSyncIdentityForRestore(): RestoredSyncIdentity = mutex.withLock {
        val deviceId = dataStoreManager.getString("streamify_device_id_v3").firstOrNull().orEmpty()
        val activeUserId = dataStoreManager.getString("streamify_active_user_id_v3").firstOrNull().orEmpty()
        RestoredSyncIdentity(deviceId = deviceId, activeUserId = activeUserId)
    }

    /**
     * Reconciles sync state after a `.backup` restore:
     * - Preserves this device's own `device_id` (preventing cross-device `origin` collisions)
     * - Clears stale outbox tombstones frozen inside the restored Room DB
     * - Resets sync cursor/bootstrap checkpoint so the next sync runs a clean cloud merge
     */
    suspend fun onPostBackupRestore(preserved: RestoredSyncIdentity) {
        mutex.withLock {
            isSyncActive = false
            backoffUntilMs = 0L
            val effectiveDeviceId = preserved.deviceId.ifBlank { "dev_" + HybridLogicalClock.randomUuid() }
            dataStoreManager.putString("streamify_device_id_v3", effectiveDeviceId)
            dataStoreManager.putString("streamify_active_user_id_v3", preserved.activeUserId)
            dataStoreManager.putString("streamify_sync_cursor_v3", "0")
            dataStoreManager.putString("streamify_bootstrap_checkpoint_v3", "")
            dataStoreManager.putString("streamify_entity_hlc_watermarks_v1", "{}")
            dataStoreManager.putString("streamify_last_hlc_v1", "0")
            SyncDeadLetterStore.clear(dataStoreManager)
            HybridLogicalClock.resetForTesting()
            runCatching {
                val staleIds = syncOutboxRepository.getPending(500).map { it.changeId }
                if (staleIds.isNotEmpty()) {
                    syncOutboxRepository.markSent(staleIds, 0L)
                }
            }
            _syncState.value = SyncStatus.Idle
        }
    }

    /**
     * Clears per-user sync cursors, bootstrap checkpoints, device ID, HLC state, and dead-letter
     * quarantine on logout or account switch (#371 Tier 1 #5).
     */
    suspend fun resetForAccountSwitch() {
        mutex.withLock {
            isSyncActive = false
            backoffUntilMs = 0L
            dataStoreManager.putString("streamify_sync_cursor_v3", "0")
            dataStoreManager.putString("streamify_bootstrap_checkpoint_v3", "")
            dataStoreManager.putString("streamify_device_id_v3", "")
            dataStoreManager.putString("streamify_active_user_id_v3", "")
            dataStoreManager.putString("streamify_entity_hlc_watermarks_v1", "{}")
            dataStoreManager.putString("streamify_last_hlc_v1", "0")
            SyncDeadLetterStore.clear(dataStoreManager)
            HybridLogicalClock.resetForTesting()
            _syncState.value = SyncStatus.Idle
        }
    }

    private val outboxClockLock = Any()
    @Volatile
    private var lastOutboxMillis: Long = 0L

    private val appliedEchoKeys = mutableSetOf<Pair<String, String>>()
    @Volatile
    private var echoWindowStartMs: Long = 0L
    @Volatile
    private var echoWindowEndMs: Long = 0L
    @Volatile
    private var needsDeltaContinuation: Boolean = false

    private fun recordEchoSuppressionKey(entity: String, key: String) {
        val now = Clock.System.now().toEpochMilliseconds()
        if (echoWindowStartMs == 0L || now < echoWindowStartMs) {
            echoWindowStartMs = now
        }
        echoWindowEndMs = now
        appliedEchoKeys.add(entity to key)
    }

    internal fun partitionEchoedChanges(
        pending: List<SyncChangeEntity>,
        echoedKeys: Set<Pair<String, String>>,
        windowStartMs: Long,
        windowEndMs: Long,
    ): Pair<List<SyncChangeEntity>, List<String>> {
        if (echoedKeys.isEmpty() || windowEndMs <= 0L) return pending to emptyList()
        val kept = mutableListOf<SyncChangeEntity>()
        val echoedIds = mutableListOf<String>()
        for (change in pending) {
            val epochMs = normalizeToEpochMs(change.changedAt)
            val normalized = normalizeOutboxToChangelogKey(change.entity, change.entityKey)
            if (epochMs in windowStartMs..windowEndMs && normalized in echoedKeys) {
                echoedIds.add(change.changeId)
            } else {
                kept.add(change)
            }
        }
        return kept to echoedIds
    }

    /**
     * Generates a strictly monotonic plain Unix epoch-ms timestamp for `SyncChangeEntity.changedAt`
     * so all outbox rows share one clock domain for `SyncDao.pruneSent` and `Instant.fromEpochMilliseconds`.
     */
    internal fun nextOutboxMillis(nowMs: Long = Clock.System.now().toEpochMilliseconds()): Long =
        synchronizedLock(outboxClockLock) {
            val next = if (nowMs > lastOutboxMillis) nowMs else lastOutboxMillis + 1L
            lastOutboxMillis = next
            next
        }

    internal fun normalizeToEpochMs(rawChangedAt: Long): Long {
        if (rawChangedAt <= 0L) return 0L
        return if (rawChangedAt >= 100_000_000_000_000L) {
            HybridLogicalClock.unpackPhysical(rawChangedAt)
        } else {
            rawChangedAt
        }
    }

    internal fun normalizeToHlc(rawChangedAt: Long): Long {
        if (rawChangedAt <= 0L) return 0L
        // Plain Unix epoch millis (up to year 5138: < 1e14) sit well below packed 64-bit HLCs (ms << 22).
        return if (rawChangedAt < 100_000_000_000_000L) {
            HybridLogicalClock.pack(rawChangedAt, 0)
        } else {
            rawChangedAt
        }
    }

    internal fun isTerminalClientRejection(error: Throwable?): Boolean {
        val msg = error?.message ?: return false
        val match = Regex("HTTP (\\d{3})").find(msg) ?: return false
        val code = match.groupValues[1].toIntOrNull() ?: return false
        return code in 400..499 && code != 401 && code != 429
    }

    /**
     * Suspending orchestrator that executes all sync stages with V3 delta sync & HLC.
     */
    suspend fun syncAll(userId: String? = null): SyncStatus = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        if (now < backoffUntilMs) {
            return@withContext _syncState.value
        }
        if (!mutex.tryLock()) {
            return@withContext _syncState.value
        }
        try {
            if (userId == null && !SupabaseClient.hasValidUserSession()) {
                _syncState.value = SyncStatus.Idle
                return@withContext SyncStatus.Idle
            }
            val targetUserId = userId ?: SupabaseClient.currentUser.value?.id
            if (isGuestUserId(targetUserId) || targetUserId == null) {
                _syncState.value = SyncStatus.Idle
                return@withContext SyncStatus.Idle
            }

            isSyncActive = true
            appliedEchoKeys.clear()
            echoWindowStartMs = 0L
            echoWindowEndMs = 0L
            needsDeltaContinuation = false
            val deviceId = getOrCreateDeviceId()
            val persistedHlc = dataStoreManager.getString("streamify_last_hlc_v1").firstOrNull()?.toLongOrNull() ?: 0L
            HybridLogicalClock.restore(persistedHlc)
            val hlc = HybridLogicalClock.now()
            val localCursor = dataStoreManager.getString("streamify_sync_cursor_v3").firstOrNull()?.toLongOrNull() ?: 0L
            val bootstrapCheckpoint = dataStoreManager.getString("streamify_bootstrap_checkpoint_v3").firstOrNull() ?: ""
            var effectiveCursor = localCursor

            var likedCount = 0

            var syncFailureMessage: String? = null

            if (shouldRunDeltaSync(localCursor, bootstrapCheckpoint)) {
                // V3 Delta Sync path (cursor-based delta pull)
                _syncState.value = SyncStatus.Syncing("Pulling delta changes...")
                val deltaOk = syncDeltaInternal(targetUserId, deviceId)

                // Drain local outbox via sync_push
                _syncState.value = SyncStatus.Syncing("Pushing changes...")
                val pushOk = syncOutboxPushInternal(targetUserId, deviceId, hlc)

                if (!deltaOk) {
                    syncFailureMessage = "Delta pull failed; cursor held for retry"
                } else if (!pushOk) {
                    syncFailureMessage = "Outbox push failed; changes queued for retry"
                }

                effectiveCursor = dataStoreManager.getString("streamify_sync_cursor_v3").firstOrNull()?.toLongOrNull() ?: localCursor
                likedCount = songRepository.getLikedSongs().firstOrNull()?.size ?: 0
            } else {
                // Cold Bootstrap Sync with Resumable Stage Checkpointing (Step 8)
                val resumeStage = bootstrapCheckpoint
                val stages = listOf(
                    "LIKES",
                    "ARTISTS",
                    "ALBUMS",
                    "LIBRARY_TRACKS",
                    "SAVED_PLAYLISTS",
                    "PLAYLISTS",
                    "SETTINGS",
                    "HISTORY",
                    "PODCASTS",
                    "EPISODES",
                    "SEARCH"
                )
                val resumeIdx = stages.indexOf(resumeStage).let { if (it >= 0) it + 1 else 0 }

                var allStagesSucceeded = true
                for (idx in resumeIdx until stages.size) {
                    val stage = stages[idx]
                    val stageSucceeded = withContext(withSyncApplying()) {
                        when (stage) {
                        "LIKES" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping liked songs...")
                            val count = syncLikesInternal(targetUserId)
                            if (count >= 0) {
                                likedCount = count
                                true
                            } else {
                                false
                            }
                        }
                        "ARTISTS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping followed artists...")
                            syncArtistsInternal(targetUserId)
                        }
                        "ALBUMS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping saved albums...")
                            syncAlbumsInternal(targetUserId)
                        }
                        "LIBRARY_TRACKS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping library tracks...")
                            syncLibraryTracksInternal(targetUserId)
                        }
                        "SAVED_PLAYLISTS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping saved playlists...")
                            syncSavedPlaylistsInternal(targetUserId)
                        }
                        "PLAYLISTS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping playlists...")
                            syncPlaylistsInternal(targetUserId)
                        }
                        "SETTINGS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping settings...")
                            syncSettingsInternal(targetUserId)
                        }
                        "HISTORY" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping listening history...")
                            syncListeningHistoryInternal(targetUserId)
                        }
                        "PODCASTS" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping podcasts...")
                            syncPodcastsInternal(targetUserId)
                        }
                        "EPISODES" -> {
                            _syncState.value = SyncStatus.Syncing("Bootstrapping podcast episode progress...")
                            syncPodcastEpisodeStateInternal(targetUserId)
                        }
                            "SEARCH" -> {
                                _syncState.value = SyncStatus.Syncing("Bootstrapping search history...")
                                syncSearchHistoryInternal(targetUserId)
                            }
                            else -> true
                        }
                    }
                    if (!stageSucceeded) {
                        allStagesSucceeded = false
                        Logger.w(TAG, "Bootstrap stage $stage failed; halting checkpoint advancement")
                        break
                    }
                    dataStoreManager.putString("streamify_bootstrap_checkpoint_v3", stage)
                }

                if (likedCount == 0) {
                    likedCount = songRepository.getLikedSongs().firstOrNull()?.size ?: 0
                }

                // Flush locally-pending outbox changes before probing the server cursor so the
                // recorded cursor reflects all bootstrap and outbox writes.
                _syncState.value = SyncStatus.Syncing("Pushing pending changes...")
                syncOutboxPushInternal(targetUserId, deviceId, hlc)

                // Record latest changelog head cursor upon bootstrap completion
                val latestCursor = resolveBootstrapHeadCursor(deviceId)
                if (allStagesSucceeded && latestCursor != null) {
                    effectiveCursor = latestCursor
                    dataStoreManager.putString("streamify_sync_cursor_v3", latestCursor.toString())
                    dataStoreManager.putString("streamify_bootstrap_checkpoint_v3", BOOTSTRAP_DONE)
                    dataStoreManager.putString("streamify_cloud_wins_reconcile_v1", "0")
                } else {
                    syncFailureMessage = "Bootstrap incomplete; will retry"
                }
            }

            // Sync presence via heartbeat_presence with HLC guard
            _syncState.value = SyncStatus.Syncing("Syncing playback presence...")
            syncPresenceInternal(targetUserId, deviceId, hlc)

            // V4.1 Fleet Telemetry: Sync device and version telemetry
            syncDeviceTelemetryInternal(targetUserId, deviceId)

            dataStoreManager.putString("streamify_last_hlc_v1", HybridLogicalClock.now().toString())
            val currentPendingCount = runCatching { syncOutboxRepository.getPendingCount() }.getOrDefault(_syncMetrics.value.pendingOutboxCount)

            if (syncFailureMessage != null) {
                consecutiveFailures++
                val delayMs = backoffPolicy.computeDelayMs(consecutiveFailures.coerceAtMost(5))
                backoffUntilMs = Clock.System.now().toEpochMilliseconds() + delayMs
                _syncMetrics.update {
                    it.copy(
                        currentCursor = effectiveCursor,
                        consecutiveFailures = consecutiveFailures,
                        pendingOutboxCount = currentPendingCount,
                    )
                }
                val error = SyncStatus.Error("$syncFailureMessage (backing off ${delayMs / 1000}s)")
                _syncState.value = error
                return@withContext error
            }

            consecutiveFailures = 0
            backoffUntilMs = 0L
            _syncMetrics.update {
                it.copy(
                    lastSyncTimestamp = Clock.System.now().toEpochMilliseconds(),
                    currentCursor = effectiveCursor,
                    consecutiveFailures = 0,
                    pendingOutboxCount = currentPendingCount,
                )
            }
            val success = SyncStatus.Success(likedCount, Clock.System.now().toEpochMilliseconds())
            _syncState.value = success
            success
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            consecutiveFailures++
            val delayMs = backoffPolicy.computeDelayMs(consecutiveFailures.coerceAtMost(5))
            backoffUntilMs = Clock.System.now().toEpochMilliseconds() + delayMs
            _syncMetrics.update {
                it.copy(consecutiveFailures = consecutiveFailures)
            }
            val error = SyncStatus.Error("${e.message ?: "Sync encountered an unexpected error"} (backing off ${delayMs / 1000}s)")
            _syncState.value = error
            error
        } finally {
            val continueDelta = needsDeltaContinuation
            needsDeltaContinuation = false
            isSyncActive = false
            mutex.unlock()
            if (continueDelta) {
                triggerSync(userId)
            }
        }
    }

    private suspend fun isCloudWinsReconcile(): Boolean =
        dataStoreManager.getString("streamify_cloud_wins_reconcile_v1").firstOrNull() == "1"

    private suspend fun resolveBootstrapHeadCursor(deviceId: String): Long? {
        var cursor = 0L
        var pages = 0
        while (pages < 50) {
            val pullRes = SupabaseLibrarySync.syncPull(since = cursor, limit = 500, deviceId = deviceId).getOrNull()
                ?: return null
            pullRes.serverTimeMs?.let { HybridLogicalClock.updateServerTime(it) }
            pullRes.headCursor?.let { return it }
            cursor = pullRes.cursor
            if (!pullRes.hasMore) {
                return cursor
            }
            pages++
        }
        return cursor
    }

    /**
     * Phase 3 Inbound Hydration & Phase 2 Outbox Drain for Liked Songs.
     */
    private suspend fun syncLikesInternal(targetUserId: String): Int {
        // 1. Fetch remote cloud liked tracks (excluding any legacy trk_ items)
        val cloudTracks = SupabaseLibrarySync.fetchCloudLikedTracksResult(targetUserId)
            .getOrElse { return -1 }
            .filter { !it.id.startsWith("trk_") }
        val cloudTracksById = cloudTracks.associateBy { it.id }
        val cloudIds = cloudTracksById.keys

        // 2. Fetch local liked songs
        val localLiked = try {
            songRepository.getLikedSongs().first()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
        val localLikedById = localLiked.associateBy { it.videoId }
        val localIds = localLikedById.keys

        // Upgrade any already-liked local placeholders missing thumbnails/duration
        for (localSong in localLiked) {
            if (localSong.thumbnails.isNullOrBlank() || localSong.durationSeconds <= 0) {
                upgradeExistingPlaceholderIfNeeded(localSong, cloudTracksById[localSong.videoId], null)
            }
        }

        // 3. Inbound: Insert missing cloud songs into local Room SQLite
        for (cloudTrack in cloudTracks) {
            if (cloudTrack.id !in localIds) {
                try {
                    val existing = songRepository.getSongById(cloudTrack.id).firstOrNull()
                    if (existing == null) {
                        val favAt = parseIsoToLocalDateTime(cloudTrack.createdAt) ?: now()
                        val entity = buildHydratedSongEntity(
                            videoId = cloudTrack.id,
                            cloudTrack = cloudTrack,
                            inlineMeta = null,
                            likeStatus = "LIKE",
                            liked = true,
                            inLibrary = now(),
                            favoriteAt = favAt,
                            downloadedAt = now(),
                        )
                        songRepository.insertSong(entity).lastOrNull()
                    } else {
                        upgradeExistingPlaceholderIfNeeded(existing, cloudTrack, null)
                    }
                    songRepository.updateLikeStatus(cloudTrack.id, 1)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Isolate single entity failure so the remaining batch proceeds
                }
            }
        }

        // 4. Outbox: Push local likes that don't exist in cloud to Supabase in high-performance batches
        //    (skipped during CURSOR_EXPIRED cloud-wins reconciliation so >90-day GC'd tombstones aren't resurrected)
        val pendingUploads = if (isCloudWinsReconcile()) {
            emptyList()
        } else {
            localLiked.filter { it.videoId !in cloudIds && it.liked && !it.videoId.startsWith("trk_") }
        }
        if (pendingUploads.isNotEmpty()) {
            val cloudBatch = pendingUploads.map { localSong ->
                CloudTrack(
                    id = localSong.videoId,
                    title = localSong.title,
                    artist = localSong.artistName?.joinToString(", ") ?: "Unknown",
                    album = localSong.albumName,
                    durationSec = localSong.durationSeconds,
                    coverUrl = localSong.thumbnails ?: "",
                    streamUrl = "https://www.youtube.com/watch?v=${localSong.videoId}",
                    createdAt = localSong.favoriteAt?.toInstant(TimeZone.currentSystemDefault())?.toString()
                )
            }
            SupabaseLibrarySync.uploadLikedTracksBatch(cloudBatch, targetUserId)
        }

        return cloudTracks.size.coerceAtLeast(localLiked.size)
    }

    /**
     * Phase 2 / Phase 3 Followed Artists Synchronization.
     */
    private suspend fun syncArtistsInternal(targetUserId: String): Boolean {
        try {
            val cloudArtistIds = SupabaseLibrarySync.fetchCloudItemFavoritesResult("artist", targetUserId)
                .getOrElse { return false }
                .toSet()
            val localArtists = artistRepository.getFollowedArtists().firstOrNull() ?: emptyList()
            val localArtistIds = localArtists.map { it.channelId }.toSet()

            // Inbound: follow artists locally that are in the cloud
            for (cloudArtistId in cloudArtistIds) {
                if (cloudArtistId !in localArtistIds) {
                    artistRepository.updateFollowedStatus(cloudArtistId, 1)
                }
            }

            // Outbox: push locally followed artists to cloud
            if (!isCloudWinsReconcile()) {
                for (localArtist in localArtists) {
                    if (localArtist.channelId !in cloudArtistIds) {
                        SupabaseLibrarySync.syncItemFavorite("artist", localArtist.channelId, true, targetUserId)
                    }
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Saved Albums Synchronization.
     */
    private suspend fun syncAlbumsInternal(targetUserId: String): Boolean {
        try {
            val cloudAlbumIds = SupabaseLibrarySync.fetchCloudItemFavoritesResult("album", targetUserId)
                .getOrElse { return false }
                .toSet()
            val localLikedAlbums = try {
                albumRepository.getLikedAlbums().first()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
            val localAlbumIds = localLikedAlbums.map { it.browseId }.toSet()

            // Inbound: save albums locally that are favorited in the cloud
            for (cloudAlbumId in cloudAlbumIds) {
                if (cloudAlbumId !in localAlbumIds) {
                    albumRepository.updateAlbumLiked(cloudAlbumId, 1)
                }
            }

            // Outbox: push locally favorited albums to cloud
            if (!isCloudWinsReconcile()) {
                for (localAlbum in localLikedAlbums) {
                    if (localAlbum.browseId !in cloudAlbumIds && localAlbum.liked) {
                        SupabaseLibrarySync.syncItemFavorite("album", localAlbum.browseId, true, targetUserId)
                    }
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Library Tracks Synchronization (in-library state independent of likes).
     */
    private suspend fun syncLibraryTracksInternal(targetUserId: String): Boolean {
        try {
            val cloudLibrary = SupabaseLibrarySync.fetchCloudLibraryTracksResult(targetUserId)
                .getOrElse { return false }
            val cloudTrackIds = cloudLibrary.map { it.trackId }.toSet()

            // SongRepository.getAllSongs(limit) has no offset parameter (core/ is external to this module),
            // so bound the scan to avoid loading unbounded libraries into RAM and causing OOM during bootstrap.
            val localSongs = songRepository.getAllSongs(MAX_BOOTSTRAP_LIBRARY_SONGS).firstOrNull() ?: emptyList()
            val localById = localSongs.associateBy { it.videoId }
            val localInLibrary = localSongs.filter { it.inLibrary > Config.REMOVED_SONG_DATE_TIME }
            val localLibraryIds = localInLibrary.map { it.videoId }.toSet()

            val idsNeedingMetadata = cloudLibrary
                .asSequence()
                .map { it.trackId }
                .filter { tid ->
                    tid.isNotBlank() && !tid.startsWith("trk_") && (
                        tid !in localById ||
                            MetadataSanitizer.isPlaceholderTitle(localById[tid]?.title) ||
                            MetadataSanitizer.isPlaceholderArtist(localById[tid]?.artistName?.firstOrNull()) ||
                            localById[tid]?.thumbnails.isNullOrBlank()
                        )
                }
                .distinct()
                .toList()
            val cloudMetaById = if (idsNeedingMetadata.isNotEmpty()) {
                SupabaseLibrarySync.fetchTracksByIdsResilient(idsNeedingMetadata).resolved
            } else {
                emptyMap()
            }

            // Inbound: hydrate cloud library tracks locally with catalog metadata
            for (cloudItem in cloudLibrary) {
                if (cloudItem.trackId.isNotBlank() && !cloudItem.trackId.startsWith("trk_")) {
                    val existing = localById[cloudItem.trackId] ?: songRepository.getSongById(cloudItem.trackId).firstOrNull()
                    val addedAtTime = parseIsoToLocalDateTime(cloudItem.addedAt) ?: now()
                    val cloudMeta = cloudMetaById[cloudItem.trackId]
                    if (existing == null) {
                        val entity = buildHydratedSongEntity(
                            videoId = cloudItem.trackId,
                            cloudTrack = cloudMeta,
                            inlineMeta = null,
                            likeStatus = "INDIFFERENT",
                            liked = false,
                            inLibrary = addedAtTime,
                        )
                        songRepository.insertSong(entity).lastOrNull()
                    } else {
                        upgradeExistingPlaceholderIfNeeded(existing, cloudMeta, null)
                        if (cloudItem.trackId !in localLibraryIds) {
                            songRepository.updateSongInLibrary(addedAtTime, cloudItem.trackId).firstOrNull()
                        }
                    }
                }
            }

            // Outbox: push local library tracks not yet in cloud in bounded batches
            val pendingUploads = if (isCloudWinsReconcile()) {
                emptyList()
            } else {
                localInLibrary.filter { it.videoId !in cloudTrackIds && !it.videoId.startsWith("trk_") }
            }
            if (pendingUploads.isNotEmpty()) {
                for (batch in pendingUploads.chunked(500)) {
                    val cloudBatch = batch.map { localSong ->
                        CloudTrack(
                            id = localSong.videoId,
                            title = localSong.title,
                            artist = localSong.artistName?.joinToString(", "),
                            album = localSong.albumName,
                            durationSec = localSong.durationSeconds,
                            coverUrl = localSong.thumbnails ?: "",
                        )
                    }
                    SupabaseLibrarySync.uploadLibraryTracksBatchWithMeta(cloudBatch, targetUserId)
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "syncLibraryTracksInternal failed: ${e.message}")
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Saved YouTube Playlists Synchronization.
     */
    private suspend fun syncSavedPlaylistsInternal(targetUserId: String): Boolean {
        try {
            val cloudFavorites = SupabaseLibrarySync.fetchCloudItemFavoritesWithMetadataResult("playlist", targetUserId)
                .getOrElse { return false }
            val cloudPlaylistIds = cloudFavorites.map { it.itemId }.toSet()

            val localPlaylists = playlistRepository.getLikedPlaylists().firstOrNull() ?: emptyList()
            val localPlaylistIds = localPlaylists.map { it.id }.toSet()

            // Inbound: save playlists locally that are favorited in the cloud
            for (cloudFav in cloudFavorites) {
                if (cloudFav.itemId !in localPlaylistIds && cloudFav.itemId.isNotBlank()) {
                    val existing = playlistRepository.getPlaylist(cloudFav.itemId).firstOrNull()
                    if (existing == null) {
                        val title = cloudFav.metadata?.get("title") ?: "Saved Playlist"
                        val thumb = cloudFav.metadata?.get("thumbnail") ?: ""
                        val count = cloudFav.metadata?.get("track_count")?.toIntOrNull() ?: 0
                        val entity = PlaylistEntity(
                            id = cloudFav.itemId,
                            title = title,
                            thumbnails = thumb,
                            trackCount = count,
                            liked = true,
                            favoriteAt = parseIsoToLocalDateTime(cloudFav.createdAt) ?: now()
                        )
                        playlistRepository.insertPlaylist(entity)
                    } else {
                        playlistRepository.updatePlaylistLiked(cloudFav.itemId, 1)
                    }
                }
            }

            // Outbox: push locally favorited playlists to cloud
            if (!isCloudWinsReconcile()) {
                for (localPl in localPlaylists) {
                    if (localPl.id !in cloudPlaylistIds && localPl.liked && localPl.id.isNotBlank()) {
                        SupabaseLibrarySync.syncItemFavorite(
                            itemType = "playlist",
                            itemId = localPl.id,
                            isFavorited = true,
                            userId = targetUserId,
                            metadata = mapOf(
                                "title" to localPl.title,
                                "thumbnail" to localPl.thumbnails,
                                "track_count" to localPl.trackCount.toString()
                            )
                        )
                    }
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * When true, Plane G ([com.streamify.sync.playlist.PlaylistSyncEngine]) owns all cloud
     * playlist sync and legacy full-set playlist sync is fenced off.
     */
    internal var planeGPlaylistFenceEnabled: Boolean = false

    /**
     * Phase 2 / Phase 3 Playlists Synchronization (Full Inbound & Outbound with UUID linkage).
     */
    private suspend fun syncPlaylistsInternal(targetUserId: String): Boolean {
        if (planeGPlaylistFenceEnabled) return true
        try {
            // 1. Inbound: fetch cloud playlists
            val cloudPlaylists = SupabaseLibrarySync.fetchCloudPlaylistsResult(targetUserId)
                .getOrElse { return false }
            val localPlaylists = localPlaylistRepository.getAllLocalPlaylists().first()
            val localSyncIds = localPlaylists.mapNotNull { it.syncId?.ifBlank { null } }.toSet()

            for (cloudPl in cloudPlaylists) {
                if (cloudPl.id !in localSyncIds) {
                    val newEntity = LocalPlaylistEntity(
                        title = cloudPl.name,
                        thumbnail = cloudPl.coverUrl.ifBlank { null },
                        syncId = cloudPl.id,
                        youtubePlaylistId = cloudPl.youtubePlaylistId
                    )
                    localPlaylistRepository.insertLocalPlaylist(newEntity, "Synced from Cloud").first()

                    // Fetch tracks for this cloud playlist with full metadata preservation
                    val cloudTracksWithMeta = SupabaseLibrarySync.fetchCloudPlaylistTracksWithMetadata(cloudPl.id)
                    if (cloudTracksWithMeta.isNotEmpty()) {
                        val refreshedLocal = localPlaylistRepository.getAllLocalPlaylists().first()
                        val matched = refreshedLocal.find { it.syncId == cloudPl.id }
                        if (matched != null) {
                            for (item in cloudTracksWithMeta) {
                                val tid = item.trackId
                                val meta = item.tracks
                                val existingSong = songRepository.getSongById(tid).firstOrNull()
                                val song = if (existingSong != null) {
                                    upgradeExistingPlaceholderIfNeeded(existingSong, meta, null)
                                    existingSong
                                } else {
                                    buildHydratedSongEntity(
                                        videoId = tid,
                                        cloudTrack = meta,
                                        inlineMeta = null,
                                        likeStatus = "INDIFFERENT",
                                        liked = false,
                                    ).also {
                                        songRepository.insertSong(it).lastOrNull()
                                    }
                                }
                                localPlaylistRepository.addTrackToLocalPlaylist(
                                    id = matched.id,
                                    song = song,
                                    successMessage = "Added track",
                                    updatedYtMessage = "",
                                    errorMessage = "Failed to add track"
                                ).first()
                            }
                        }
                    }
                }
            }

            // 2. Outbound: push local playlists and their tracks to cloud
            val refreshedPlaylists = localPlaylistRepository.getAllLocalPlaylists().first()
            for (localPl in refreshedPlaylists) {
                // Ensure valid UUID format for Supabase playlists.id and persist it before cloud write
                val syncId = resolveOrPersistPlaylistSyncId(localPl) { id, generatedId ->
                    syncOutboxRepository.setLocalPlaylistSyncId(id, generatedId)
                }

                val tracks = localPlaylistRepository.getFullPlaylistTracks(localPl.id)
                val trackIds = tracks.map { it.videoId }.filter { it.isNotBlank() && !it.startsWith("trk_") }

                SupabaseLibrarySync.syncPlaylist(
                    playlistId = syncId,
                    name = localPl.title,
                    description = "Streamify Playlist",
                    coverUrl = localPl.thumbnail ?: "",
                    trackIds = trackIds,
                    isPublic = false,
                    youtubePlaylistId = localPl.youtubePlaylistId,
                    userId = targetUserId
                )
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 Outbox & Phase 3 Inbound for User Settings Profile.
     */
    private suspend fun syncSettingsInternal(targetUserId: String): Boolean {
        try {
            val remoteSettings = SupabaseLibrarySync.fetchUserSettings(targetUserId)
                .getOrElse { return false }

            val localSettings = mutableMapOf<String, String>()
            for (spec in SettingsSyncRegistry.specs) {
                val value = spec.read(dataStoreManager).firstOrNull()
                if (!value.isNullOrBlank()) {
                    localSettings[spec.key] = value
                }
            }

            // Inbound: If local setting is unset or differs on bootstrap, apply remote typed value
            isApplyingRemoteSetting = true
            try {
                for ((key, remoteVal) in remoteSettings) {
                    val spec = SettingsSyncRegistry.byKey[key] ?: continue
                    if (key !in localSettings && remoteVal.isNotBlank()) {
                        markRemoteSettingWrite(key, remoteVal)
                        spec.write(dataStoreManager, remoteVal)
                    }
                }
            } finally {
                isApplyingRemoteSetting = false
            }

            // Outbox: Merge local into remote and upload if there are newer local settings
            val merged = remoteSettings.toMutableMap().apply { putAll(localSettings) }
            if (merged != remoteSettings && localSettings.isNotEmpty()) {
                SupabaseLibrarySync.uploadUserSettings(targetUserId, merged)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 3 Inbound & Phase 2 Outbox for Playback History (Analytics & Wrapped).
     * High fidelity: uses client_event_id deduplication, batch uploads, and unconstrained paginated drains.
     */
    private suspend fun syncListeningHistoryInternal(targetUserId: String): Boolean {
        try {
            // 1. Inbound: fetch remote cloud listening history with client_event_id fidelity
            val cloudHistory = SupabaseLibrarySync.fetchCloudListeningHistoryResult(targetUserId, limit = 1000)
                .getOrElse { return false }
            val cloudClientEventIds = cloudHistory.mapNotNull { it.clientEventId?.ifBlank { null } ?: it.id.ifBlank { null } }.toSet()

            // Fetch local playback events with unconstrained pagination drain
            val localEvents = mutableListOf<com.maxrave.domain.data.entities.analytics.PlaybackEventEntity>()
            var offset = 0
            val pageSize = 200
            while (true) {
                val page = analyticsRepository.getPlaybackEventsByOffset(offset, pageSize).firstOrNull() ?: emptyList()
                if (page.isEmpty()) break
                localEvents.addAll(page)
                if (page.size < pageSize) break
                offset += pageSize
            }

            val localSyncIds = localEvents.mapNotNull { it.syncId?.ifBlank { null } }.toSet()

            // Inbound: insert missing cloud history events into local Room SQLite
            for (cloudItem in cloudHistory) {
                val cloudEventId = cloudItem.clientEventId?.ifBlank { null } ?: cloudItem.id
                if (cloudEventId !in localSyncIds && cloudItem.trackId.isNotBlank() && !cloudItem.trackId.startsWith("trk_")) {
                    val localSong = songRepository.getSongById(cloudItem.trackId).firstOrNull()
                    val remoteArtistId = cloudItem.artistId
                    val channelIds: List<String> = if (!remoteArtistId.isNullOrBlank()) {
                        listOf(remoteArtistId)
                    } else {
                        localSong?.artistId?.filterNotNull() ?: emptyList()
                    }
                    val albumId = cloudItem.albumId ?: localSong?.albumId
                    analyticsRepository.insertPlaybackEvent(
                        videoId = cloudItem.trackId,
                        channelIds = channelIds,
                        albumBrowseId = albumId,
                        durationSecond = cloudItem.listenedDurationSec.toLong(),
                        listenedSecond = cloudItem.listenedDurationSec.toLong(),
                        syncId = cloudEventId,
                        recordSync = false,
                    ).firstOrNull()
                }
            }

            // 2. Outbound: push missing plays to cloud in batches with client_event_id
            val pendingBatch = mutableListOf<com.streamify.supabase.PlaybackHistoryBatchItem>()
            for (localEvent in localEvents) {
                if (localEvent.videoId.isBlank() || localEvent.videoId.startsWith("trk_")) continue

                val effectiveSyncId = localEvent.syncId?.ifBlank { null }
                    ?: HybridLogicalClock.randomUuid()

                if (effectiveSyncId !in cloudClientEventIds) {
                    val song = songRepository.getSongById(localEvent.videoId).firstOrNull()
                    val artistId = song?.artistId?.filterNotNull()?.firstOrNull()
                    val createdAtIso = try {
                        localEvent.timestamp.toInstant(TimeZone.currentSystemDefault()).toString()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        null
                    }
                    pendingBatch.add(
                        com.streamify.supabase.PlaybackHistoryBatchItem(
                            clientEventId = effectiveSyncId,
                            trackId = localEvent.videoId,
                            durationSec = localEvent.listenedSecond.toInt().coerceAtLeast(1),
                            albumId = localEvent.albumBrowseId ?: song?.albumId,
                            artistId = artistId,
                            createdAtIso = createdAtIso
                        )
                    )
                }
            }

            if (pendingBatch.isNotEmpty()) {
                val deviceId = getOrCreateDeviceId()
                SupabaseLibrarySync.recordPlaybackHistoryBatch(
                    userId = targetUserId,
                    items = pendingBatch,
                    hlc = HybridLogicalClock.now(),
                    deviceId = deviceId,
                )
            }
            val topTrackId =
                selectMostPlayedTrackId(localEvents, cloudHistory)
                    ?: analyticsRepository.queryTopPlayedSongsLastXDays(36_500).firstOrNull()?.firstOrNull()?.videoId
            if (!topTrackId.isNullOrBlank()) {
                val topSong = songRepository.getSongById(topTrackId).firstOrNull()
                val formatted =
                    topSong?.let {
                        com.streamify.supabase.SupabaseFriendSync.formatProfileTopTrack(
                            title = it.title,
                            artist = it.artistName?.joinToString(", "),
                        )
                    }.orEmpty()
                if (formatted.isNotEmpty()) {
                    com.streamify.supabase.SupabaseFriendSync.syncProfileTopTrack(formatted)
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Saved Podcasts Synchronization.
     */
    private suspend fun syncPodcastsInternal(targetUserId: String): Boolean {
        try {
            val cloudPodcastIds = SupabaseLibrarySync.fetchCloudItemFavoritesResult("podcast", targetUserId)
                .getOrElse { return false }
                .toSet()
            val localFavPodcasts = podcastRepository.getFavoritePodcasts().firstOrNull() ?: emptyList()
            val localPodcastIds = localFavPodcasts.map { it.podcastId }.toSet()

            // Inbound: favorite podcasts locally that are favorited in the cloud
            for (cloudPodId in cloudPodcastIds) {
                if (cloudPodId !in localPodcastIds && cloudPodId.isNotBlank()) {
                    podcastRepository.favoritePodcast(cloudPodId, true).firstOrNull()
                }
            }

            // Outbox: push local favorite podcasts to cloud
            for (localPod in localFavPodcasts) {
                if (localPod.podcastId !in cloudPodcastIds && localPod.podcastId.isNotBlank()) {
                    SupabaseLibrarySync.syncItemFavorite("podcast", localPod.podcastId, true, targetUserId)
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Podcast Episode State Synchronization.
     */
    private suspend fun syncPodcastEpisodeStateInternal(targetUserId: String): Boolean {
        try {
            val cloudStates = SupabaseLibrarySync.fetchCloudEpisodeStatesResult(targetUserId)
                .getOrElse { return false }
            val localStates = getLocalEpisodeStates().toMutableMap()
            var stateChanged = false

            // Inbound: reconcile cloud states using HLC-LWW
            for (cloud in cloudStates) {
                val local = localStates[cloud.episodeId]
                val cloudHlc = cloud.modifiedHlc ?: 0L
                if (local == null || cloudHlc > local.modifiedHlc) {
                    localStates[cloud.episodeId] = LocalEpisodeState(
                        episodeId = cloud.episodeId,
                        podcastId = cloud.podcastId,
                        positionSec = cloud.positionSec,
                        completed = cloud.completed,
                        modifiedHlc = cloudHlc
                    )
                    stateChanged = true
                }
            }

            if (stateChanged) {
                saveLocalEpisodeStates(localStates)
            }

            // Outbox: push local episode states that are newer than cloud
            val cloudMap = cloudStates.associateBy { it.episodeId }
            val pendingUploads = mutableListOf<CloudEpisodeState>()
            for ((epId, local) in localStates) {
                val cloud = cloudMap[epId]
                val cloudHlc = cloud?.modifiedHlc ?: 0L
                if (cloud == null || local.modifiedHlc > cloudHlc) {
                    pendingUploads.add(
                        CloudEpisodeState(
                            episodeId = epId,
                            podcastId = local.podcastId,
                            positionSec = local.positionSec,
                            completed = local.completed,
                            modifiedHlc = local.modifiedHlc
                        )
                    )
                }
            }

            if (pendingUploads.isNotEmpty()) {
                SupabaseLibrarySync.uploadEpisodeStatesBatch(pendingUploads, targetUserId)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    /**
     * Phase 2 / Phase 3 Search History Synchronization.
     * Defect D8 fix: Insert cloud queries in reverse order (oldest first) so that
     * SQLite rowid sequence reflects chronological searched_at ordering.
     */
    private suspend fun syncSearchHistoryInternal(targetUserId: String): Boolean {
        try {
            val cloudSearch = SupabaseLibrarySync.fetchCloudSearchHistoryResult(targetUserId)
                .getOrElse { return false }
            val cloudQueries = cloudSearch.map { it.query }.toSet()

            val localHistory = searchRepository.getSearchHistory().firstOrNull() ?: emptyList()
            val localQueries = localHistory.map { it.query }.toSet()

            // Inbound: insert missing cloud queries in reversed order (oldest first)
            // so that SQLite rowid reflects chronological searched_at order (Defect D8 resolution)
            val toInsert = cloudSearch.filter { it.query !in localQueries && it.query.isNotBlank() }.reversed()
            for (item in toInsert) {
                searchRepository.insertSearchHistory(SearchHistory(item.query)).firstOrNull()
            }

            // Outbox: push local search queries not yet in cloud
            val pendingUploads = localQueries.filter { it !in cloudQueries && it.isNotBlank() }
            if (pendingUploads.isNotEmpty()) {
                val deviceId = getOrCreateDeviceId()
                SupabaseLibrarySync.uploadSearchHistory(
                    queries = pendingUploads,
                    userId = targetUserId,
                    hlc = HybridLogicalClock.now(),
                    deviceId = deviceId,
                )
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }

    internal fun normalizeOutboxToChangelogKey(entity: String, entityKey: String): Pair<String, String> =
        when (entity) {
            SyncKind.SONG_LIKE -> "like" to entityKey
            SyncKind.LIBRARY_TRACK -> "library_track" to entityKey
            SyncKind.ARTIST_FOLLOW -> "favorite" to "artist:$entityKey"
            SyncKind.ALBUM_LIKE -> "favorite" to "album:$entityKey"
            SyncKind.PLAYLIST_LIKE -> "favorite" to "playlist:$entityKey"
            SyncKind.PODCAST_FAVORITE -> "favorite" to "podcast:$entityKey"
            SyncKind.LOCAL_PLAYLIST, SyncKind.LOCAL_PLAYLIST_ORDER -> "playlist" to entityKey
            SyncKind.LOCAL_PLAYLIST_TRACK -> "playlist_track" to entityKey
            SyncKind.SETTINGS -> "settings" to "settings"
            else -> entity to entityKey
        }

    /**
     * V3 Delta Sync: pulls changelog delta ops since local cursor, skipping calling device's own ops.
     */
    private suspend fun syncDeltaInternal(targetUserId: String, deviceId: String): Boolean {
        var cursor = dataStoreManager.getString("streamify_sync_cursor_v3").firstOrNull()?.toLongOrNull() ?: 0L
        var hasMore = true
        var pagesFetched = 0

        while (hasMore && pagesFetched < 20) {
            val pullResult = SupabaseLibrarySync.syncPull(
                since = cursor,
                limit = 500,
                deviceId = deviceId
            ).getOrElse { err ->
                if (err is CancellationException) throw err
                if (err.message?.contains("CURSOR_EXPIRED", ignoreCase = true) == true) {
                    dataStoreManager.putString("streamify_sync_cursor_v3", "0")
                    dataStoreManager.putString("streamify_bootstrap_checkpoint_v3", "")
                    dataStoreManager.putString("streamify_cloud_wins_reconcile_v1", "1")
                }
                return false
            }

            pullResult.serverTimeMs?.let { HybridLogicalClock.updateServerTime(it) }

            val pendingByEntityKey = mutableMapOf<Pair<String, String>, HlcKey>()
            for (change in syncOutboxRepository.getPending(5000)) {
                val normalized = normalizeOutboxToChangelogKey(change.entity, change.entityKey)
                val key = HlcKey(
                    hlc = normalizeToHlc(change.changedAt),
                    deviceId = change.deviceId?.ifBlank { null } ?: deviceId,
                )
                val prev = pendingByEntityKey[normalized]
                if (prev == null || key > prev) {
                    pendingByEntityKey[normalized] = key
                }
            }
            val watermarks = loadHlcWatermarks()
            var watermarksDirty = false
            var allOpsApplied = true
            val trackIdsToPrefetch = collectMissingTrackIdsForDeltaOps(pullResult.ops)
            val prefetchedTracks = if (trackIdsToPrefetch.isNotEmpty()) {
                SupabaseLibrarySync.fetchTracksByIds(trackIdsToPrefetch).getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
            withContext(withSyncApplying()) {
                for (op in pullResult.ops) {
                    val opHlc = op.hlc ?: 0L
                    if (opHlc > 0L) {
                        HybridLogicalClock.merge(opHlc)
                    }
                    val opDeviceId = op.data?.get("modified_by")?.jsonPrimitive?.contentOrNull
                        ?: op.data?.get("device_id")?.jsonPrimitive?.contentOrNull
                        ?: ""
                    val opKey = HlcKey(opHlc, opDeviceId)
                    val directLocalKey = pendingByEntityKey[op.entity to op.key]
                    val playlistTrackCompositeKey = if (op.entity == "playlist_track") {
                        val plId = op.data?.get("playlist_id")?.jsonPrimitive?.contentOrNull
                        val trkId = op.data?.get("track_id")?.jsonPrimitive?.contentOrNull
                        if (!plId.isNullOrBlank() && !trkId.isNullOrBlank()) "$plId|$trkId" else null
                    } else null
                    val compositeLocalKey = playlistTrackCompositeKey?.let { pendingByEntityKey["playlist_track" to it] }
                    val localKey = listOfNotNull(directLocalKey, compositeLocalKey).maxOrNull()
                    if (localKey != null && localKey >= opKey) {
                        continue
                    }
                    if (isStaleByWatermark(op.entity, op.key, playlistTrackCompositeKey, opHlc, watermarks)) {
                        continue
                    }
                    if (!applyDeltaOp(op, prefetchedTracks)) {
                        allOpsApplied = false
                    } else {
                        recordEchoSuppressionKey(op.entity, op.key)
                        if (playlistTrackCompositeKey != null) {
                            recordEchoSuppressionKey(op.entity, playlistTrackCompositeKey)
                        }
                        if (opHlc > 0L) {
                            watermarks["${op.entity}:${op.key}"] = opHlc
                            if (playlistTrackCompositeKey != null) {
                                watermarks["${op.entity}:$playlistTrackCompositeKey"] = opHlc
                            }
                            watermarksDirty = true
                        }
                    }
                }
            }
            if (watermarksDirty) {
                saveHlcWatermarks(watermarks)
            }

            if (!allOpsApplied) {
                Logger.w(TAG, "Delta pull page had failed op(s); holding cursor at $cursor for retry")
                return false
            }

            cursor = pullResult.cursor
            dataStoreManager.putString("streamify_sync_cursor_v3", cursor.toString())
            hasMore = pullResult.hasMore
            pagesFetched++
        }
        if (hasMore) {
            Logger.i(TAG, "Delta pull reached 20-page batch at cursor $cursor; scheduling continuation")
            needsDeltaContinuation = true
        }
        return true
    }

    private suspend fun loadHlcWatermarks(): MutableMap<String, Long> {
        val raw = dataStoreManager.getString("streamify_entity_hlc_watermarks_v1").firstOrNull() ?: return mutableMapOf()
        return runCatching {
            val obj = Json.parseToJsonElement(raw).jsonObject
            obj.entries.mapNotNull { (k, v) ->
                v.jsonPrimitive.contentOrNull?.toLongOrNull()?.let { k to it }
            }.toMap().toMutableMap()
        }.getOrElse { mutableMapOf() }
    }

    private suspend fun saveHlcWatermarks(watermarks: Map<String, Long>) {
        // Bound persisted watermarks to the 5,000 newest entries to prevent unbounded DataStore growth.
        val bounded = if (watermarks.size > 5000) {
            watermarks.entries.sortedByDescending { it.value }.take(5000).associate { it.key to it.value }
        } else {
            watermarks
        }
        val jsonObj = buildJsonObject {
            for ((k, v) in bounded) {
                put(k, v)
            }
        }
        dataStoreManager.putString("streamify_entity_hlc_watermarks_v1", jsonObj.toString())
    }

    internal fun isStaleByWatermark(
        entity: String,
        key: String,
        compositeKey: String?,
        opHlc: Long,
        watermarks: Map<String, Long>,
    ): Boolean {
        if (opHlc <= 0L) return false
        val directWatermark = watermarks["$entity:$key"]
        if (directWatermark != null && opHlc <= directWatermark) return true
        if (compositeKey != null) {
            val compositeWatermark = watermarks["$entity:$compositeKey"]
            if (compositeWatermark != null && opHlc <= compositeWatermark) return true
        }
        return false
    }

    /**
     * Drains pending local universal outbox changes from SyncDao to Supabase via `sync_push` RPC.
     * Maps all entity types (likes, library tracks, follows, album/playlist favorites, local playlist edits/tracks,
     * playback events, settings, episode progress) into idempotent batch operations.
     */
    private data class OutboxOpMapping(
        val op: JsonObject,
        val changeId: String,
    )

    private suspend fun syncOutboxPushInternal(targetUserId: String, deviceId: String, hlc: Long): Boolean {
        var allChunksSucceeded = true
        try {
            // 1. Drain pending outbox changes (up to 500), suppressing any echoes from this cycle
            val rawPending = syncOutboxRepository.getPending(500)
            val (nonEchoedPending, echoedIds) = partitionEchoedChanges(
                pending = rawPending,
                echoedKeys = appliedEchoKeys,
                windowStartMs = echoWindowStartMs,
                windowEndMs = echoWindowEndMs,
            )
            if (echoedIds.isNotEmpty()) {
                syncOutboxRepository.markSent(echoedIds, 0L)
            }
            val pendingChanges = nonEchoedPending.sortedBy { change ->
                when (change.entity) {
                    SyncKind.LOCAL_PLAYLIST -> 0
                    SyncKind.LOCAL_PLAYLIST_TRACK, SyncKind.LOCAL_PLAYLIST_ORDER -> 2
                    else -> 1
                }
            }
            if (pendingChanges.isNotEmpty()) {
                val opMappings = mutableListOf<OutboxOpMapping>()
                val unhandledChangeIds = mutableListOf<String>()

                val historyKeys = pendingChanges.filter { it.entity == SyncKind.HISTORY }.map { it.entityKey }
                val historyEvents = if (historyKeys.isNotEmpty()) {
                    syncOutboxRepository.getPlaybackEventsBySyncIds(historyKeys).associateBy { it.syncId }
                } else {
                    emptyMap()
                }

                for (change in pendingChanges) {
                    val changeHlc = normalizeToHlc(change.changedAt)
                    val changeEpochMs = normalizeToEpochMs(change.changedAt)
                    when (change.entity) {
                        SyncKind.SONG_LIKE -> {
                            val isLike = change.op == SyncOp.UPSERT || (change.op == SyncOp.SET && change.value == "1")
                            if (!isLike || change.op == SyncOp.DELETE) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "like")
                                    put("op", "D")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                }, change.changeId))
                            } else {
                                val song = songRepository.getSongById(change.entityKey).firstOrNull()
                                val title = song?.title ?: "Track ${change.entityKey}"
                                val artist = song?.artistName?.firstOrNull() ?: "Unknown"
                                val album = song?.albumName ?: "Streamify"
                                val durationSec = song?.durationSeconds ?: 0
                                val thumbUrl = song?.thumbnails ?: ""
                                val createdAt = song?.favoriteAt?.toString() ?: Instant.fromEpochMilliseconds(changeEpochMs).toString()
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "like")
                                    put("op", "U")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("created_at", createdAt)
                                        put("meta", buildJsonObject {
                                            put("title", title)
                                            put("artist", artist)
                                            put("album", album)
                                            put("duration_sec", durationSec)
                                            put("thumb_url", thumbUrl)
                                        })
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.LIBRARY_TRACK -> {
                            val inLib = change.op != SyncOp.DELETE && change.value != "0"
                            if (!inLib) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "library_track")
                                    put("op", "D")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                }, change.changeId))
                            } else {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "library_track")
                                    put("op", "U")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("added_at", Instant.fromEpochMilliseconds(changeEpochMs).toString())
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.ARTIST_FOLLOW -> {
                            val isFollow = change.op != SyncOp.DELETE && change.value != "0"
                            if (!isFollow) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "D")
                                    put("key", "artist:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "artist")
                                        put("item_id", change.entityKey)
                                    })
                                }, change.changeId))
                            } else {
                                val artist = artistRepository.getArtistById(change.entityKey).firstOrNull()
                                val name = artist?.name ?: "Artist"
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "U")
                                    put("key", "artist:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "artist")
                                        put("item_id", change.entityKey)
                                        put("name", name)
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.ALBUM_LIKE -> {
                            val isLiked = change.op != SyncOp.DELETE && change.value != "0"
                            if (!isLiked) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "D")
                                    put("key", "album:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "album")
                                        put("item_id", change.entityKey)
                                    })
                                }, change.changeId))
                            } else {
                                val album = albumRepository.getAlbum(change.entityKey).firstOrNull()
                                val title = album?.title ?: "Album"
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "U")
                                    put("key", "album:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "album")
                                        put("item_id", change.entityKey)
                                        put("title", title)
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.PLAYLIST_LIKE -> {
                            val isLiked = change.op != SyncOp.DELETE && change.value != "0"
                            if (!isLiked) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "D")
                                    put("key", "playlist:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "playlist")
                                        put("item_id", change.entityKey)
                                    })
                                }, change.changeId))
                            } else {
                                val pl = playlistRepository.getPlaylist(change.entityKey).firstOrNull()
                                val title = pl?.title ?: "Playlist"
                                val thumb = pl?.thumbnails ?: ""
                                val count = (pl?.trackCount ?: 0).toString()
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "U")
                                    put("key", "playlist:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "playlist")
                                        put("item_id", change.entityKey)
                                        put("metadata", buildJsonObject {
                                            put("title", title)
                                            put("thumbnail", thumb)
                                            put("track_count", count)
                                        })
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.PODCAST_FAVORITE -> {
                            val isFav = change.op != SyncOp.DELETE && change.value != "0"
                            if (!isFav) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "D")
                                    put("key", "podcast:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "podcast")
                                        put("item_id", change.entityKey)
                                    })
                                }, change.changeId))
                            } else {
                                val pod = podcastRepository.getPodcast(change.entityKey).firstOrNull()
                                val title = pod?.title ?: "Podcast"
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "favorite")
                                    put("op", "U")
                                    put("key", "podcast:${change.entityKey}")
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("item_type", "podcast")
                                        put("item_id", change.entityKey)
                                        put("title", title)
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.LOCAL_PLAYLIST -> {
                            if (change.op == SyncOp.DELETE) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "playlist")
                                    put("op", "D")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                }, change.changeId))
                            } else {
                                val localPl = syncOutboxRepository.getLocalPlaylistBySyncId(change.entityKey)
                                if (localPl != null) {
                                    opMappings.add(OutboxOpMapping(buildJsonObject {
                                        put("entity", "playlist")
                                        put("op", "U")
                                        put("key", change.entityKey)
                                        put("hlc", changeHlc)
                                        put("data", buildJsonObject {
                                            put("name", localPl.title)
                                            put("description", "")
                                            put("cover_url", localPl.thumbnail ?: "")
                                            put("is_public", false)
                                            put("youtube_playlist_id", localPl.youtubePlaylistId)
                                        })
                                    }, change.changeId))
                                } else {
                                    unhandledChangeIds.add(change.changeId)
                                }
                            }
                        }

                        SyncKind.LOCAL_PLAYLIST_TRACK -> {
                            val parts = change.entityKey.split("|")
                            val plSyncId = parts.getOrNull(0) ?: ""
                            val videoId = parts.getOrNull(1) ?: ""
                            val trackKey = if (videoId.isNotEmpty()) "$plSyncId|$videoId" else change.entityKey
                            val inPlaylist = change.op != SyncOp.DELETE && change.value != "0"
                            if (!inPlaylist) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "playlist_track")
                                    put("op", "D")
                                    put("key", videoId.ifEmpty { change.entityKey })
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("playlist_id", plSyncId)
                                        put("track_id", videoId)
                                    })
                                }, change.changeId))
                            } else {
                                val localPl = syncOutboxRepository.getLocalPlaylistBySyncId(plSyncId)
                                val trackPos = localPl?.let {
                                    syncOutboxRepository.getPlaylistTrackOrder(it.id).indexOf(videoId).takeIf { idx -> idx >= 0 }
                                } ?: 0
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "playlist_track")
                                    put("op", "U")
                                    put("key", trackKey)
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("playlist_id", plSyncId)
                                        put("track_id", videoId)
                                        put("position", trackPos)
                                    })
                                }, change.changeId))
                            }
                        }

                        SyncKind.LOCAL_PLAYLIST_ORDER -> {
                            val localPl = syncOutboxRepository.getLocalPlaylistBySyncId(change.entityKey)
                            if (localPl != null) {
                                val orderedTrackIds = syncOutboxRepository.getPlaylistTrackOrder(localPl.id)
                                if (orderedTrackIds.isNotEmpty()) {
                                    for ((idx, trkId) in orderedTrackIds.withIndex()) {
                                        val trackKey = "${change.entityKey}|$trkId"
                                        opMappings.add(OutboxOpMapping(buildJsonObject {
                                            put("entity", "playlist_track")
                                            put("op", "U")
                                            put("key", trackKey)
                                            put("hlc", changeHlc)
                                            put("data", buildJsonObject {
                                                put("playlist_id", change.entityKey)
                                                put("track_id", trkId)
                                                put("position", idx)
                                            })
                                        }, change.changeId))
                                    }
                                } else {
                                    unhandledChangeIds.add(change.changeId)
                                }
                            } else {
                                unhandledChangeIds.add(change.changeId)
                            }
                        }

                        SyncKind.HISTORY -> {
                            val ev = historyEvents[change.entityKey]
                            val song = ev?.let { songRepository.getSongById(it.videoId).firstOrNull() }
                            if (ev == null) {
                                Logger.w(TAG, "PlaybackEvent missing for history outbox key=${change.entityKey}; using fallback op")
                            }
                            opMappings.add(OutboxOpMapping(buildHistoryOutboxOp(change, ev, song), change.changeId))
                        }

                        SyncKind.SETTINGS -> {
                            if (change.entityKey in SYNCABLE_SETTINGS_KEYS) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "settings")
                                    put("op", "U")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("settings", buildJsonObject {
                                            put(change.entityKey, change.value ?: "")
                                        })
                                    })
                                }, change.changeId))
                            } else {
                                unhandledChangeIds.add(change.changeId)
                            }
                        }

                        SyncKind.EPISODE_STATE -> {
                            val isDelete = change.op == SyncOp.DELETE
                            if (isDelete) {
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "episode_state")
                                    put("op", "D")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                }, change.changeId))
                            } else {
                                val dataObj = try {
                                    change.value?.let { Json.parseToJsonElement(it).jsonObject }
                                } catch (_: Exception) { null }
                                opMappings.add(OutboxOpMapping(buildJsonObject {
                                    put("entity", "episode_state")
                                    put("op", "U")
                                    put("key", change.entityKey)
                                    put("hlc", changeHlc)
                                    put("data", buildJsonObject {
                                        put("podcast_id", dataObj?.get("podcast_id")?.jsonPrimitive?.contentOrNull ?: "")
                                        put("position_sec", dataObj?.get("position_sec")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0)
                                        put("completed", dataObj?.get("completed")?.jsonPrimitive?.booleanOrNull ?: false)
                                    })
                                }, change.changeId))
                            }
                        }
                    }
                }

                if (unhandledChangeIds.isNotEmpty()) {
                    syncOutboxRepository.markRejected(unhandledChangeIds)
                }

                if (opMappings.isNotEmpty()) {
                    val chunkedMappings = opMappings.chunked(100)
                    for (chunk in chunkedMappings) {
                        val chunkOps = chunk.map { it.op }
                        val pushAttempt = SupabaseLibrarySync.syncPush(JsonArray(chunkOps), deviceId)
                        val pushRes = pushAttempt.getOrNull()
                        if (pushRes != null) {
                            pushRes.serverTimeMs?.let { HybridLogicalClock.updateServerTime(it) }
                            val appliedChangeIds = mutableSetOf<String>()
                            val rejectedChangeIds = mutableSetOf<String>()

                            if (pushRes.results.isNotEmpty()) {
                                for ((idx, result) in pushRes.results.withIndex()) {
                                    val mapping = chunk.getOrNull(idx)
                                    if (mapping != null) {
                                        when (result.status) {
                                            "applied", "stale" -> appliedChangeIds.add(mapping.changeId)
                                            "rejected" -> rejectedChangeIds.add(mapping.changeId)
                                        }
                                    }
                                }
                            } else if (pushRes.rejected == 0 && pushRes.cursor > 0L) {
                                appliedChangeIds.addAll(chunk.map { it.changeId })
                            }

                            // If an individual change had any rejected ops, do not mark it applied
                            appliedChangeIds.removeAll(rejectedChangeIds)

                            if (appliedChangeIds.isNotEmpty()) {
                                syncOutboxRepository.markSent(appliedChangeIds.toList(), pushRes.cursor)
                            }
                            if (rejectedChangeIds.isNotEmpty()) {
                                syncOutboxRepository.markRejected(rejectedChangeIds.toList())
                                _syncState.value = SyncStatus.Error("Sync push rejected ${rejectedChangeIds.size} changes")
                            }
                            _syncMetrics.update {
                                it.copy(
                                    totalAppliedOps = it.totalAppliedOps + appliedChangeIds.size,
                                    totalRejectedOps = it.totalRejectedOps + rejectedChangeIds.size,
                                    pendingOutboxCount = maxOf(0, it.pendingOutboxCount - appliedChangeIds.size),
                                )
                            }
                            // Pull cursor is NEVER advanced by sync_push
                        } else {
                            val err = pushAttempt.exceptionOrNull()
                            if (isTerminalClientRejection(err)) {
                                val rejectedIds = chunk.map { it.changeId }
                                syncOutboxRepository.markRejected(rejectedIds)
                                _syncState.value = SyncStatus.Error("Sync push rejected ${rejectedIds.size} changes (4xx)")
                            } else {
                                allChunksSucceeded = false
                            }
                        }
                    }
                }

                val sevenDaysAgo = Clock.System.now().toEpochMilliseconds() - 7 * 24 * 60 * 60 * 1000L
                syncOutboxRepository.pruneSent(sevenDaysAgo)
            }
            return allChunksSucceeded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "syncOutboxPushInternal failed: ${e.message}")
            return false
        }
    }

    /**
     * Builds a `history` sync_push operation from [change], enriching with [event] and [song]
     * when available and falling back to [change]'s own metadata if [event] is missing (e.g. null
     * `PlaybackEventEntity.syncId` or migration gap) so offline plays are never silently rejected.
     */
    internal fun buildHistoryOutboxOp(
        change: SyncChangeEntity,
        event: PlaybackEventEntity?,
        song: SongEntity?,
    ): JsonObject {
        val clientEventId = event?.syncId ?: change.entityKey
        val fallbackMeta = if (event == null && !change.value.isNullOrBlank()) {
            try {
                Json.parseToJsonElement(change.value!!).jsonObject
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val trackId = event?.videoId
            ?: fallbackMeta?.get("track_id")?.jsonPrimitive?.contentOrNull
            ?: ""
        val listenedDurationSec = event?.listenedSecond
            ?: fallbackMeta?.get("listened_duration_sec")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: 0
        val albumId = event?.albumBrowseId
            ?: fallbackMeta?.get("album_id")?.jsonPrimitive?.contentOrNull
            ?: ""
        val listenedAt = event?.timestamp?.toString()
            ?: fallbackMeta?.get("listened_at")?.jsonPrimitive?.contentOrNull
            ?: Instant.fromEpochMilliseconds(normalizeToEpochMs(change.changedAt)).toString()

        return buildJsonObject {
            put("entity", "history")
            put("op", "I")
            put("key", clientEventId)
            put("hlc", normalizeToHlc(change.changedAt))
            put("data", buildJsonObject {
                put("client_event_id", clientEventId)
                put("track_id", trackId)
                put("listened_duration_sec", listenedDurationSec)
                put("artist_id", "")
                put("album_id", albumId)
                put("title", song?.title ?: fallbackMeta?.get("title")?.jsonPrimitive?.contentOrNull ?: "")
                put("artist_name", song?.artistName?.firstOrNull() ?: fallbackMeta?.get("artist_name")?.jsonPrimitive?.contentOrNull ?: "")
                put("album_name", song?.albumName ?: fallbackMeta?.get("album_name")?.jsonPrimitive?.contentOrNull ?: "")
                put("listened_at", listenedAt)
            })
        }
    }

    /**
     * Applies an incoming SyncPullOp to local Room SQLite.
     * Returns `true` if applied cleanly, or `false` if an exception occurred (so the pull cursor
     * is held back for retry instead of silently dropping the mutation).
     */
    private suspend fun applyDeltaOp(
        op: SyncPullOp,
        prefetchedTracks: Map<String, CloudTrack> = emptyMap(),
    ): Boolean {
        return try {
            when (op.entity) {
                "like" -> {
                    if (op.op == "D") {
                        songRepository.updateLikeStatus(op.key, 0)
                    } else {
                        val existing = songRepository.getSongById(op.key).firstOrNull()
                        val meta = op.data?.get("snapshot")?.jsonObject
                            ?: op.data?.get("meta")?.jsonObject
                        val cloudTrack = prefetchedTracks[op.key]
                        if (existing == null) {
                            val entity = buildHydratedSongEntity(
                                videoId = op.key,
                                cloudTrack = cloudTrack,
                                inlineMeta = meta,
                                likeStatus = "LIKE",
                                liked = true,
                            )
                            songRepository.insertSong(entity).lastOrNull()
                        } else {
                            upgradeExistingPlaceholderIfNeeded(existing, cloudTrack, meta)
                        }
                        songRepository.updateLikeStatus(op.key, 1)
                    }
                }
                "favorite" -> {
                    val itemType = op.data?.get("item_type")?.jsonPrimitive?.contentOrNull
                        ?: op.key.substringBefore(":")
                    val itemId = op.data?.get("item_id")?.jsonPrimitive?.contentOrNull
                        ?: op.key.substringAfter(":")
                    val isLiked = op.op != "D"
                    val meta = op.data?.get("metadata")?.jsonObject ?: op.data?.get("meta")?.jsonObject ?: op.data
                    when (itemType) {
                        "artist" -> {
                            if (isLiked && artistRepository.getArtistById(itemId).firstOrNull() == null) {
                                val name = meta?.get("name")?.jsonPrimitive?.contentOrNull
                                    ?: meta?.get("title")?.jsonPrimitive?.contentOrNull
                                    ?: "Artist"
                                val thumb = meta?.get("thumb")?.jsonPrimitive?.contentOrNull
                                    ?: meta?.get("cover_url")?.jsonPrimitive?.contentOrNull
                                artistRepository.insertArtist(
                                    ArtistEntity(
                                        channelId = itemId,
                                        name = name,
                                        thumbnails = thumb?.ifBlank { null },
                                        followed = true,
                                    )
                                )
                            }
                            artistRepository.updateFollowedStatus(itemId, if (isLiked) 1 else 0)
                        }
                        "album" -> {
                            if (isLiked && albumRepository.getAlbum(itemId).firstOrNull() == null) {
                                val title = meta?.get("title")?.jsonPrimitive?.contentOrNull
                                    ?: meta?.get("name")?.jsonPrimitive?.contentOrNull
                                    ?: "Album"
                                val thumb = meta?.get("thumb")?.jsonPrimitive?.contentOrNull
                                    ?: meta?.get("cover_url")?.jsonPrimitive?.contentOrNull
                                albumRepository.insertAlbum(
                                    AlbumEntity(
                                        browseId = itemId,
                                        audioPlaylistId = "",
                                        description = "",
                                        duration = null,
                                        durationSeconds = 0,
                                        thumbnails = thumb?.ifBlank { null },
                                        title = title,
                                        trackCount = 0,
                                        type = "Album",
                                        year = null,
                                        liked = true,
                                    )
                                ).lastOrNull()
                            }
                            albumRepository.updateAlbumLiked(itemId, if (isLiked) 1 else 0)
                        }
                        "podcast" -> podcastRepository.favoritePodcast(itemId, isLiked).firstOrNull()
                        "playlist" -> playlistRepository.updatePlaylistLiked(itemId, if (isLiked) 1 else 0)
                    }
                }
                "library_track" -> {
                    if (op.op == "D") {
                        songRepository.updateSongInLibrary(Config.REMOVED_SONG_DATE_TIME, op.key).firstOrNull()
                    } else {
                        val existing = songRepository.getSongById(op.key).firstOrNull()
                        val cloudTrack = prefetchedTracks[op.key]
                        if (existing == null) {
                            val entity = buildHydratedSongEntity(
                                videoId = op.key,
                                cloudTrack = cloudTrack,
                                inlineMeta = null,
                                likeStatus = "INDIFFERENT",
                                liked = false,
                                inLibrary = now(),
                            )
                            songRepository.insertSong(entity).lastOrNull()
                        } else {
                            upgradeExistingPlaceholderIfNeeded(existing, cloudTrack, null)
                            songRepository.updateSongInLibrary(now(), op.key).firstOrNull()
                        }
                    }
                }
                "playlist" -> {
                    val localPlaylists = localPlaylistRepository.getAllLocalPlaylists().firstOrNull() ?: emptyList()
                    val matched = localPlaylists.find { it.syncId == op.key }
                    if (op.op == "D") {
                        if (matched != null) {
                            localPlaylistRepository.deleteLocalPlaylist(matched.id, "Synced deletion").firstOrNull()
                        }
                    } else {
                        val name = op.data?.get("name")?.jsonPrimitive?.contentOrNull ?: "Synced Playlist"
                        val cover = op.data?.get("cover_url")?.jsonPrimitive?.contentOrNull
                        val ytId = op.data?.get("youtube_playlist_id")?.jsonPrimitive?.contentOrNull
                        if (matched == null) {
                            localPlaylistRepository.insertLocalPlaylist(
                                LocalPlaylistEntity(
                                    title = name,
                                    thumbnail = cover?.ifBlank { null },
                                    syncId = op.key,
                                    youtubePlaylistId = ytId
                                ),
                                "Synced from Cloud"
                            ).firstOrNull()
                        }
                    }
                }
                "playlist_track" -> {
                    val resolved = resolvePlaylistTrackIds(op)
                    if (resolved != null) {
                        val (playlistIdStr, trackId) = resolved
                        val localPlaylists = localPlaylistRepository.getAllLocalPlaylists().firstOrNull() ?: emptyList()
                        val matched = localPlaylists.find { it.syncId == playlistIdStr }
                        if (matched != null) {
                            val existing = songRepository.getSongById(trackId).firstOrNull()
                            val cloudTrack = prefetchedTracks[trackId]
                            val song = if (existing == null) {
                                buildHydratedSongEntity(
                                    videoId = trackId,
                                    cloudTrack = cloudTrack,
                                    inlineMeta = null,
                                    likeStatus = "INDIFFERENT",
                                    liked = false,
                                ).also { songRepository.insertSong(it).lastOrNull() }
                            } else {
                                upgradeExistingPlaceholderIfNeeded(existing, cloudTrack, null)
                                existing
                            }
                            if (op.op == "D") {
                                localPlaylistRepository.removeTrackFromLocalPlaylist(
                                    id = matched.id,
                                    song = song,
                                    successMessage = "",
                                    updatedYtMessage = "",
                                    errorMessage = ""
                                ).firstOrNull()
                            } else {
                                val existingPair = localPlaylistRepository.getPlaylistPairOfSong(matched.id, trackId).firstOrNull()
                                if (existingPair == null) {
                                    localPlaylistRepository.addTrackToLocalPlaylist(
                                        id = matched.id,
                                        song = song,
                                        successMessage = "",
                                        updatedYtMessage = "",
                                        errorMessage = ""
                                    ).firstOrNull()
                                }
                                val targetPos = op.data?.get("position")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                                if (targetPos != null && targetPos >= 0 && (existingPair == null || existingPair.position != targetPos)) {
                                    localPlaylistRepository.changePositionOfSongInPlaylist(
                                        playlistId = matched.id,
                                        videoId = trackId,
                                        newPosition = targetPos,
                                    ).firstOrNull()
                                }
                            }
                        }
                    }
                }
                "settings" -> {
                    val nestedSettings = op.data?.get("settings") as? kotlinx.serialization.json.JsonObject
                    isApplyingRemoteSetting = true
                    try {
                        if (nestedSettings != null) {
                            for ((k, v) in nestedSettings) {
                                val spec = SettingsSyncRegistry.byKey[k] ?: continue
                                val strVal = (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                                if (strVal != null) {
                                    markRemoteSettingWrite(k, strVal)
                                    spec.write(dataStoreManager, strVal)
                                }
                            }
                        } else {
                            val key = op.data?.get("key")?.jsonPrimitive?.contentOrNull ?: op.key
                            val value = op.data?.get("value")?.jsonPrimitive?.contentOrNull
                                ?: op.data?.get("val")?.jsonPrimitive?.contentOrNull
                            val spec = SettingsSyncRegistry.byKey[key]
                            if (spec != null && value != null) {
                                markRemoteSettingWrite(key, value)
                                spec.write(dataStoreManager, value)
                            }
                        }
                    } finally {
                        isApplyingRemoteSetting = false
                    }
                }
                "search" -> {
                    if (op.op != "D") {
                        searchRepository.insertSearchHistory(SearchHistory(op.key)).firstOrNull()
                    }
                }
                "history" -> {
                    if (op.op != "D") {
                        val trackId = op.data?.get("track_id")?.jsonPrimitive?.contentOrNull ?: op.key
                        val artistId = op.data?.get("artist_id")?.jsonPrimitive?.contentOrNull
                        val albumId = op.data?.get("album_id")?.jsonPrimitive?.contentOrNull
                        val dur = op.data?.get("listened_duration_sec")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                        val cloudEventId = op.data?.get("client_event_id")?.jsonPrimitive?.contentOrNull ?: op.key
                        if (trackId.isNotBlank() && !trackId.startsWith("trk_")) {
                            val existing = syncOutboxRepository.getPlaybackEventsBySyncIds(listOf(cloudEventId))
                            if (existing.isEmpty()) {
                                analyticsRepository.insertPlaybackEvent(
                                    videoId = trackId,
                                    channelIds = listOfNotNull(artistId),
                                    albumBrowseId = albumId,
                                    durationSecond = dur,
                                    listenedSecond = dur,
                                    syncId = cloudEventId,
                                    recordSync = false,
                                ).firstOrNull()
                            }
                        }
                    }
                }
                "episode_state" -> {
                    val episodeId = op.key
                    val podcastId = op.data?.get("podcast_id")?.jsonPrimitive?.contentOrNull ?: ""
                    val pos = op.data?.get("position_sec")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                    val comp = op.data?.get("completed")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
                    val opHlc = op.hlc ?: 0L
                    updateLocalEpisodeState(episodeId, podcastId, pos, comp, opHlc)
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "applyDeltaOp failed for entity=${op.entity} key=${op.key}: ${e.message}")
            false
        }
    }

    /**
     * V3 Presence Synchronization with HLC guard and dual-write backward compatibility.
     */
    private suspend fun syncPresenceInternal(targetUserId: String, deviceId: String, hlc: Long) {
        try {
            val localMediaId = dataStoreManager.recentMediaId.firstOrNull() ?: ""
            val localPosStr = dataStoreManager.recentPosition.firstOrNull() ?: "0"
            val localPos = localPosStr.toLongOrNull() ?: 0L
            val localQueue = songRepository.getSavedQueue().firstOrNull()?.firstOrNull()?.listTrack?.map { it.videoId } ?: emptyList()

            // 1. Single presence driver (S29 P0-1/P1-3): route through Plane C v2 via
            //    StreamifySyncCoordinator with the locally observed handoffEpoch instead of
            //    the legacy V3 heartbeat_presence RPC.
            if (localMediaId.isNotBlank() && !localMediaId.startsWith("trk_")) {
                val coordinator = runCatching {
                    org.koin.mp.KoinPlatform.getKoin()
                        .getOrNull<com.streamify.sync.v5.StreamifySyncCoordinator>()
                }.getOrNull()
                if (coordinator != null) {
                    val deviceInfo = com.streamify.supabase.resolvePlatformDeviceInfo()
                    val observedEpoch = runCatching {
                        org.koin.mp.KoinPlatform.getKoin()
                            .getOrNull<com.streamify.continuity.bridge.ConnectPlaybackBridge>()
                            ?.coordinator?.state?.value?.handoffEpoch
                    }.getOrNull()?.takeIf { it > 0L }
                    coordinator.sendPresenceHeartbeat(
                        com.streamify.sync.v5.planec.PlaybackLeaseSnapshot(
                            deviceId = deviceId,
                            deviceName = deviceInfo.deviceModel,
                            platform = deviceInfo.platform,
                            isPlaying = isCurrentPlaybackActive,
                            trackId = localMediaId,
                            positionMs = localPos,
                            expectedEpoch = observedEpoch,
                        ),
                    )
                }
            }

            // 2. Remote presence hand-off if local device is idle
            if (localMediaId.isBlank()) {
                val latestPresence = SupabaseLibrarySync.fetchLatestPresence().getOrNull()
                val trackId = latestPresence?.trackId
                if (latestPresence != null && !trackId.isNullOrBlank() && latestPresence.deviceId != deviceId) {
                    dataStoreManager.saveRecentSong(trackId, latestPresence.positionMs)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun parseIsoToLocalDateTime(iso: String?): LocalDateTime? {
        if (iso.isNullOrBlank()) return null
        return try {
            Instant.parse(iso).toLocalDateTime(TimeZone.currentSystemDefault())
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns the playlist's durable UUID `syncId`, generating and persisting one
     * if missing or using a legacy deterministic prefix (`00000000-0000-4000-8000-`).
     */
    internal suspend fun resolveOrPersistPlaylistSyncId(
        playlist: LocalPlaylistEntity,
        persistSyncId: suspend (Long, String) -> Unit,
    ): String {
        val currentSyncId = playlist.syncId
        return if (currentSyncId.isNullOrBlank() || currentSyncId.startsWith("00000000-0000-4000-8000-")) {
            HybridLogicalClock.randomUuid().also { generatedId ->
                persistSyncId(playlist.id, generatedId)
            }
        } else {
            currentSyncId
        }
    }

    private fun formatDuration(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }

    internal fun normalizeTrackThumbUrl(url: String?, videoId: String): String? {
        val trimmed = url?.trim()?.ifBlank { null }
        val normalized = when {
            trimmed == null -> null
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            else -> trimmed
        }
        if (normalized != null) return normalized
        return if (videoId.isNotBlank() && !videoId.startsWith("trk_")) {
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        } else {
            null
        }
    }

    internal fun resolvePlaylistTrackIds(op: SyncPullOp): Pair<String, String>? {
        val dataPl = op.data?.get("playlist_id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val dataTrk = op.data?.get("track_id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (dataPl != null && dataTrk != null) {
            return dataPl to dataTrk
        }
        if ('|' in op.key) {
            val pl = op.key.substringBefore('|')
            val trk = op.key.substringAfter('|')
            if (pl.isNotBlank() && trk.isNotBlank()) {
                return pl to trk
            }
        }
        return null
    }

    internal fun collectMissingTrackIdsForDeltaOps(ops: List<SyncPullOp>): List<String> {
        return ops.asSequence()
            .filter { it.op != "D" }
            .mapNotNull { op ->
                when (op.entity) {
                    "like" -> {
                        val meta = op.data?.get("snapshot")?.jsonObject ?: op.data?.get("meta")?.jsonObject
                        val hasTitle = meta?.get("title")?.jsonPrimitive?.contentOrNull
                            ?.let { it.isNotBlank() && it != "Synced Track" } == true
                        val hasThumb = meta?.let {
                            it["cover_url"] ?: it["thumb"] ?: it["thumb_url"]
                        }?.jsonPrimitive?.contentOrNull?.isNotBlank() == true
                        if (hasTitle && hasThumb) null else op.key
                    }
                    "library_track" -> op.key
                    "playlist_track" -> op.data?.get("track_id")?.jsonPrimitive?.contentOrNull
                    else -> null
                }
            }
            .filter { it.isNotBlank() && !it.startsWith("trk_") }
            .distinct()
            .toList()
    }

    internal fun buildHydratedSongEntity(
        videoId: String,
        cloudTrack: CloudTrack?,
        inlineMeta: JsonObject?,
        likeStatus: String,
        liked: Boolean,
        inLibrary: LocalDateTime = Config.REMOVED_SONG_DATE_TIME,
        favoriteAt: LocalDateTime? = null,
        downloadedAt: LocalDateTime = now(),
    ): SongEntity {
        val inlineTitle = MetadataSanitizer.cleanTitleOrNull(
            inlineMeta?.get("title")?.jsonPrimitive?.contentOrNull,
        )
        val cloudTitle = MetadataSanitizer.cleanTitleOrNull(cloudTrack?.title)
        val title = inlineTitle ?: cloudTitle ?: "Synced Track"

        val artist = MetadataSanitizer.cleanArtistOrNull(
            inlineMeta?.get("artist")?.jsonPrimitive?.contentOrNull,
        )
            ?: MetadataSanitizer.cleanArtistOrNull(cloudTrack?.artist)
            ?: "Unknown Artist"
        val album = MetadataSanitizer.cleanAlbumOrNull(
            inlineMeta?.get("album")?.jsonPrimitive?.contentOrNull,
        )
            ?: MetadataSanitizer.cleanAlbumOrNull(cloudTrack?.album)
            ?: "Streamify"
        val durationSec = inlineMeta?.get("duration_sec")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: cloudTrack?.durationSec
            ?: 0
        val rawThumb = inlineMeta?.get("cover_url")?.jsonPrimitive?.contentOrNull
            ?: inlineMeta?.get("thumb")?.jsonPrimitive?.contentOrNull
            ?: inlineMeta?.get("thumb_url")?.jsonPrimitive?.contentOrNull
            ?: cloudTrack?.coverUrl

        return SongEntity(
            videoId = videoId,
            albumId = null,
            albumName = album,
            artistId = null,
            artistName = listOf(artist),
            duration = formatDuration(durationSec),
            durationSeconds = durationSec,
            isAvailable = true,
            isExplicit = false,
            likeStatus = likeStatus,
            thumbnails = normalizeTrackThumbUrl(rawThumb, videoId),
            title = title,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            liked = liked,
            totalPlayTime = 0,
            downloadState = DownloadState.STATE_NOT_DOWNLOADED,
            favoriteAt = favoriteAt,
            downloadedAt = downloadedAt,
            inLibrary = inLibrary,
            canvasUrl = null,
            canvasThumbUrl = null,
        )
    }

    private suspend fun upgradeExistingPlaceholderIfNeeded(
        existing: SongEntity,
        cloudTrack: CloudTrack?,
        inlineMeta: JsonObject?,
    ) {
        val cleanTitle = MetadataSanitizer.cleanTitleOrNull(
            inlineMeta?.get("title")?.jsonPrimitive?.contentOrNull,
        ) ?: MetadataSanitizer.cleanTitleOrNull(cloudTrack?.title)
        val cleanArtist = MetadataSanitizer.cleanArtistOrNull(
            inlineMeta?.get("artist")?.jsonPrimitive?.contentOrNull,
        ) ?: MetadataSanitizer.cleanArtistOrNull(cloudTrack?.artist)
        val cleanAlbum = MetadataSanitizer.cleanAlbumOrNull(
            inlineMeta?.get("album")?.jsonPrimitive?.contentOrNull,
        ) ?: MetadataSanitizer.cleanAlbumOrNull(cloudTrack?.album)

        val needsTitleRepair = cleanTitle != null && MetadataSanitizer.isPlaceholderTitle(existing.title)
        val needsArtistRepair = cleanArtist != null && MetadataSanitizer.isPlaceholderArtist(existing.artistName?.firstOrNull())
        val needsAlbumRepair = cleanAlbum != null && existing.albumName.isNullOrBlank()
        if (needsTitleRepair || needsArtistRepair || needsAlbumRepair) {
            songRepository.insertSong(
                existing.copy(
                    title = if (needsTitleRepair) cleanTitle!! else existing.title,
                    artistName = if (needsArtistRepair) listOf(cleanArtist!!) else existing.artistName,
                    albumName = if (needsAlbumRepair) cleanAlbum else existing.albumName,
                ),
            ).lastOrNull()
        }

        if (existing.thumbnails.isNullOrBlank()) {
            val rawThumb = inlineMeta?.get("cover_url")?.jsonPrimitive?.contentOrNull
                ?: inlineMeta?.get("thumb")?.jsonPrimitive?.contentOrNull
                ?: inlineMeta?.get("thumb_url")?.jsonPrimitive?.contentOrNull
                ?: cloudTrack?.coverUrl
            val resolvedThumb = normalizeTrackThumbUrl(rawThumb, existing.videoId)
            if (!resolvedThumb.isNullOrBlank()) {
                songRepository.updateThumbnailsSongEntity(resolvedThumb, existing.videoId).firstOrNull()
            }
        }
        if (existing.durationSeconds <= 0) {
            val durationSec = inlineMeta?.get("duration_sec")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: cloudTrack?.durationSec
                ?: 0
            if (durationSec > 0) {
                songRepository.updateDurationSeconds(durationSec, existing.videoId)
            }
        }
    }

    suspend fun getLocalEpisodeStates(): Map<String, LocalEpisodeState> {
        val raw = dataStoreManager.getString("streamify_podcast_episode_states").firstOrNull() ?: return emptyMap()
        return try {
            val jsonObj = json.parseToJsonElement(raw).jsonObject
            jsonObj.mapValues { (epId, elem) ->
                val obj = elem.jsonObject
                LocalEpisodeState(
                    episodeId = epId,
                    podcastId = obj["podcast_id"]?.jsonPrimitive?.contentOrNull ?: "",
                    positionSec = obj["position_sec"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                    completed = obj["completed"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                    modifiedHlc = obj["modified_hlc"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                )
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    suspend fun saveLocalEpisodeStates(states: Map<String, LocalEpisodeState>) {
        try {
            val jsonObj = buildJsonObject {
                states.forEach { (epId, state) ->
                    put(epId, buildJsonObject {
                        put("podcast_id", state.podcastId)
                        put("position_sec", state.positionSec)
                        put("completed", state.completed)
                        put("modified_hlc", state.modifiedHlc)
                    })
                }
            }
            dataStoreManager.putString("streamify_podcast_episode_states", jsonObj.toString())
        } catch (_: Exception) {
        }
    }

    suspend fun updateLocalEpisodeState(
        episodeId: String,
        podcastId: String,
        positionSec: Int,
        completed: Boolean,
        hlc: Long = 0L
    ) {
        val current = getLocalEpisodeStates().toMutableMap()
        val existing = current[episodeId]
        val resolvedHlc = if (hlc > 0L) hlc else HybridLogicalClock.now()
        if (existing == null || resolvedHlc >= existing.modifiedHlc) {
            current[episodeId] = LocalEpisodeState(
                episodeId = episodeId,
                podcastId = podcastId.ifBlank { existing?.podcastId ?: "" },
                positionSec = positionSec,
                completed = completed,
                modifiedHlc = resolvedHlc
            )
            saveLocalEpisodeStates(current)
        }
    }

    suspend fun recordEpisodeProgress(
        episodeId: String,
        podcastId: String,
        positionSec: Int,
        completed: Boolean
    ) {
        val hlc = HybridLogicalClock.now()
        updateLocalEpisodeState(episodeId, podcastId, positionSec, completed, hlc)
        try {
            val deviceId = getOrCreateDeviceId()
            val payload = buildJsonObject {
                put("podcast_id", podcastId)
                put("position_sec", positionSec)
                put("completed", completed)
            }.toString()
            syncOutboxRepository.recordPending(
                SyncChangeEntity(
                    changeId = HybridLogicalClock.randomUuid(),
                    entity = SyncKind.EPISODE_STATE,
                    entityKey = episodeId,
                    op = SyncOp.UPSERT,
                    value = payload,
                    changedAt = nextOutboxMillis(),
                    deviceId = deviceId,
                )
            )
        } catch (_: Exception) {}
        val targetUserId = SupabaseClient.currentUser.value?.id
        if (!isGuestUserId(targetUserId)) {
            SupabaseLibrarySync.syncEpisodeState(
                episodeId = episodeId,
                podcastId = podcastId,
                positionSec = positionSec,
                completed = completed,
                hlc = hlc,
                userId = targetUserId
            )
        }
    }

    fun onPlaybackTrackChanged(
        trackId: String,
        title: String,
        artistName: String,
        albumId: String,
        albumName: String,
        durationSec: Int,
    ) {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        playbackTracker.onTrackChanged(
            trackId = trackId,
            title = title,
            artistName = artistName,
            albumId = albumId,
            albumName = albumName,
            durationSec = durationSec,
            nowMs = nowMs,
        )?.let { enqueuePlaybackFlush(it) }
    }

    fun onPlaybackProgressTick(
        trackId: String,
        title: String,
        artistName: String,
        albumId: String,
        albumName: String,
        durationSec: Int,
    ) {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        playbackTracker.onProgressTick(
            trackId = trackId,
            title = title,
            artistName = artistName,
            albumId = albumId,
            albumName = albumName,
            durationSec = durationSec,
            nowMs = nowMs,
        )?.let { enqueuePlaybackFlush(it) }
    }

    fun flushActivePlaybackSession() {
        playbackTracker.onPausedOrEnded()?.let { enqueuePlaybackFlush(it) }
    }

    private fun enqueuePlaybackFlush(flush: PlaybackHistoryFlush) {
        scope.launch {
            try {
                val deviceId = getOrCreateDeviceId()
                val outboxTs = nextOutboxMillis()
                val metaJson = buildJsonObject {
                    put("track_id", flush.trackId)
                    put("listened_duration_sec", flush.listenedSec)
                    put("album_id", flush.albumId)
                    put("title", flush.title)
                    put("artist_name", flush.artistName)
                    put("album_name", flush.albumName)
                    put("listened_at", Instant.fromEpochMilliseconds(flush.startedAtMs).toString())
                }.toString()
                syncOutboxRepository.recordPending(
                    SyncChangeEntity(
                        changeId = HybridLogicalClock.randomUuid(),
                        entity = SyncKind.HISTORY,
                        entityKey = flush.clientEventId,
                        op = SyncOp.ADD,
                        value = metaJson,
                        changedAt = outboxTs,
                        deviceId = deviceId,
                    )
                )
                scheduleV5DebouncedFlush(deviceId)
            } catch (_: Exception) {
            }
        }
    }

    fun recordSettingChange(key: String, value: String) {
        if (key in SYNCABLE_SETTINGS_KEYS) {
            scope.launch {
                try {
                    val deviceId = getOrCreateDeviceId()
                    val change = SyncChangeEntity(
                        changeId = HybridLogicalClock.randomUuid(),
                        entity = SyncKind.SETTINGS,
                        entityKey = key,
                        op = SyncOp.SET,
                        value = value,
                        changedAt = nextOutboxMillis(),
                        deviceId = deviceId,
                    )
                    syncOutboxRepository.recordPending(change)
                    scheduleV5DebouncedFlush(deviceId)
                } catch (_: Exception) {
                }
            }
        }
    }

    private var debouncedFlushJob: kotlinx.coroutines.Job? = null

    private fun scheduleV5DebouncedFlush(deviceId: String) {
        debouncedFlushJob?.cancel()
        debouncedFlushJob = scope.launch {
            kotlinx.coroutines.delay(200L)
            org.koin.mp.KoinPlatform.getKoin()
                .getOrNull<com.streamify.sync.v5.SyncCoordinator>()
                ?.triggerPlaneASync(deviceId)
        }
    }

    suspend fun getEpisodeState(episodeId: String): LocalEpisodeState? {
        return getLocalEpisodeStates()[episodeId]
    }

    suspend fun getAllEpisodeStates(): Map<String, LocalEpisodeState> {
        return getLocalEpisodeStates()
    }

    /**
     * V4.1 Fleet Telemetry: Periodically reports device hardware, OS, and build telemetry.
     * Fires immediately on cold start, on version upgrade or gitSha change,
     * or when the 1-hour keep-alive floor has elapsed.
     */
    private suspend fun syncDeviceTelemetryInternal(targetUserId: String, deviceId: String) {
        try {
            val currentVersionCode = BuildKonfig.versionCode
            val currentGitSha = BuildKonfig.gitSha
            val nowMs = System.currentTimeMillis()

            val lastVersionCode = dataStoreManager.getString("streamify_telemetry_reported_version_code")
                .firstOrNull()?.toIntOrNull() ?: 0
            val lastGitSha = dataStoreManager.getString("streamify_telemetry_reported_git_sha")
                .firstOrNull() ?: ""
            val lastReportedMs = dataStoreManager.getString("streamify_telemetry_reported_timestamp_ms")
                .firstOrNull()?.toLongOrNull() ?: 0L

            val isUpgradeOrRespin = (currentVersionCode != lastVersionCode && currentVersionCode > 0) ||
                (currentGitSha.isNotBlank() && currentGitSha != lastGitSha)
            val isKeepAliveDue = (nowMs - lastReportedMs) > TELEMETRY_INTERVAL_MS

            if (!isUpgradeOrRespin && !isKeepAliveDue && lastReportedMs > 0L) {
                // Throttled: zero redundant network calls
                return
            }

            val platformInfo = resolvePlatformDeviceInfo()
            val regResult = SupabaseLibrarySync.recordDeviceSession(
                deviceId = deviceId,
                platform = platformInfo.platform,
                appVersion = BuildKonfig.versionName,
                versionCode = currentVersionCode,
                gitSha = currentGitSha,
                buildFlavor = platformInfo.buildFlavor,
                deviceModel = platformInfo.deviceModel,
                osVersion = platformInfo.osVersion,
                architecture = platformInfo.architecture
            ).getOrNull()

            if (regResult != null && regResult.status == "ok") {
                dataStoreManager.putString("streamify_telemetry_reported_version_code", currentVersionCode.toString())
                dataStoreManager.putString("streamify_telemetry_reported_git_sha", currentGitSha)
                dataStoreManager.putString("streamify_telemetry_reported_timestamp_ms", nowMs.toString())
            }
        } catch (_: Exception) {
            // Telemetry reporting must never crash syncAll pipeline
        }
    }
}

/**
 * Selects the most-played non-placeholder track ID across [localEvents] and any non-duplicate
 * [cloudItems], breaking ties by total listened seconds descending.
 */
internal fun selectMostPlayedTrackId(
    localEvents: List<PlaybackEventEntity>,
    cloudItems: List<CloudListeningHistoryItem> = emptyList(),
): String? {
    val seenSyncIds = HashSet<String>(localEvents.size)
    val counts = HashMap<String, Int>()
    val listened = HashMap<String, Long>()

    fun accumulate(videoId: String, sec: Long) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        counts[videoId] = (counts[videoId] ?: 0) + 1
        listened[videoId] = (listened[videoId] ?: 0L) + sec.coerceAtLeast(0L)
    }

    for (event in localEvents) {
        event.syncId?.takeIf { it.isNotBlank() }?.let { seenSyncIds.add(it) }
        accumulate(event.videoId, event.listenedSecond)
    }
    for (item in cloudItems) {
        val cloudEventId = item.clientEventId?.takeIf { it.isNotBlank() } ?: item.id.takeIf { it.isNotBlank() }
        if (cloudEventId != null && cloudEventId in seenSyncIds) continue
        accumulate(item.trackId, item.listenedDurationSec.toLong())
    }

    return counts.keys.maxWithOrNull(
        compareBy<String> { counts[it] ?: 0 }
            .thenBy { listened[it] ?: 0L },
    )
}
