package com.streamify.sync.v5.planed

import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.MetadataSanitizer
import com.streamify.supabase.v5.CatalogContributeTrackDto
import com.streamify.supabase.v5.CatalogTrackDto
import com.streamify.supabase.v5.PlaneDCatalogClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.supabase.v5.TrackHintInputDto
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlin.math.max

data class LocalSongCatalogRecord(
    val id: String,
    val title: String,
    val artistName: String,
    val albumName: String? = null,
    val durationSec: Int = 0,
    val thumbUrl: String? = null,
    val catalogAuthority: Int = 0,
    val catalogVersion: Int = 1,
    val enrichmentStatus: String = "pending",
    val hydratedAtMs: Long = 0L,
)

interface SongCatalogStore {
    suspend fun getById(id: String): LocalSongCatalogRecord?
    suspend fun upsertMonotonic(record: LocalSongCatalogRecord)
    suspend fun upsertBatchMonotonic(records: List<LocalSongCatalogRecord>) {
        records.forEach { upsertMonotonic(it) }
    }
    suspend fun findIncompleteTracks(limit: Int): List<LocalSongCatalogRecord>
}

class InMemorySongCatalogStore : SongCatalogStore {
    private val mutex = Mutex()
    private val map = linkedMapOf<String, LocalSongCatalogRecord>()

    override suspend fun getById(id: String): LocalSongCatalogRecord? =
        mutex.withLock { map[id] }

    override suspend fun upsertMonotonic(record: LocalSongCatalogRecord) {
        mutex.withLock { map[record.id] = record }
    }

    override suspend fun findIncompleteTracks(limit: Int): List<LocalSongCatalogRecord> =
        mutex.withLock {
            map.values
                .filter {
                    (it.durationSec <= 0 || it.catalogAuthority < 50) &&
                        it.enrichmentStatus !in setOf("unavailable", "dead_letter")
                }
                .take(limit)
        }
}

/**
 * Echo-free Plane D catalog hydration & hint coordinator.
 * Writes exclusively to [SongCatalogStore] and never touches `sync_outbox_v5`.
 */
class CatalogHydrationCoordinator(
    private val store: SongCatalogStore,
    private val client: PlaneDCatalogClient,
    private val fallbackResolver: ClientMetadataFallbackResolver? = null,
    private val nowMs: () -> Long,
) {
    private val hydrationMutex = Mutex()
    private val hintBuffer = linkedMapOf<String, TrackHintInputDto>()
    private val missingTrackIds = linkedSetOf<String>()
    private var lastRepairAtMs: Long = Long.MIN_VALUE

    suspend fun applySidecarCatalogJson(catalogJson: JsonObject): Int {
        val parsed = RoomBackedSongCatalogStore.parseCatalogSidecar(catalogJson)
        if (parsed.isEmpty()) return 0
        return applyServerCatalog(parsed)
    }

    fun enqueueMissingId(trackId: String) {
        val clean = trackId.trim()
        if (clean.isNotEmpty() && !clean.startsWith("trk_")) {
            missingTrackIds.add(clean)
        }
    }

    suspend fun repairPendingAndSweep(
        songRepository: SongRepository? = null,
        force: Boolean = false,
    ): Int = hydrationMutex.withLock {
        val now = nowMs()
        if (!force && lastRepairAtMs != Long.MIN_VALUE && (now - lastRepairAtMs) < REPAIR_THROTTLE_MS && missingTrackIds.isEmpty()) {
            return@withLock 0
        }
        val targetIds = linkedSetOf<String>()
        targetIds.addAll(missingTrackIds)
        if (songRepository != null) {
            val localSongs = songRepository.getAllSongs(MAX_SWEEP_SONGS).firstOrNull().orEmpty()
            for (song in localSongs) {
                if (song.videoId.isNotBlank() && !song.videoId.startsWith("trk_") &&
                    (
                        isPlaceholder(song.title) ||
                            MetadataSanitizer.isPlaceholderArtist(song.artistName?.firstOrNull()) ||
                            song.thumbnails.isNullOrBlank() ||
                            song.durationSeconds <= 0
                        )
                ) {
                    targetIds.add(song.videoId)
                }
            }
        }
        if (targetIds.isEmpty()) {
            return@withLock repairMissingTracksLocked(force = force)
        }

        var totalApplied = 0
        val residualMissing = linkedSetOf<String>()
        for (chunk in targetIds.chunked(MAX_BATCH_IDS)) {
            when (val res = client.getTracksBatch(chunk, enqueueMissing = true)) {
                is RpcResult.Ok -> {
                    totalApplied += applyServerCatalogLocked(res.data.tracks)
                    residualMissing.addAll(res.data.missingIds)
                    missingTrackIds.removeAll(chunk.toSet())
                }
                else -> continue
            }
        }
        if (residualMissing.isNotEmpty() && fallbackResolver != null) {
            val burst = fallbackResolver.resolveMissingTracks(residualMissing.toList())
            totalApplied += burst.succeeded
            if (burst.contributions.isNotEmpty()) {
                contributeResolvedTracks(burst.contributions)
            }
        }
        lastRepairAtMs = now
        totalApplied
    }

    /**
     * Immediately hydrates [trackIds] that are missing or stuck at `"Synced Track"` in Room,
     * first checking Plane D `getTracksBatch`, then draining any residual IDs directly via
     * [ClientMetadataFallbackResolver] (YTM oEmbed / JioSaavn) in paced batches.
     */
    suspend fun hydratePlaylistTracks(
        trackIds: List<String>,
        songRepository: SongRepository? = null,
    ): Int = hydrationMutex.withLock {
        val candidates = trackIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("trk_") }
            .distinct()
            .toList()
        if (candidates.isEmpty()) return@withLock 0

        val needsHydration = if (songRepository != null) {
            val missingOrPlaceholder = linkedSetOf<String>()
            for (chunk in candidates.chunked(500)) {
                val existingById = songRepository.getSongsByListVideoId(chunk)
                    .firstOrNull()
                    .orEmpty()
                    .associateBy { it.videoId }
                for (id in chunk) {
                    val song = existingById[id]
                    if (song == null ||
                        isPlaceholder(song.title) ||
                        MetadataSanitizer.isPlaceholderArtist(song.artistName?.firstOrNull()) ||
                        song.thumbnails.isNullOrBlank()
                    ) {
                        missingOrPlaceholder.add(id)
                    }
                }
            }
            missingOrPlaceholder.toList()
        } else {
            candidates
        }
        if (needsHydration.isEmpty()) return@withLock 0

        var totalApplied = 0
        val residualMissing = linkedSetOf<String>()
        for (chunk in needsHydration.chunked(MAX_BATCH_IDS)) {
            when (val res = client.getTracksBatch(chunk, enqueueMissing = false)) {
                is RpcResult.Ok -> {
                    totalApplied += applyServerCatalogLocked(res.data.tracks)
                    residualMissing.addAll(res.data.missingIds)
                    missingTrackIds.removeAll(chunk.toSet())
                }
                else -> residualMissing.addAll(chunk)
            }
        }

        val resolver = fallbackResolver ?: return@withLock totalApplied
        for (batch in residualMissing.chunked(ClientMetadataFallbackResolver.DEFAULT_MAX_BURST)) {
            val burst = resolver.resolveMissingTracks(batch, maxBurst = batch.size)
            totalApplied += burst.succeeded
            if (burst.contributions.isNotEmpty()) {
                contributeResolvedTracks(burst.contributions)
            }
            if (burst.rateLimited) break
        }
        totalApplied
    }

    suspend fun contributeResolvedTracks(tracks: List<CatalogContributeTrackDto>): Int {
        if (tracks.isEmpty()) return 0
        var accepted = 0
        for (chunk in tracks.chunked(50)) {
            when (val res = client.contributeCatalog(chunk)) {
                is RpcResult.Ok -> accepted += res.data.accepted
                else -> break
            }
        }
        return accepted
    }

    suspend fun applyServerCatalog(tracks: Map<String, CatalogTrackDto>): Int =
        hydrationMutex.withLock { applyServerCatalogLocked(tracks) }

    private suspend fun applyServerCatalogLocked(tracks: Map<String, CatalogTrackDto>): Int {
        var applied = 0
        val now = nowMs()
        val batchRecords = mutableListOf<LocalSongCatalogRecord>()
        for ((_, incoming) in tracks) {
            val cleanTitle = MetadataSanitizer.cleanTitleOrNull(incoming.title) ?: continue
            val cleanArtist = MetadataSanitizer.cleanArtistOrNull(incoming.artistName) ?: "Unknown Artist"
            val existing = store.getById(incoming.id)
            if (existing == null) {
                batchRecords.add(
                    LocalSongCatalogRecord(
                        id = incoming.id,
                        title = cleanTitle,
                        artistName = cleanArtist,
                        albumName = incoming.albumName,
                        durationSec = incoming.durationSec ?: 0,
                        thumbUrl = incoming.thumbUrl,
                        catalogAuthority = incoming.metadataAuthority,
                        catalogVersion = incoming.catalogVersion,
                        enrichmentStatus = incoming.enrichmentStatus,
                        hydratedAtMs = now,
                    )
                )
                applied++
                continue
            }

            val inAuth = incoming.metadataAuthority
            val localAuth = existing.catalogAuthority
            val mergedTitle = if (inAuth > localAuth || isPlaceholder(existing.title)) {
                cleanTitle
            } else {
                existing.title
            }
            val mergedArtist = if (inAuth > localAuth || isPlaceholder(existing.artistName)) {
                cleanArtist
            } else {
                existing.artistName
            }
            val mergedAlbum = if (inAuth > localAuth || existing.albumName.isNullOrBlank()) {
                incoming.albumName ?: existing.albumName
            } else {
                existing.albumName
            }
            val inDur = incoming.durationSec ?: 0
            val mergedDuration = if (inDur > 0 && (inAuth >= localAuth || existing.durationSec <= 0)) {
                inDur
            } else {
                existing.durationSec
            }
            val mergedThumb = if (!incoming.thumbUrl.isNullOrBlank() && (inAuth >= localAuth || existing.thumbUrl.isNullOrBlank())) {
                incoming.thumbUrl
            } else {
                existing.thumbUrl
            }

            batchRecords.add(
                existing.copy(
                    title = mergedTitle,
                    artistName = mergedArtist,
                    albumName = mergedAlbum,
                    durationSec = mergedDuration,
                    thumbUrl = mergedThumb,
                    catalogAuthority = max(localAuth, inAuth),
                    catalogVersion = if (inAuth >= localAuth) incoming.catalogVersion else existing.catalogVersion,
                    enrichmentStatus = if (inAuth >= localAuth) incoming.enrichmentStatus else existing.enrichmentStatus,
                    hydratedAtMs = now,
                )
            )
            applied++
        }
        if (batchRecords.isNotEmpty()) {
            store.upsertBatchMonotonic(batchRecords)
        }
        if (applied > 0) {
            val frozenStore = runCatching {
                org.koin.mp.KoinPlatform.getKoin().getOrNull<com.streamify.telemetry.FrozenCatalogStore>()
            }.getOrNull()
            if (frozenStore != null) {
                for ((_, incoming) in tracks) {
                    val cleanTitle = MetadataSanitizer.cleanTitleOrNull(incoming.title) ?: continue
                    val artists = MetadataSanitizer.cleanArtistOrNull(incoming.artistName)
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                    runCatching {
                        frozenStore.upsertMonotonic(
                            com.streamify.telemetry.FrozenTrackSnapshot(
                                videoId = incoming.id,
                                metaTier = if (incoming.metadataAuthority >= 50) 2 else 1,
                                title = cleanTitle,
                                artistNames = artists,
                                albumTitle = incoming.albumName,
                                thumbUrl = incoming.thumbUrl,
                                durationSec = incoming.durationSec ?: 0,
                                frozenAtUtcMs = now,
                            ),
                        )
                    }
                }
            }
            runCatching {
                org.koin.mp.KoinPlatform
                    .getKoin()
                    .getOrNull<com.streamify.analytics.AnalyticsInvalidationBus>()
                    ?.notifyChanged(com.streamify.analytics.AnalyticsInvalidationReason.CATALOG_HYDRATED)
            }
        }
        return applied
    }

    suspend fun repairMissingTracks(force: Boolean = false): Int =
        hydrationMutex.withLock { repairMissingTracksLocked(force) }

    private suspend fun repairMissingTracksLocked(force: Boolean = false): Int {
        val now = nowMs()
        if (!force && lastRepairAtMs != Long.MIN_VALUE && (now - lastRepairAtMs) < REPAIR_THROTTLE_MS) {
            return 0
        }
        val incomplete = store.findIncompleteTracks(MAX_BATCH_IDS)
        if (incomplete.isEmpty()) {
            lastRepairAtMs = now
            return 0
        }
        val ids = incomplete.map { it.id }
        val knownVersions = incomplete.associate { it.id to it.catalogVersion }

        return when (val res = client.getTracksBatch(ids, knownVersions, enqueueMissing = true)) {
            is RpcResult.Ok -> {
                lastRepairAtMs = now
                applyServerCatalogLocked(res.data.tracks)
            }
            else -> 0
        }
    }

    suspend fun enqueueHintIfNeeded(hint: TrackHintInputDto) = hydrationMutex.withLock {
        val existing = store.getById(hint.trackId)
        if (existing != null && existing.catalogAuthority >= 50) {
            return@withLock
        }
        hintBuffer[hint.trackId] = hint
    }

    suspend fun flushHints(): Int = hydrationMutex.withLock {
        if (hintBuffer.isEmpty()) return@withLock 0
        val batch = hintBuffer.values.take(MAX_HINT_BATCH)
        when (val res = client.ingestTrackHints(batch)) {
            is RpcResult.Ok -> {
                for (h in batch) hintBuffer.remove(h.trackId)
                res.data.accepted
            }
            else -> 0
        }
    }

    fun pendingHintCount(): Int = hintBuffer.size

    companion object {
        const val REPAIR_THROTTLE_MS: Long = 30L * 60L * 1000L
        const val MAX_BATCH_IDS: Int = 200
        const val MAX_HINT_BATCH: Int = 100
        const val MAX_SWEEP_SONGS: Int = 500

        fun isPlaceholder(value: String?): Boolean =
            MetadataSanitizer.isPlaceholderTitle(value) || MetadataSanitizer.isPlaceholderArtist(value)
    }
}
