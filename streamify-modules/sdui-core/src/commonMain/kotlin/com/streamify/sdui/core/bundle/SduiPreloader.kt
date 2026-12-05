/**
 * Cold-boot cache warm-up plus background refresh, wiring storage, bundle store, hot cache,
 * verifier and telemetry together (the app constructs this once and drives it from its
 * startup path / background scope).
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiTelemetryPort

/**
 * Preload priority tier for a registered SDUI screen.
 */
enum class SduiPreloadTier {
    /** Cold-booted and warm-refreshed on app launch ("home" only). */
    BOOT_CRITICAL,

    /** Warm-refreshed after an idle delay post-first-frame. */
    IDLE_PREFETCH,

    /** Loaded from cache on first visit and refreshed on demand. */
    ON_DEMAND_CACHED,
}

/**
 * Outcome stats of one preload pass.
 */
data class SduiPreloadStats(
    val warmed: List<String>,
    val skipped: List<String>,
    val durationMs: Long,
)

/**
 * Preloader with two passes:
 * - [coldBoot]: for each source, reads the `"sdui.bundle.<screenId>"` blob, runs the SHA-256
 *   fast path through [SduiEnvelopeVerifier.verifyFastIntegrity] (no Ed25519 — the bundle was
 *   fully verified when it was first fetched), decodes the document, sanity-checks the
 *   screenId and warms the hot cache. Failures are skipped with a VALIDATION_FAILED/WARN
 *   diagnostic; successes emit PRELOADER_WARMED/INFO. Missing blobs are skipped silently
 *   (first run on a device has nothing to warm).
 * - [warmRefresh]: network refresh through [SduiBundleStore.fetch] with the given ETags;
 *   failures emit FETCH_FAILED. Called in the background by the app.
 */
class SduiPreloader(
    private val storage: SduiStoragePort,
    private val bundleStore: SduiBundleStore,
    private val hotCache: HotBundleMemoryCache,
    private val verifier: SduiEnvelopeVerifier,
    private val clock: SduiClockPort,
    private val telemetry: SduiTelemetryPort,
) {

    /**
     * Warms the hot cache from persisted blobs; no network access.
     */
    suspend fun coldBoot(sources: List<SduiBundleSource>): SduiPreloadStats {
        val startMs = clock.nowMs()
        val warmed = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (source in sources) {
            val raw = storage.readBlob(blobKey(source.screenId))
            if (raw == null) {
                skipped.add(source.screenId)
                continue
            }
            val blob = parseBundleBlob(raw)
            if (blob == null) {
                skipCold(source.screenId, skipped, "malformed bundle blob")
                continue
            }
            when (
                val verdict = verifier.verify(
                    envelope = blob.envelope,
                    expectedScreenId = source.screenId,
                    mode = VerifyMode.LOCAL_CACHE_BOOT,
                )
            ) {
                is SduiEnvelopeVerifyResult.Invalid -> {
                    val reasonText = if (verdict.reason == SduiEnvelopeVerifyResult.Reason.SHA_MISMATCH) {
                        "payload hash mismatch"
                    } else {
                        "cold-boot verify failed: ${verdict.reason}"
                    }
                    skipCold(source.screenId, skipped, reasonText)
                    continue
                }
                is SduiEnvelopeVerifyResult.Valid -> Unit
            }
            val document = try {
                SduiContractJson.decodeScreen(blob.envelope.payload)
            } catch (e: Exception) {
                skipCold(source.screenId, skipped, "document decode failed: ${e.message ?: "malformed"}")
                continue
            }
            if (document.screenId != source.screenId) {
                skipCold(source.screenId, skipped, "screenId mismatch")
                continue
            }
            hotCache.put(
                source.screenId,
                SduiCacheEntry(
                    document = document,
                    revision = document.revision,
                    fetchedAtMs = blob.fetchedAtMs,
                    etag = blob.etag,
                ),
            )
            warmed.add(source.screenId)
            telemetry.emit(
                SduiDiagnosticEvent(
                    type = SduiDiagnosticEventType.PRELOADER_WARMED,
                    severity = SduiDiagnosticSeverity.INFO,
                    screenId = source.screenId,
                    message = "Bundle warmed from cold cache",
                    details = mapOf("screenId" to source.screenId),
                ),
            )
        }
        return SduiPreloadStats(warmed, skipped, clock.nowMs() - startMs)
    }

    /**
     * Background network refresh: fetches each [source] (ETag revalidation via [etags]);
     * [SduiBundleFetchOutcome.Fresh] and [SduiBundleFetchOutcome.NotModified] count as warmed,
     * failures are skipped with a FETCH_FAILED diagnostic.
     */
    suspend fun warmRefresh(
        sources: List<SduiBundleSource>,
        etags: Map<String, String?> = emptyMap(),
    ): SduiPreloadStats {
        val startMs = clock.nowMs()
        val warmed = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (source in sources) {
            when (val outcome = bundleStore.fetch(source, etags[source.screenId])) {
                is SduiBundleFetchOutcome.Fresh -> warmed.add(source.screenId)
                SduiBundleFetchOutcome.NotModified -> warmed.add(source.screenId)
                is SduiBundleFetchOutcome.Failed -> {
                    skipped.add(source.screenId)
                    telemetry.emit(
                        SduiDiagnosticEvent(
                            type = SduiDiagnosticEventType.FETCH_FAILED,
                            severity = SduiDiagnosticSeverity.WARN,
                            screenId = source.screenId,
                            message = "Bundle refresh failed",
                            details = mapOf(
                                "screenId" to source.screenId,
                                "reason" to outcome.reason,
                                "usedFallback" to outcome.usedFallback.toString(),
                            ),
                        ),
                    )
                }
            }
        }
        return SduiPreloadStats(warmed, skipped, clock.nowMs() - startMs)
    }

    // ------------------------------------------------------------------ private helpers

    private fun skipCold(screenId: String, skipped: MutableList<String>, reason: String) {
        skipped.add(screenId)
        telemetry.emit(
            SduiDiagnosticEvent(
                type = SduiDiagnosticEventType.VALIDATION_FAILED,
                severity = SduiDiagnosticSeverity.WARN,
                screenId = screenId,
                message = "Cold-boot warm failed",
                details = mapOf("screenId" to screenId, "reason" to reason),
            ),
        )
    }

    private fun blobKey(screenId: String): String = "sdui.bundle.$screenId"
}
