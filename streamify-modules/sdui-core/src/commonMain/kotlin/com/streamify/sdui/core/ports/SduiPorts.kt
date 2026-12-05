/**
 * The six host-service ports sdui-core depends on. Every port is implemented by an adapter that
 * lives in the app layer (composeApp) and is injected at construction time; sdui-core itself is
 * 100% commonMain and contains no platform code.
 */
package com.streamify.sdui.core.ports

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiStateScope

/**
 * Cryptographic primitives required for bundle verification. Adapter ownership: composeApp
 * (JVM/Native crypto libraries); sdui-core only defines the contract.
 */
interface SduiCryptoPort {
    /**
     * Verifies a raw 64-byte Ed25519 [signatureRaw] over [message] against the raw 32-byte
     * Ed25519 [publicKeyRaw].
     */
    fun ed25519Verify(publicKeyRaw: ByteArray, message: ByteArray, signatureRaw: ByteArray): Boolean

    /**
     * SHA-256 of [data] as lowercase hexadecimal; the exact digest format compared against
     * [com.streamify.sdui.contract.SignedEnvelope.payloadSha256].
     */
    fun sha256Hex(data: ByteArray): String
}

/**
 * Key-value persistence for the three-tier state store and the verified bundle cache. Adapter
 * ownership: composeApp (DataStore/SharedPreferences-backed); scoped keys are namespaced by the
 * adapter, blob keys are namespaced by the caller ("sdui.*").
 */
interface SduiStoragePort {
    /** Reads a scoped state value. */
    suspend fun read(scope: SduiStateScope, key: String): String?

    /** Writes a scoped state value. */
    suspend fun write(scope: SduiStateScope, key: String, value: String)

    /** Deletes a scoped state value. */
    suspend fun delete(scope: SduiStateScope, key: String)

    /** Clears every key of [scope] (adapter namespaces scopes, so this never leaks across tiers). */
    suspend fun clear(scope: SduiStateScope)

    /** Reads a blob from the verified bundle cache. */
    suspend fun readBlob(key: String): String?

    /** Writes a blob into the verified bundle cache. */
    suspend fun writeBlob(key: String, value: String)

    /** Deletes one blob from the verified bundle cache. */
    suspend fun deleteBlob(key: String)

    /** Clears every blob whose key starts with [prefix]. */
    suspend fun clearBlobs(prefix: String)
}

/**
 * One lane result of a bundle fetch. `status` 200 = fresh body, 304 = not modified (ETag hit),
 * anything else = failure; see [SduiNetworkPort].
 */
data class SduiFetchResult(
    val status: Int,
    val body: ByteArray?,
    val etag: String?,
)

/**
 * HTTP access to the bundle CDN. Adapter ownership: composeApp (OkHttp/Ktor engine); the two-lane
 * delivery (edge primary, origin fallback) is orchestrated by [SduiBundleStore] in core.
 */
interface SduiNetworkPort {
    /**
     * Fetches [url]; a non-null [etag] sends `If-None-Match`, in which case the adapter may answer
     * status 304 with an empty body. Throwing indicates transport failure (offline, DNS, timeout).
     */
    suspend fun fetch(url: String, etag: String? = null): SduiFetchResult
}

/**
 * Native string-resource lookup for [com.streamify.sdui.contract.SduiText.ResKey]. Adapter
 * ownership: composeApp (reads the app's strings.xml tables per locale).
 */
interface SduiStringResPort {
    /**
     * Resolves [key] for [locale]; [args] are pre-rendered positional formatter arguments (bidi
     * isolation already applied by the resolver). Returns null when the key is missing.
     */
    fun resolve(key: String, locale: String, args: List<String> = emptyList()): String?
}

/**
 * Diagnostic sink. Adapter ownership: composeApp typically wires a
 * [com.streamify.sdui.core.telemetry.RateLimitedSduiTelemetry] or the diagnostics collector;
 * [com.streamify.sdui.contract.SduiDiagnosticEvent] deliberately carries no timestamp — stamping
 * is this port's job.
 */
interface SduiTelemetryPort {
    /** Emits one diagnostic occurrence; must never block callers for long. */
    fun emit(event: SduiDiagnosticEvent)
}

/**
 * Wall-clock source. Adapter ownership: composeApp (System.currentTimeMillis / platform
 * equivalent); sdui-core never reads the clock directly so time is injectable and testable.
 */
interface SduiClockPort {
    /** Current epoch milliseconds. */
    fun nowMs(): Long
}
