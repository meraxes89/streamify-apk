/**
 * The three-tier runtime state store: ephemeral screen slots plus device/profile persisted
 * slots, with a published snapshot [kotlinx.coroutines.flow.StateFlow] for reactive renders.
 */
package com.streamify.sdui.core.state

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.expr.SduiEvalScope
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.expr.toJsonElement
import com.streamify.sdui.core.ports.SduiStoragePort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * Runtime state store for one screen instance.
 *
 * Layout: `ref -> (value, scope)` under [mutex]; persisted bindings live under storage keys
 * `"sdui.state.<ref>"` in their binding's scope. Storage IO never happens while the mutex is
 * held (copy-out / IO-outside / commit-under-lock pattern); after every mutation the values
 * snapshot and the scopes snapshot are republished under the mutex, so concurrent readers see
 * consistent immutable maps.
 *
 * `"exp."`-prefixed refs are writable without a declaration (experiment materialization); they
 * record [SduiStateScope.EPHEMERAL_SCREEN] in this store — their cross-session persistence is
 * owned by the runtime wiring (SduiRuntime.create), which uses the same `"sdui.state.<ref>"`
 * key convention.
 */
class SduiRuntimeStore(private val storage: SduiStoragePort) {

    private val mutex = Mutex()
    private val ioMutex = Mutex()
    private val values = LinkedHashMap<String, Pair<SduiValue, SduiStateScope>>()
    private val keyGen = HashMap<String, Long>()
    private var nextGen = 0L
    private var hydrated = false
    private val _states = MutableStateFlow<Map<String, SduiValue>>(emptyMap())
    private var scopesSnapshot: Map<String, SduiStateScope> = emptyMap()

    /** Latest published value snapshot; republished after every mutation. */
    val states: StateFlow<Map<String, SduiValue>> get() = _states

    /**
     * Seeds the store from [declarations]; must be called exactly once before any mutation
     * (enforced with `require`). EPHEMERAL_SCREEN bindings seed from `initial` ([SduiValue.Null]
     * when absent); persisted bindings prefer a previously stored value and fall back to
     * `initial`. Corrupted persisted JSON degrades to `initial`.
     */
    suspend fun hydrate(declarations: List<SduiStateBinding>) {
        mutex.withLock {
            require(!hydrated) { "SduiRuntimeStore.hydrate must be called exactly once" }
            hydrated = true
        }
        val loaded = ArrayList<Pair<String, Pair<SduiValue, SduiStateScope>>>(declarations.size)
        for (declaration in declarations) {
            val value: SduiValue = when (declaration.scope) {
                SduiStateScope.EPHEMERAL_SCREEN ->
                    SduiValue.of(declaration.initial ?: JsonNull)

                else -> {
                    val raw = storage.read(declaration.scope, storageKey(declaration.ref))
                    val persisted = raw?.let { decodePersisted(it) }
                    persisted ?: SduiValue.of(declaration.initial ?: JsonNull)
                }
            }
            loaded.add(declaration.ref to (value to declaration.scope))
        }
        mutex.withLock {
            for (entry in loaded) values[entry.first] = entry.second
            republishLocked()
        }
    }

    /**
     * Copy of the current values; identical to the published [states] value (cheap — the flow
     * already holds an immutable snapshot).
     */
    fun snapshot(): Map<String, SduiValue> = _states.value

    /**
     * Binding scope of [ref]; null when undeclared. Reads the last scope snapshot published
     * under the mutex (best-effort under concurrent mutation).
     */
    fun scopeOf(ref: String): SduiStateScope? = scopesSnapshot[ref]

    /**
     * Writes [value] into [ref]. Returns false when [ref] is undeclared and not `"exp."`-prefixed.
     * Ephemeral bindings mutate memory only; persisted bindings await `storage.write` under the
     * binding's scope before returning. Republishes the snapshot.
     */
    suspend fun set(ref: String, value: SduiValue): Boolean {
        require(hydrated) { "SduiRuntimeStore must be hydrated before use" }
        var writeScope: SduiStateScope = SduiStateScope.EPHEMERAL_SCREEN
        var writeGen = 0L
        mutex.withLock {
            val existing = values[ref]
            if (existing == null && !ref.startsWith(EXPERIMENT_PREFIX)) return false
            val scope = existing?.second ?: SduiStateScope.EPHEMERAL_SCREEN
            values[ref] = value to scope
            writeGen = ++nextGen
            keyGen[ref] = writeGen
            republishLocked()
            writeScope = scope
        }
        if (writeScope != SduiStateScope.EPHEMERAL_SCREEN) {
            ioMutex.withLock {
                val isLatest = mutex.withLock { keyGen[ref] == writeGen }
                if (isLatest) {
                    storage.write(writeScope, storageKey(ref), encodePersisted(value))
                }
            }
        }
        return true
    }

    /** [set] with a raw JSON value coerced through [SduiValue.of]. */
    suspend fun setFromJson(ref: String, value: JsonElement): Boolean = set(ref, SduiValue.of(value))

    /**
     * Seeds read-only ephemeral `param.<key>` bindings for parameterized screen templates
     * (e.g. `artist_detail`, `playlist_detail`).
     */
    suspend fun seedParams(params: Map<String, String>) {
        if (params.isEmpty()) return
        require(hydrated) { "SduiRuntimeStore must be hydrated before use" }
        mutex.withLock {
            for ((k, v) in params) {
                val ref = "param.$k"
                values[ref] = SduiValue.Str(v) to SduiStateScope.EPHEMERAL_SCREEN
                keyGen[ref] = ++nextGen
            }
            republishLocked()
        }
    }

    /**
     * Applies a batch of raw JSON updates (patch engine `UpdateState` routing); returns the
     * number of refs actually written (undeclared non-exp refs are skipped and not counted).
     */
    suspend fun applyUpdates(updates: Map<String, JsonElement>): Int {
        require(hydrated) { "SduiRuntimeStore must be hydrated before use" }
        var applied = 0
        for ((ref, value) in updates) {
            if (setFromJson(ref, value)) applied++
        }
        return applied
    }

    /**
     * Evaluation scope over the published snapshot. With [itemScope], `"item.<field>"` refs
     * resolve against the item map (`"item.foo"` -> `itemScope["foo"]`, [SduiValue.Null] when
     * missing); all other refs read the store snapshot.
     */
    fun asEvalScope(itemScope: Map<String, SduiValue>? = null): SduiEvalScope = object : SduiEvalScope {
        override fun read(ref: String): SduiValue {
            if (itemScope != null && ref.startsWith("item.")) {
                return itemScope[ref.removePrefix("item.")] ?: SduiValue.Null
            }
            return _states.value[ref] ?: SduiValue.Null
        }
    }

    /**
     * "Reset" support: removes every binding of [storageScope] from memory AND its persisted
     * copy (per-key deletes, IO outside the mutex). Bindings are removed entirely — they are not
     * re-seeded from `initial` here.
     */
    suspend fun clearPersisted(storageScope: SduiStateScope) {
        require(hydrated) { "SduiRuntimeStore must be hydrated before use" }
        val removedRefs = mutableListOf<Pair<String, Long>>()
        mutex.withLock {
            val iterator = values.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.second == storageScope) {
                    val gen = ++nextGen
                    keyGen[entry.key] = gen
                    removedRefs.add(entry.key to gen)
                    iterator.remove()
                }
            }
            republishLocked()
        }
        if (storageScope != SduiStateScope.EPHEMERAL_SCREEN) {
            ioMutex.withLock {
                for ((ref, gen) in removedRefs) {
                    val isLatest = mutex.withLock { keyGen[ref] == gen }
                    if (isLatest) {
                        storage.delete(storageScope, storageKey(ref))
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ private helpers

    /** Publishes fresh immutable value and scope snapshots; call only while holding [mutex]. */
    private fun republishLocked() {
        val valueSnapshot = LinkedHashMap<String, SduiValue>(values.size)
        val scopeSnapshot = LinkedHashMap<String, SduiStateScope>(values.size)
        for (entry in values.entries) {
            valueSnapshot[entry.key] = entry.value.first
            scopeSnapshot[entry.key] = entry.value.second
        }
        _states.value = valueSnapshot
        scopesSnapshot = scopeSnapshot
    }

    private fun storageKey(ref: String): String = "sdui.state.$ref"

    private fun encodePersisted(value: SduiValue): String =
        SduiContractJson.json.encodeToString(
            JsonElement.serializer(),
            value.toJsonElement(),
        )

    private fun decodePersisted(raw: String): SduiValue? = try {
        SduiValue.of(SduiContractJson.json.parseToJsonElement(raw))
    } catch (e: Exception) {
        null // corrupted persisted value: hydrate falls back to the binding's initial
    }

    private companion object {
        const val EXPERIMENT_PREFIX: String = "exp."
    }
}
