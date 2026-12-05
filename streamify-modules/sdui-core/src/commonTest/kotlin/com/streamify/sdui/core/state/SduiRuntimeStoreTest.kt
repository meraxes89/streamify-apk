/**
 * Tests for [SduiRuntimeStore]: hydration of the three state tiers (ephemeral vs persisted,
 * persisted-over-initial preference, corrupted-JSON fallback), writes (memory-only vs
 * write-through persistence, undeclared vs exp.-prefixed refs), JSON updates, snapshot
 * isolation and StateFlow republishing, binding scopes, the evaluation scope (plain and
 * item-scope reads) and clearPersisted.
 */
package com.streamify.sdui.core.state

import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.fakes.FakeStoragePort
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SduiRuntimeStoreTest {

    // ------------------------------------------------------------- hydration

    @Test
    fun `hydrate seeds ephemeral slots from their initial values`() = runTest {
        val storage = FakeStoragePort()
        // a value parked under the ephemeral scope must be IGNORED: ephemeral hydrate never
        // reads storage
        storage.write(SduiStateScope.EPHEMERAL_SCREEN, "sdui.state.genre", "\"jazz\"")
        val store = SduiRuntimeStore(storage)
        store.hydrate(
            listOf(
                binding("volume", initial = JsonPrimitive(3)),
                binding("unset"),
            ),
        )
        assertEquals(SduiValue.IntNum(3), store.snapshot()["volume"], "JsonPrimitive(3) coerces to IntNum")
        assertEquals(SduiValue.Null, store.snapshot()["unset"], "an absent initial stays Null until first write")
        assertNull(store.snapshot()["genre"], "ephemeral slots never read storage")
    }

    @Test
    fun `hydrate prefers persisted values over initial`() = runTest {
        val storage = FakeStoragePort()
        storage.write(SduiStateScope.DEVICE_PERSISTED, "sdui.state.volume", "0.75")
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("volume", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive(0.5))))
        assertEquals(SduiValue.DoubleNum(0.75), store.snapshot()["volume"])
    }

    @Test
    fun `hydrate falls back to initial when nothing valid is persisted`() = runTest {
        val storage = FakeStoragePort()
        storage.write(SduiStateScope.PROFILE_PERSISTED, "sdui.state.mood", "{corrupted")
        val store = SduiRuntimeStore(storage)
        store.hydrate(
            listOf(
                binding("mood", SduiStateScope.PROFILE_PERSISTED, JsonPrimitive("calm")),
                binding("theme", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive("dark")),
            ),
        )
        assertEquals(SduiValue.Str("calm"), store.snapshot()["mood"], "corrupted persisted JSON degrades to initial")
        assertEquals(SduiValue.Str("dark"), store.snapshot()["theme"], "a missing persisted value falls back to initial")
    }

    @Test
    fun `the store must be hydrated before use and exactly once`() = runTest {
        val store = SduiRuntimeStore(FakeStoragePort())
        val tooEarly = runCatching { store.set("x", SduiValue.IntNum(1)) }.exceptionOrNull()
        assertTrue(tooEarly is IllegalArgumentException, "set before hydrate must fail")
        store.hydrate(emptyList())
        val twice = runCatching { store.hydrate(emptyList()) }.exceptionOrNull()
        assertTrue(twice is IllegalArgumentException, "a second hydrate must fail")
    }

    // ------------------------------------------------------------- writes

    @Test
    fun `set on an ephemeral slot touches memory only`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        assertTrue(store.set("genre", SduiValue.Str("rock")))
        assertEquals(SduiValue.Str("rock"), store.snapshot()["genre"])
        assertTrue(storage.scoped.isEmpty(), "ephemeral writes never reach storage")
    }

    @Test
    fun `set on a persisted slot writes through to storage`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("volume", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive(0.5))))
        assertTrue(store.set("volume", SduiValue.IntNum(80)))
        assertEquals(SduiValue.IntNum(80), store.snapshot()["volume"])
        // canonical JSON text under the sdui.state.<ref> key in the binding's own scope
        assertEquals("80", storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.volume"))
        assertTrue(store.set("volume", SduiValue.Str("loud")))
        assertEquals("\"loud\"", storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.volume"))
    }

    @Test
    fun `set rejects undeclared refs and auto-declares exp refs`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        assertFalse(store.set("never.declared", SduiValue.IntNum(1)))
        assertNull(store.snapshot()["never.declared"])

        // exp refs are writable without a declaration (experiment materialization) and record
        // an ephemeral scope in this store
        assertTrue(store.set("exp.home_hero", SduiValue.Str("treatment")))
        assertEquals(SduiValue.Str("treatment"), store.snapshot()["exp.home_hero"])
        assertEquals(SduiStateScope.EPHEMERAL_SCREEN, store.scopeOf("exp.home_hero"))
    }

    @Test
    fun `setFromJson coerces raw JSON through SduiValue of`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("flag"), binding("count")))
        assertTrue(store.setFromJson("flag", JsonPrimitive(true)))
        assertEquals(SduiValue.Bool(true), store.snapshot()["flag"])
        assertTrue(store.setFromJson("count", JsonNull))
        assertEquals(SduiValue.Null, store.snapshot()["count"])
    }

    @Test
    fun `applyUpdates counts only the refs it actually wrote`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        val applied = store.applyUpdates(
            mapOf(
                "genre" to JsonPrimitive("rock"),
                "never.declared" to JsonPrimitive(1),
            ),
        )
        assertEquals(1, applied)
        assertEquals(SduiValue.Str("rock"), store.snapshot()["genre"])
        assertNull(store.snapshot()["never.declared"])
    }

    // ------------------------------------------------------------- snapshots and flow

    @Test
    fun `snapshots are isolated from later mutations`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        val before = store.snapshot()
        store.set("genre", SduiValue.Str("rock"))
        // each mutation republishes a FRESH map: the previously published one is never
        // retroactively mutated
        assertEquals(SduiValue.Str("jazz"), before["genre"])
        assertEquals(SduiValue.Str("rock"), store.snapshot()["genre"])
    }

    @Test
    fun `states republishes after every mutation`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("volume", initial = JsonPrimitive(1))))
        val collected = mutableListOf<Map<String, SduiValue>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { store.states.collect { collected.add(it) } }
        // the collector receives the hydrated state immediately
        assertEquals<List<Map<String, SduiValue>>>(listOf(mapOf("volume" to SduiValue.IntNum(1))), collected)

        store.set("volume", SduiValue.IntNum(2))
        advanceUntilIdle()
        job.cancel()

        assertEquals(2, collected.size)
        assertEquals(SduiValue.IntNum(2), collected[1]["volume"])
    }

    @Test
    fun `scopeOf reports the binding scopes`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(
            listOf(
                binding("genre", initial = JsonPrimitive("jazz")),
                binding("volume", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive(0.5)),
            ),
        )
        assertEquals(SduiStateScope.EPHEMERAL_SCREEN, store.scopeOf("genre"))
        assertEquals(SduiStateScope.DEVICE_PERSISTED, store.scopeOf("volume"))
        assertNull(store.scopeOf("never.declared"))
    }

    // ------------------------------------------------------------- evaluation scope

    @Test
    fun `asEvalScope reads plain refs from the store`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        val scope = store.asEvalScope()
        assertEquals(SduiValue.Str("jazz"), scope.read("genre"))
        assertEquals(SduiValue.Null, scope.read("missing"))
    }

    @Test
    fun `asEvalScope resolves item refs from the item map`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(listOf(binding("genre", initial = JsonPrimitive("jazz"))))
        val itemScope = store.asEvalScope(
            itemScope = mapOf("title" to SduiValue.Str("Track"), "a.b" to SduiValue.IntNum(7)),
        )
        assertEquals(SduiValue.Str("Track"), itemScope.read("item.title"))
        // pinned impl behavior: a nested item ref addresses the item map by the FULL remainder
        // of the ref ("item.a.b" -> key "a.b"), not by walking segments
        assertEquals(SduiValue.IntNum(7), itemScope.read("item.a.b"))
        assertEquals(SduiValue.Null, itemScope.read("item.missing"))
        // plain refs still read the store alongside the item map
        assertEquals(SduiValue.Str("jazz"), itemScope.read("genre"))
        // without an item scope, item refs read as Null
        assertEquals(SduiValue.Null, store.asEvalScope().read("item.title"))
    }

    // ------------------------------------------------------------- reset

    @Test
    fun `clearPersisted removes bindings from memory and storage`() = runTest {
        val storage = FakeStoragePort()
        val store = SduiRuntimeStore(storage)
        store.hydrate(
            listOf(
                binding("genre", initial = JsonPrimitive("jazz")),
                binding("volume", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive(0.5)),
                binding("mood", SduiStateScope.PROFILE_PERSISTED, JsonPrimitive("calm")),
            ),
        )
        store.set("genre", SduiValue.Str("rock"))
        store.set("volume", SduiValue.IntNum(80))
        store.set("mood", SduiValue.Str("happy"))

        store.clearPersisted(SduiStateScope.DEVICE_PERSISTED)
        assertNull(store.snapshot()["volume"])
        assertNull(store.scopeOf("volume"), "cleared bindings are removed entirely, not re-seeded")
        assertNull(storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.volume"))
        // the other tiers survive
        assertEquals(SduiValue.Str("rock"), store.snapshot()["genre"])
        assertEquals(SduiValue.Str("happy"), store.snapshot()["mood"])
        assertEquals("\"happy\"", storage.scoped[SduiStateScope.PROFILE_PERSISTED]?.get("sdui.state.mood"))

        // clearing the ephemeral tier removes its bindings from memory but never touches storage
        store.clearPersisted(SduiStateScope.EPHEMERAL_SCREEN)
        assertNull(store.snapshot()["genre"])
        assertEquals("\"happy\"", storage.scoped[SduiStateScope.PROFILE_PERSISTED]?.get("sdui.state.mood"))
    }

    // ------------------------------------------------------------- helper

    private fun binding(
        ref: String,
        scope: SduiStateScope = SduiStateScope.EPHEMERAL_SCREEN,
        initial: JsonElement? = null,
    ): SduiStateBinding = SduiStateBinding(ref = ref, scope = scope, initial = initial)
}
