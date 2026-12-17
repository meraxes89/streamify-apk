package com.streamify.brain.adapter

import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TasteCore
import com.streamify.brain.candidate.DiscoveryRingBufferSnapshot
import com.streamify.brain.capsule.TasteCapsuleDistiller
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.brain.spi.PersistedTasteState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import kotlin.concurrent.Volatile

/**
 * Port implemented by B5 (`PlaneHBlendClient`) to upload canonical `TasteCapsuleV1` JSON
 * (GZIP-compressed at the transport layer) and update `public.user_taste_heads`.
 */
fun interface TasteCapsuleUploadPort {
    suspend fun uploadCapsule(
        capsuleRev: Long,
        sha256Hex: String,
        canonicalJsonUtf8: ByteArray,
    ): Result<Unit>
}

/**
 * Dual-mode coordinator for exporting [TasteCapsuleV1] without spamming Supabase Storage:
 * - Passive background sync: max 1x per 12h when `cursor` delta >= 8 or vetoes changed.
 * - Eager pre-Blend sync (`ensureFreshCapsuleForBlend`): runs pre-invite / pre-join when missing
 *   or `cursor` delta >= 3, bootstrapping via [RoomBrainBootstrapMiner] if `cursor == 0`.
 */
class CapsuleExportCoordinator(
    private val tasteCore: TasteCore,
    private val metadataPort: CapsuleMetadataPort,
    private val clock: BrainClock,
    private val ringBufferProvider: suspend () -> DiscoveryRingBufferSnapshot = { DiscoveryRingBufferSnapshot() },
    private val persistedStateProvider: suspend () -> PersistedTasteState? = { null },
    private val bootstrapIfEmpty: suspend () -> Unit = {},
    private val uploadPort: TasteCapsuleUploadPort? = null,
    private val syncScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val mutex = Mutex()
    private val canonicalJson =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

    @Volatile
    private var lastUploadedAtMs: Long = 0L

    @Volatile
    private var lastUploadedCursor: Long = 0L

    @Volatile
    private var lastUploadedSha256: String? = null

    @Volatile
    private var lastVetoHash: Int = 0

    @Volatile
    private var lastDistilledCapsule: TasteCapsuleV1? = null

    @Volatile
    private var activeSync: Deferred<Result<Boolean>>? = null

    private fun computeVetoHash(snapshot: com.streamify.brain.api.TasteSnapshot): Int =
        snapshot.vetoedTracks.hashCode() * 31 + snapshot.vetoedArtists.hashCode()

    private fun isEagerFreshSnapshot(): Boolean {
        val sha = lastUploadedSha256 ?: return false
        if (sha.isEmpty()) return false
        val snapshot = tasteCore.snapshot.value
        val vetoHash = computeVetoHash(snapshot)
        val cursorDelta = snapshot.cursor - lastUploadedCursor
        return cursorDelta < EAGER_CURSOR_DELTA && vetoHash == lastVetoHash
    }

    suspend fun maybeUploadPassive(): Result<Boolean> =
        mutex.withLock {
            val now = clock.nowEpochMs()
            if (lastUploadedAtMs > 0L && (now - lastUploadedAtMs) < PASSIVE_COOLDOWN_MS) {
                return Result.success(false)
            }
            val snapshot = tasteCore.snapshot.value
            val vetoHash = computeVetoHash(snapshot)
            val vetoesChanged = lastUploadedSha256 != null && vetoHash != lastVetoHash
            val cursorDelta = snapshot.cursor - lastUploadedCursor
            if (lastUploadedSha256 != null && cursorDelta < PASSIVE_CURSOR_DELTA && !vetoesChanged) {
                return Result.success(false)
            }
            exportAndUploadLocked(now, vetoHash)
        }

    /**
     * Coalesced single-flight capsule export + upload running in [syncScope] so callers
     * (e.g. invite link minting) are not blocked and UI sheet dismissal does not cancel upload.
     */
    fun triggerCapsuleSyncAsync(forceFresh: Boolean = false): Deferred<Result<Boolean>> {
        if (!forceFresh && isEagerFreshSnapshot()) {
            return CompletableDeferred(Result.success(false))
        }
        val existing = activeSync
        if (!forceFresh && existing != null && existing.isActive) {
            return existing
        }
        val deferred =
            syncScope.async {
                mutex.withLock {
                    if (tasteCore.snapshot.value.cursor == 0L) {
                        bootstrapIfEmpty()
                    }
                    if (!forceFresh && isEagerFreshSnapshot()) {
                        return@withLock Result.success(false)
                    }
                    val snapshot = tasteCore.snapshot.value
                    val vetoHash = computeVetoHash(snapshot)
                    exportAndUploadLocked(clock.nowEpochMs(), vetoHash)
                }
            }
        activeSync = deferred
        deferred.invokeOnCompletion {
            if (activeSync === deferred) {
                activeSync = null
            }
        }
        return deferred
    }

    suspend fun ensureFreshCapsuleForBlend(): Result<Boolean> = triggerCapsuleSyncAsync().await()

    private suspend fun exportAndUploadLocked(
        nowEpochMs: Long,
        vetoHash: Int,
    ): Result<Boolean> =
        withContext(Dispatchers.Default) {
            val port = uploadPort ?: return@withContext Result.success(false)
            val snapshot = tasteCore.snapshot.value
            val capsule =
                TasteCapsuleDistiller.distill(
                    snapshot = snapshot,
                    ringBuffer = ringBufferProvider(),
                    metadataPort = metadataPort,
                    nowEpochMs = nowEpochMs,
                    persistedState = persistedStateProvider(),
                )
            lastDistilledCapsule = capsule
            val jsonString = canonicalJson.encodeToString(TasteCapsuleV1.serializer(), capsule)
            val sha256Hex = jsonString.encodeUtf8().sha256().hex()
            if (sha256Hex == lastUploadedSha256) {
                lastUploadedAtMs = nowEpochMs
                lastUploadedCursor = snapshot.cursor
                lastVetoHash = vetoHash
                return@withContext Result.success(false)
            }
            val uploadResult =
                port.uploadCapsule(
                    capsuleRev = snapshot.cursor,
                    sha256Hex = sha256Hex,
                    canonicalJsonUtf8 = jsonString.encodeToByteArray(),
                )
            uploadResult.map {
                lastUploadedAtMs = nowEpochMs
                lastUploadedCursor = snapshot.cursor
                lastUploadedSha256 = sha256Hex
                lastVetoHash = vetoHash
                true
            }
        }

    suspend fun getOrDistillLocalCapsule(): TasteCapsuleV1 =
        mutex.withLock {
            val snapshot = tasteCore.snapshot.value
            val cached = lastDistilledCapsule
            if (cached != null && cached.sourceCursor == snapshot.cursor) {
                return@withLock cached
            }
            withContext(Dispatchers.Default) {
                val distilled =
                    TasteCapsuleDistiller.distill(
                        snapshot = snapshot,
                        ringBuffer = ringBufferProvider(),
                        metadataPort = metadataPort,
                        nowEpochMs = clock.nowEpochMs(),
                        persistedState = persistedStateProvider(),
                    )
                lastDistilledCapsule = distilled
                distilled
            }
        }

    companion object {
        const val PASSIVE_COOLDOWN_MS = 12L * 60L * 60L * 1000L
        const val PASSIVE_CURSOR_DELTA = 8L
        const val EAGER_CURSOR_DELTA = 3L
    }
}