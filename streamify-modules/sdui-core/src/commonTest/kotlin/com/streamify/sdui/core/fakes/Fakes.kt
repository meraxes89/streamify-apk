/**
 * Shared in-memory fakes for the sdui-core commonTest suite: every host port replaced by a
 * deterministic, scriptable stand-in, plus a map-backed evaluation scope helper used by the
 * evaluator and text-resolver tests.
 *
 * None of these fakes are thread-safe — the tests that use them are sequential,
 * single-coroutine scripts (kotlin.test + runTest), so plain maps are sufficient.
 */
package com.streamify.sdui.core.fakes

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.expr.SduiEvalScope
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiCryptoPort
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiStringResPort
import com.streamify.sdui.core.ports.SduiTelemetryPort

/**
 * Deterministic clock: [now] is returned verbatim by [nowMs]; [advance] moves it forward (or
 * backward for negative arguments).
 */
internal class FakeClock(var now: Long = 1_000_000L) : SduiClockPort {
    override fun nowMs(): Long = now

    /** Moves the fake clock by [ms] milliseconds. */
    fun advance(ms: Long) {
        now += ms
    }
}

/**
 * In-memory [SduiStoragePort]: one key/value map per state scope plus a flat blob namespace,
 * both exposed as public mutable maps so tests can seed and assert persisted content directly.
 * Not thread-safe; tests are sequential.
 */
internal class FakeStoragePort : SduiStoragePort {
    /** scope -> (key -> value). */
    val scoped = mutableMapOf<SduiStateScope, MutableMap<String, String>>()

    /** blob key -> value (the verified bundle cache namespace). */
    val blobs = mutableMapOf<String, String>()

    override suspend fun read(scope: SduiStateScope, key: String): String? = scoped[scope]?.get(key)

    override suspend fun write(scope: SduiStateScope, key: String, value: String) {
        scoped.getOrPut(scope) { mutableMapOf() }[key] = value
    }

    override suspend fun delete(scope: SduiStateScope, key: String) {
        scoped[scope]?.remove(key)
    }

    override suspend fun clear(scope: SduiStateScope) {
        scoped.remove(scope)
    }

    override suspend fun readBlob(key: String): String? = blobs[key]

    override suspend fun writeBlob(key: String, value: String) {
        blobs[key] = value
    }

    override suspend fun deleteBlob(key: String) {
        blobs.remove(key)
    }

    override suspend fun clearBlobs(prefix: String) {
        blobs.keys.removeAll { it.startsWith(prefix) }
    }
}

/**
 * Deterministic [SduiCryptoPort]. [sha256Hex] is NOT real SHA-256: it derives a stable 64-char
 * lowercase hex digest from eight salted rolling-hash lanes over the input bytes (8 lanes x 8
 * hex chars), which differs for different inputs with overwhelming likelihood while staying
 * reproducible on every Kotlin target. [ed25519Verify] accepts exactly the signatures forged by
 * [fakeSignature] — no real cryptography, just a deterministic accept/reject oracle.
 */
internal class FakeCryptoPort : SduiCryptoPort {
    /**
     * Forges the signature that [ed25519Verify] accepts for ([pubKey], [message]): the 64-char
     * digest of `pubKey + 0x1F + message`, encoded as UTF-8 bytes (64 ASCII characters).
     */
    fun fakeSignature(pubKey: ByteArray, message: ByteArray): ByteArray =
        sha256Hex(pubKey + byteArrayOf(SEPARATOR) + message).encodeToByteArray()

    override fun sha256Hex(data: ByteArray): String = buildString(CAPACITY) {
        for (lane in 0 until LANES) {
            var hash = LANE_BASE * (lane + 1)
            for (byte in data) {
                hash = hash * LANE_PRIME + (byte.toLong() and 0xFF)
                hash = hash xor (hash ushr 27)
            }
            hash = hash xor (hash ushr 33)
            hash *= LANE_PRIME
            hash = hash xor (hash ushr 29)
            append((hash and 0xFFFFFFFFL).toString(HEX_RADIX).padStart(LANE_HEX_CHARS, '0'))
        }
    }

    override fun ed25519Verify(publicKeyRaw: ByteArray, message: ByteArray, signatureRaw: ByteArray): Boolean =
        signatureRaw.contentEquals(fakeSignature(publicKeyRaw, message))

    private companion object {
        const val LANES: Int = 8
        const val LANE_HEX_CHARS: Int = 8
        const val CAPACITY: Int = LANES * LANE_HEX_CHARS
        const val HEX_RADIX: Int = 16
        const val SEPARATOR: Byte = 0x1F
        const val LANE_BASE: Long = -0x61C8864680B583EBL // 0x9E3779B97F4A7C15 as signed Long
        const val LANE_PRIME: Long = 0x100000001B3L
    }
}

/** Transport failure raised by [FakeNetworkPort] — the throwing path of the port contract. */
internal class FakeNetworkException(message: String) : Exception(message)

/**
 * Scripted [SduiNetworkPort]: [enqueue] queues results per URL (FIFO); every [fetch] pops the
 * head of that URL's queue and records the URL in [requestedUrls]. A URL that was never
 * enqueued, or whose queue is exhausted, throws [FakeNetworkException].
 */
internal class FakeNetworkPort : SduiNetworkPort {
    private val responses = mutableMapOf<String, MutableList<SduiFetchResult>>()

    /** URL of every [fetch] call in order, including the ones that threw. */
    val requestedUrls = mutableListOf<String>()

    /** Appends [result] to the back of [url]'s response queue. */
    fun enqueue(url: String, result: SduiFetchResult) {
        responses.getOrPut(url) { mutableListOf() }.add(result)
    }

    override suspend fun fetch(url: String, etag: String?): SduiFetchResult {
        requestedUrls.add(url)
        val queue = responses[url] ?: throw FakeNetworkException("no scripted response for '$url'")
        if (queue.isEmpty()) throw FakeNetworkException("scripted responses for '$url' are exhausted")
        return queue.removeAt(0)
    }
}

/** [SduiTelemetryPort] that records every emitted event so tests can assert the exact stream. */
internal class RecordingTelemetryPort : SduiTelemetryPort {
    /** Every event passed to [emit], in emission order. */
    val events = mutableListOf<SduiDiagnosticEvent>()

    override fun emit(event: SduiDiagnosticEvent) {
        events.add(event)
    }
}

/**
 * Table-backed [SduiStringResPort]: [table] is keyed `"$locale|$key"` with a `"default|$key"`
 * fallback row; [calls] records every (key, locale, args) tuple so tests can assert exactly
 * what the text resolver passed down (e.g. bidi-isolated formatter arguments).
 */
internal class FakeStringResPort : SduiStringResPort {
    /** `"$locale|$key"` (or `"default|$key"`) to the resolved string. */
    val table = mutableMapOf<String, String>()

    /** Every (key, locale, args) tuple received by [resolve], in call order. */
    val calls = mutableListOf<Triple<String, String, List<String>>>()

    override fun resolve(key: String, locale: String, args: List<String>): String? {
        calls.add(Triple(key, locale, args))
        return table["$locale|$key"] ?: table["default|$key"]
    }
}

/**
 * Minimal [SduiEvalScope] over a plain map, with per-ref read counting so tests can pin
 * short-circuit behavior (an untaken branch must never read the scope). Refs — including dotted
 * ones — are looked up verbatim.
 */
internal class MapScope(private val values: Map<String, SduiValue> = emptyMap()) : SduiEvalScope {
    /** ref -> number of [read] calls received for it. */
    val reads = mutableMapOf<String, Int>()

    override fun read(ref: String): SduiValue {
        reads[ref] = (reads[ref] ?: 0) + 1
        return values[ref] ?: SduiValue.Null
    }
}

/** Builds a [SduiFetchResult] whose body is [body] encoded as UTF-8 (a null body stays null). */
internal fun sduiJsonFetchResult(status: Int, body: String?, etag: String?): SduiFetchResult =
    SduiFetchResult(status = status, body = body?.encodeToByteArray(), etag = etag)
