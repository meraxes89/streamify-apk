package com.maxrave.media3.video

import com.maxrave.domain.mediaservice.version.ResolvedVideoManifest
import com.maxrave.domain.mediaservice.version.VideoResolveException
import com.maxrave.domain.mediaservice.version.VideoResolveFailureKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Request parameters passed to a manifest fetcher inside [ClientEscalationChain]. */
data class ManifestFetchRequest(
    val assetId: String,
    val skipClients: Set<String>,
    val ageRestricted: Boolean,
)

/**
 * Deterministic client-refusal rotation policy (BitChord parity):
 * - Tracks per-session `refusedClients` per `assetId` (bounded by [maxRefusedClients] = 3).
 * - `REFUSED_OR_403` records the offending client and rotates to the next client.
 * - `AGE_RESTRICTED` escalates directly to age-restricted extraction.
 * - `TRANSIENT_NETWORK` retries without burning a refused-client slot.
 */
class ClientEscalationChain(
    private val maxRefusedClients: Int = MAX_REFUSED_CLIENTS,
) {
    private val refusedByAsset = HashMap<String, MutableSet<String>>()
    private val ageRestrictedAssets = HashSet<String>()

    fun skipClientsFor(assetId: String): Set<String> = refusedByAsset[assetId]?.toSet().orEmpty()

    fun isAgeRestricted(assetId: String): Boolean = assetId in ageRestrictedAssets

    /** Records a runtime 403/410 refusal for [clientProfile]; returns true if another retry is permitted. */
    fun recordRefusal(
        assetId: String,
        clientProfile: String?,
    ): Boolean {
        val set = refusedByAsset.getOrPut(assetId) { LinkedHashSet() }
        if (!clientProfile.isNullOrBlank()) {
            set.add(clientProfile)
        }
        return set.size < maxRefusedClients
    }

    /** Marks [assetId] as requiring age-restricted escalation on subsequent fetches. */
    fun markAgeRestricted(assetId: String): Boolean = ageRestrictedAssets.add(assetId)

    /** Returns true if the chain can still attempt another extraction after [failure]. */
    fun handleFailure(
        assetId: String,
        failure: VideoResolveException,
    ): Boolean =
        when (failure.kind) {
            VideoResolveFailureKind.REFUSED_OR_403 -> recordRefusal(assetId, failure.clientProfile)
            VideoResolveFailureKind.AGE_RESTRICTED -> markAgeRestricted(assetId)
            VideoResolveFailureKind.TRANSIENT_NETWORK -> false
            VideoResolveFailureKind.NO_VIDEO_STREAM -> false
        }

    fun clear() {
        refusedByAsset.clear()
        ageRestrictedAssets.clear()
    }

    companion object {
        const val MAX_REFUSED_CLIENTS = 3
    }
}

/**
 * Manifest-first single-flight cache for companion video extraction.
 *
 * - Keyed strictly by `assetId` so one InnerTube extraction populates every resolution
 *   tier (144p..2160p) and quality switches incur zero network RPCs.
 * - Uses a 0 ms in-memory Unix-epoch expiry check (`nowEpochSec < expiresAtEpochSec - expiryMarginSec`)
 *   with zero HEAD/403 hot-path probes.
 * - Supports reactive eviction and [ClientEscalationChain] rotation on actual HTTP 403/410 errors.
 */
class SingleFlightVideoResolver(
    parentScope: CoroutineScope,
    private val nowEpochSec: () -> Long,
    private val fetcher: suspend (ManifestFetchRequest) -> ResolvedVideoManifest?,
    private val expiryMarginSec: Long = DEFAULT_EXPIRY_MARGIN_SEC,
    private val escalationChain: ClientEscalationChain = ClientEscalationChain(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val resolverScope =
        CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mutex = Mutex()
    private val entries = HashMap<String, Entry>()

    private sealed interface Entry {
        data class Cached(
            val manifest: ResolvedVideoManifest,
        ) : Entry

        data class InFlight(
            val deferred: CompletableDeferred<Result<ResolvedVideoManifest?>>,
        ) : Entry
    }

    suspend fun resolve(assetId: String): Result<ResolvedVideoManifest?> {
        val deferred =
            mutex.withLock {
                val nowSec = nowEpochSec()
                when (val existing = entries[assetId]) {
                    is Entry.Cached -> {
                        if (nowSec < existing.manifest.expiresAtEpochSec - expiryMarginSec) {
                            return Result.success(existing.manifest)
                        }
                        entries.remove(assetId)
                    }

                    is Entry.InFlight -> {
                        return@withLock existing.deferred
                    }

                    null -> {
                        Unit
                    }
                }
                val created = CompletableDeferred<Result<ResolvedVideoManifest?>>()
                entries[assetId] = Entry.InFlight(created)
                resolverScope.launch {
                    val result = executeWithEscalation(assetId)
                    mutex.withLock {
                        val current = entries[assetId]
                        if (current is Entry.InFlight && current.deferred === created) {
                            val manifest = result.getOrNull()
                            if (manifest != null) {
                                entries[assetId] = Entry.Cached(manifest)
                            } else {
                                entries.remove(assetId)
                            }
                        }
                    }
                    created.complete(result)
                }
                created
            }
        return deferred.await()
    }

    private suspend fun executeWithEscalation(assetId: String): Result<ResolvedVideoManifest?> {
        var attempts = 0
        val maxAttempts = ClientEscalationChain.MAX_REFUSED_CLIENTS + 1
        while (attempts < maxAttempts) {
            attempts++
            val request =
                mutex.withLock {
                    ManifestFetchRequest(
                        assetId = assetId,
                        skipClients = escalationChain.skipClientsFor(assetId),
                        ageRestricted = escalationChain.isAgeRestricted(assetId),
                    )
                }
            try {
                val manifest = fetcher(request)
                if (manifest != null) {
                    return Result.success(manifest)
                }
                if (!request.ageRestricted) {
                    val escalated = mutex.withLock { escalationChain.markAgeRestricted(assetId) }
                    if (escalated) {
                        continue
                    }
                }
                return Result.success(null)
            } catch (e: VideoResolveException) {
                val shouldRetry = mutex.withLock { escalationChain.handleFailure(assetId, e) }
                if (!shouldRetry) {
                    return Result.failure(e)
                }
            } catch (t: Throwable) {
                return Result.failure(t)
            }
        }
        return Result.failure(
            VideoResolveException(
                kind = VideoResolveFailureKind.REFUSED_OR_403,
                message = "Exhausted client escalation attempts for $assetId",
            ),
        )
    }

    /**
     * Evicts the cached manifest for [assetId] and records [failedClientProfile] as refused.
     * Returns true if another client attempt is permitted within [ClientEscalationChain.MAX_REFUSED_CLIENTS].
     */
    suspend fun invalidateAndRotate(
        assetId: String,
        failedClientProfile: String?,
    ): Boolean =
        mutex.withLock {
            if (entries[assetId] is Entry.Cached) {
                entries.remove(assetId)
            }
            escalationChain.recordRefusal(assetId, failedClientProfile)
        }

    suspend fun invalidate(assetId: String) {
        mutex.withLock {
            if (entries[assetId] is Entry.Cached) {
                entries.remove(assetId)
            }
        }
    }

    suspend fun clear() {
        mutex.withLock {
            entries.clear()
            escalationChain.clear()
        }
    }

    companion object {
        /** 2-minute safety margin against YouTube googlevideo `expire=` timestamps. */
        const val DEFAULT_EXPIRY_MARGIN_SEC = 120L
    }
}