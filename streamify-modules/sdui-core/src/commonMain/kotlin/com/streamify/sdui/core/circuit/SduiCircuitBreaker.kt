/**
 * Per-revision failure circuit breaker for server-driven bundles: a device-persisted failure
 * index keyed by "screenId|revision|appVersionCode", automatically un-poisoned when a new app
 * version ships.
 */
package com.streamify.sdui.core.circuit

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStoragePort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Failure-count circuit breaker over the DEVICE_PERSISTED scoped blob "sdui.breaker.index" —
 * a JSON object mapping "screenId|revision|appVersionCode" to the recorded failure count.
 *
 * Scoping rationale: a poison verdict must pinpoint exactly the content that keeps failing.
 * The screen id alone would block a healthy screen after one bad revision; (screenId,
 * revision) alone would keep blocking after the server ships a fixed revision. The
 * appVersionCode component scopes every count to the app build that recorded it — parsing,
 * rendering and token mapping change between builds — so [onAppVersionChanged] un-poisons
 * every revision recorded by an older build: new releases retry previously poisoned bundles.
 *
 * Concurrency: the in-memory index is the authority, guarded by [mutex]; every mutation is a
 * single critical section of read-mutate-write-back on the in-memory copy (acquire, mutate,
 * release), and all storage IO (the one-time lazy hydrate and the post-mutation persist) runs
 * strictly outside the mutex — the mutex is never held across suspend IO. Persistence is
 * generation-guarded — a mutation that lands while a write is in flight re-triggers the write
 * loop, so the persisted blob converges to memory without lost updates.
 *
 * @param storage host persistence adapter; the index lives in the
 * [SduiStateScope.DEVICE_PERSISTED] tier so it survives restarts on this device (same tier as
 * the trigger engine's bookkeeping, distinct from the verified "sdui.bundle.*" cache).
 * @param clock injectable wall clock; retained for future time-decay/half-open extensions of
 * the breaker policy — the current policy is a pure failure-count threshold and does not
 * read it.
 * @param failureThreshold failure count at which a revision becomes poisoned.
 */
class SduiCircuitBreaker(
    private val storage: SduiStoragePort,
    private val clock: SduiClockPort,
    private val failureThreshold: Int = 3,
) {

    init {
        require(failureThreshold > 0) { "failureThreshold must be positive (was $failureThreshold)" }
    }

    private val mutex = Mutex()
    private val counts = LinkedHashMap<String, Int>()
    private var hydrated = false
    private var writeGeneration = 0L

    /**
     * Records one failure for the (screenId, revision, appVersionCode) triple; true when this
     * call crossed the threshold (previous count below, new count at/above it) — the caller
     * emits CIRCUIT_OPENED exactly then.
     */
    suspend fun onFailure(screenId: String, revision: Int, appVersionCode: Int): Boolean {
        ensureHydrated()
        val key = breakerKey(screenId, revision, appVersionCode)
        val crossed = mutex.withLock {
            val previous = counts[key] ?: 0
            val next = previous + 1
            counts[key] = next
            writeGeneration++
            previous < failureThreshold && next >= failureThreshold
        }
        persistIndex()
        return crossed
    }

    /**
     * Records one success: removes the entry entirely (a single success re-arms the breaker;
     * the caller emits CIRCUIT_RESET when a poisoned entry existed).
     */
    suspend fun onSuccess(screenId: String, revision: Int, appVersionCode: Int) {
        ensureHydrated()
        val key = breakerKey(screenId, revision, appVersionCode)
        val removed = mutex.withLock {
            val existed = counts.remove(key) != null
            if (existed) writeGeneration++
            existed
        }
        if (removed) persistIndex()
    }

    /**
     * Pre-render crash breadcrumb: records a pending render strike before Compose renders
     * `(screenId, revision, appVersionCode)`. Returns `false` if this attempt crosses or
     * exceeds [failureThreshold] (poisoning the revision and forcing native fallback).
     */
    suspend fun armRenderAttempt(screenId: String, revision: Int, appVersionCode: Int): Boolean {
        if (isPoisoned(screenId, revision, appVersionCode)) return false
        val crossed = onFailure(screenId, revision, appVersionCode)
        return !crossed
    }

    /**
     * Clears the pre-render crash breadcrumb once Compose commits a frame without crashing.
     */
    suspend fun markRenderHealthy(screenId: String, revision: Int, appVersionCode: Int) {
        onSuccess(screenId, revision, appVersionCode)
    }

    /** True when the triple's failure count has reached [failureThreshold]. */
    suspend fun isPoisoned(screenId: String, revision: Int, appVersionCode: Int): Boolean {
        ensureHydrated()
        val key = breakerKey(screenId, revision, appVersionCode)
        return mutex.withLock { (counts[key] ?: 0) >= failureThreshold }
    }

    /** Every poisoned index key ("screenId|revision|appVersionCode"), insertion-ordered. */
    suspend fun poisonedRevisions(): List<String> {
        ensureHydrated()
        return mutex.withLock {
            val poisoned = ArrayList<String>()
            for (entry in counts.entries) {
                if (entry.value >= failureThreshold) poisoned.add(entry.key)
            }
            poisoned
        }
    }

    /**
     * APP-VERSION UN-POISONING: removes every entry recorded by an appVersionCode OLDER than
     * [newAppVersionCode] — new releases retry previously poisoned revisions.
     */
    suspend fun onAppVersionChanged(newAppVersionCode: Int) {
        ensureHydrated()
        val changed = mutex.withLock {
            val iterator = counts.entries.iterator()
            var removedAny = false
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val recordedVersion = entry.key.substringAfterLast(VERSION_SEPARATOR).toIntOrNull()
                if (recordedVersion != null && recordedVersion < newAppVersionCode) {
                    iterator.remove()
                    removedAny = true
                }
            }
            if (removedAny) writeGeneration++
            removedAny
        }
        if (changed) persistIndex()
    }

    /** Clears the entire index (memory and the persisted DEVICE_PERSISTED blob). */
    suspend fun resetAll() {
        mutex.withLock {
            hydrated = true // a concurrent lazy hydrate must not resurrect the deleted blob
            counts.clear()
            writeGeneration++
        }
        storage.delete(SduiStateScope.DEVICE_PERSISTED, INDEX_KEY)
    }

    // ------------------------------------------------------------------ private helpers

    private fun breakerKey(screenId: String, revision: Int, appVersionCode: Int): String =
        "$screenId$VERSION_SEPARATOR$revision$VERSION_SEPARATOR$appVersionCode"

    /**
     * One-time lazy hydrate from the persisted blob; IO runs outside the mutex and the parsed
     * index is committed only when no other coroutine hydrated first (a concurrent
     * [resetAll] can therefore never be overwritten by a stale read).
     */
    private suspend fun ensureHydrated() {
        mutex.withLock {
            if (hydrated) return
        }
        val parsed = readIndexFromStorage()
        mutex.withLock {
            if (!hydrated) {
                counts.putAll(parsed)
                hydrated = true
            }
        }
    }

    /** Parses the persisted index; a missing or corrupt blob degrades to an empty index. */
    private suspend fun readIndexFromStorage(): Map<String, Int> {
        val raw = storage.read(SduiStateScope.DEVICE_PERSISTED, INDEX_KEY) ?: return emptyMap()
        val root = try {
            SduiContractJson.json.parseToJsonElement(raw)
        } catch (e: Exception) {
            return emptyMap()
        }
        val indexObject = root as? JsonObject ?: return emptyMap()
        val parsed = LinkedHashMap<String, Int>(indexObject.size)
        for ((key, value) in indexObject) {
            val count = (value as? JsonPrimitive)?.intOrNull ?: continue
            parsed[key] = count
        }
        return parsed
    }

    /**
     * Generation-guarded persist: snapshot under the mutex, write outside it, and re-write
     * whenever a mutation landed mid-write — the blob converges to memory and concurrent
     * writers cannot leave a stale index behind.
     */
    private suspend fun persistIndex() {
        while (true) {
            val (encoded, generation) = mutex.withLock { encodeIndex() to writeGeneration }
            storage.write(SduiStateScope.DEVICE_PERSISTED, INDEX_KEY, encoded)
            val latest = mutex.withLock { writeGeneration }
            if (latest == generation) return
        }
    }

    private fun encodeIndex(): String {
        val indexObject = JsonObject(counts.mapValues { entry -> JsonPrimitive(entry.value) })
        return SduiContractJson.json.encodeToString(JsonElement.serializer(), indexObject)
    }

    private companion object {
        const val INDEX_KEY: String = "sdui.breaker.index"
        const val VERSION_SEPARATOR: String = "|"
    }
}
