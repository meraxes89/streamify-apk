/**
 * Two-lane bundle delivery: Cloudflare edge primary with server-rs origin fallback, Ed25519
 * verification, blob persistence and hot-cache repopulation.
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiStoragePort
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Delivery source for one screen: [primaryUrl] (edge CDN), optional [fallbackUrl] (origin).
 */
data class SduiBundleSource(
    val screenId: String,
    val primaryUrl: String,
    val fallbackUrl: String? = null,
)

/**
 * Result of one bundle fetch. [Fresh] carries the verified envelope, decoded document and the
 * new ETag; [NotModified] means the ETag matched (hot cache freshness refreshed);
 * [Failed] carries a human-readable reason and whether the fallback lane was used.
 */
sealed interface SduiBundleFetchOutcome {
    data class Fresh(
        val envelope: SignedEnvelope,
        val document: SduiScreenDocument,
        val etag: String?,
    ) : SduiBundleFetchOutcome

    object NotModified : SduiBundleFetchOutcome

    data class Failed(val reason: String, val usedFallback: Boolean) : SduiBundleFetchOutcome
}

/**
 * Envelope + fetch metadata extracted from a persisted bundle blob; shared by
 * [SduiBundleStore.cachedDocument] and the preloader's cold-boot fast path.
 */
internal data class SduiBundleBlob(
    val envelope: SignedEnvelope,
    val fetchedAtMs: Long,
    val etag: String?,
)

/**
 * Bundle store: fetch (two-lane, ETag revalidation), verify, decode, persist and hot-cache.
 *
 * Blob layout under key `"sdui.bundle.<screenId>"`:
 * `{"envelope": <envelope JSON>, "etag": <string|null>, "fetchedAtMs": <long>}`.
 *
 * Cold-boot design: [cachedDocument] is decode-only — it trusts the stored envelope's internal
 * consistency and requires only `document.screenId == screenId` as a cheap sanity check. The
 * SHA-256 fast-path integrity check happens in [SduiPreloader] through
 * [SduiEnvelopeVerifier.verifyFastIntegrity]; full Ed25519 re-verification happens on every
 * network fetch in [fetch].
 */
class SduiBundleStore(
    private val network: SduiNetworkPort,
    private val verifier: SduiEnvelopeVerifier,
    private val hotCache: HotBundleMemoryCache,
    private val storage: SduiStoragePort,
    private val clock: SduiClockPort,
) {

    /**
     * Fetches [source]: the primary lane is retried on the fallback lane for transport errors,
     * status 0 and status >= 500 (recording [SduiBundleFetchOutcome.Failed.usedFallback]).
     * Status 304 refreshes the hot cache's `fetchedAtMs` (and ETag when the response carries
     * one). Status 200 decodes and verifies the envelope, decodes the document, persists the
     * blob, hot-caches the entry and returns [SduiBundleFetchOutcome.Fresh]. Other statuses and
     * decode/verification failures return [SduiBundleFetchOutcome.Failed].
     */
    suspend fun fetch(source: SduiBundleSource, etag: String? = null): SduiBundleFetchOutcome {
        var usedFallback = false
        var lane = callLane(source.primaryUrl, etag)
        if (shouldRetryOnFallback(lane)) {
            val fallbackUrl = source.fallbackUrl
            if (fallbackUrl != null) {
                usedFallback = true
                // Deterministic jittered backoff to avoid thundering-herd failover onto static origin
                val jitterMs = (clock.nowMs() and 0xFFL) + 150L
                kotlinx.coroutines.delay(jitterMs)
                lane = callLane(fallbackUrl, etag)
            }
        }
        val response = when (val settled = lane) {
            is LaneCall.Ok -> settled.result
            is LaneCall.Threw ->
                return SduiBundleFetchOutcome.Failed(settled.message, usedFallback)
        }
        return when (response.status) {
            304 -> {
                refreshNotModified(source.screenId, response.etag)
                SduiBundleFetchOutcome.NotModified
            }

            200 -> deliverFresh(source, response, usedFallback)

            else ->
                SduiBundleFetchOutcome.Failed(
                    "HTTP ${response.status} from ${laneName(usedFallback)} lane",
                    usedFallback,
                )
        }
    }

    /** Returns the persisted ETag for [screenId], if any. */
    suspend fun cachedEtag(screenId: String): String? {
        hotCache.get(screenId)?.etag?.let { return it }
        val raw = storage.readBlob(blobKey(screenId)) ?: return null
        return parseBundleBlob(raw)?.etag
    }

    /**
     * Returns the cached document for [screenId]: hot cache first, otherwise the persisted
     * blob (decode-only, see the class KDoc). Repopulates the hot cache on a blob hit. Returns
     * null when nothing is cached or the blob is corrupt.
     */
    suspend fun cachedDocument(screenId: String): Pair<SduiScreenDocument, SduiCacheEntry>? {
        hotCache.get(screenId)?.let { return it.document to it }
        val raw = storage.readBlob(blobKey(screenId)) ?: return null
        val blob = parseBundleBlob(raw) ?: return null
        val document = try {
            SduiContractJson.decodeScreen(blob.envelope.payload)
        } catch (e: Exception) {
            return null
        }
        if (document.screenId != screenId) return null
        val entry = SduiCacheEntry(
            document = document,
            revision = document.revision,
            fetchedAtMs = blob.fetchedAtMs,
            etag = blob.etag,
        )
        hotCache.put(screenId, entry)
        return document to entry
    }

    /**
     * All cached bundles as `(screenId, entry)` pairs in hot-cache LRU order (least recently
     * used first); the enumerable surface consumed by the diagnostics collector.
     */
    suspend fun cachedDocuments(): List<Pair<String, SduiCacheEntry>> = hotCache.entries()

    // ------------------------------------------------------------------ private helpers

    /** One lane outcome: a response, or a transport failure message. */
    private sealed interface LaneCall {
        data class Ok(val result: SduiFetchResult) : LaneCall
        data class Threw(val message: String) : LaneCall
    }

    private suspend fun callLane(url: String, etag: String?): LaneCall = try {
        LaneCall.Ok(network.fetch(url, etag))
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        LaneCall.Threw("transport error on $url: ${t.message ?: "exception"}")
    }

    private suspend fun refreshNotModified(screenId: String, responseEtag: String?) {
        val now = clock.nowMs()
        val cached = hotCache.get(screenId)
        val raw = storage.readBlob(blobKey(screenId))
        val blob = raw?.let { parseBundleBlob(it) }
        val effectiveEtag = responseEtag ?: cached?.etag ?: blob?.etag
        if (blob != null) {
            val updatedBlob = buildJsonObject {
                put("envelope", SduiContractJson.json.encodeToJsonElement(SignedEnvelope.serializer(), blob.envelope))
                put("etag", effectiveEtag)
                put("fetchedAtMs", now)
            }
            storage.writeBlob(blobKey(screenId), encodeElement(updatedBlob))
        }
        if (cached != null) {
            hotCache.put(screenId, cached.copy(fetchedAtMs = now, etag = effectiveEtag))
        } else if (blob != null) {
            val doc = try {
                SduiContractJson.decodeScreen(blob.envelope.payload)
            } catch (e: Exception) {
                null
            }
            if (doc != null && doc.screenId == screenId) {
                hotCache.put(
                    screenId,
                    SduiCacheEntry(document = doc, revision = doc.revision, fetchedAtMs = now, etag = effectiveEtag),
                )
            }
        }
    }

    /** Fallback lane is used only for transport errors, status 0 and status >= 500. */
    private fun shouldRetryOnFallback(lane: LaneCall): Boolean = when (lane) {
        is LaneCall.Threw -> true
        is LaneCall.Ok -> {
            val status = lane.result.status
            status == 0 || status >= 500
        }
    }

    private suspend fun deliverFresh(
        source: SduiBundleSource,
        response: SduiFetchResult,
        usedFallback: Boolean,
    ): SduiBundleFetchOutcome {
        val body = response.body
            ?: return SduiBundleFetchOutcome.Failed("empty body from ${laneName(usedFallback)} lane", usedFallback)
        val envelope = try {
            SduiContractJson.decodeEnvelope(body.decodeToString())
        } catch (e: Exception) {
            return SduiBundleFetchOutcome.Failed("envelope decode failed: ${e.message ?: "malformed"}", usedFallback)
        }
        val minRevision = hotCache.get(source.screenId)?.revision
            ?: storage.readBlob(blobKey(source.screenId))?.let { parseBundleBlob(it) }?.let { blob ->
                blob.envelope.revision.takeIf { it > 0 }
                    ?: runCatching { SduiContractJson.decodeScreen(blob.envelope.payload).revision }.getOrDefault(0)
            } ?: 0
        when (
            val verdict = verifier.verify(
                envelope = envelope,
                expectedScreenId = source.screenId,
                minRevision = minRevision,
                mode = VerifyMode.NETWORK_INGEST,
            )
        ) {
            is SduiEnvelopeVerifyResult.Invalid ->
                return SduiBundleFetchOutcome.Failed(
                    "envelope rejected: ${verdict.reason}${verdict.detail?.let { " ($it)" } ?: ""}",
                    usedFallback,
                )
            is SduiEnvelopeVerifyResult.Valid -> Unit
        }
        val document = try {
            SduiContractJson.decodeScreen(envelope.payload)
        } catch (e: Exception) {
            return SduiBundleFetchOutcome.Failed("document decode failed: ${e.message ?: "malformed"}", usedFallback)
        }
        if (document.screenId != source.screenId) {
            return SduiBundleFetchOutcome.Failed(
                "screenId mismatch: expected '${source.screenId}', got '${document.screenId}'",
                usedFallback,
            )
        }
        if (minRevision > 0 && document.revision < minRevision) {
            return SduiBundleFetchOutcome.Failed(
                "envelope rejected: ROLLBACK_REJECTED (document revision ${document.revision} < $minRevision)",
                usedFallback,
            )
        }
        val fetchedAtMs = clock.nowMs()
        val blob = buildJsonObject {
            put("envelope", SduiContractJson.json.encodeToJsonElement(SignedEnvelope.serializer(), envelope))
            put("etag", response.etag)
            put("fetchedAtMs", fetchedAtMs)
        }
        storage.writeBlob(blobKey(source.screenId), encodeElement(blob))
        hotCache.put(
            source.screenId,
            SduiCacheEntry(document = document, revision = document.revision, fetchedAtMs = fetchedAtMs, etag = response.etag),
        )
        return SduiBundleFetchOutcome.Fresh(envelope, document, response.etag)
    }

    private fun laneName(usedFallback: Boolean): String = if (usedFallback) "fallback" else "primary"

    private fun blobKey(screenId: String): String = "sdui.bundle.$screenId"

    private fun encodeElement(element: JsonElement): String =
        SduiContractJson.json.encodeToString(JsonElement.serializer(), element)

    private companion object {
        const val BLOB_PREFIX: String = "sdui.bundle."
    }
}

/**
 * Parses a persisted bundle blob (`"sdui.bundle.<screenId>"`) into its envelope and fetch
 * metadata; null when the blob is absent or corrupt. Internal: shared with [SduiPreloader].
 */
internal fun parseBundleBlob(raw: String): SduiBundleBlob? = try {
    val root = SduiContractJson.json.parseToJsonElement(raw) as? JsonObject ?: return null
    val envelopeElement = root["envelope"] ?: return null
    val envelope = SduiContractJson.json.decodeFromJsonElement(SignedEnvelope.serializer(), envelopeElement)
    val fetchedAtMs = (root["fetchedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
    val etag = (root["etag"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    SduiBundleBlob(envelope = envelope, fetchedAtMs = fetchedAtMs, etag = etag)
} catch (e: Exception) {
    null
}
