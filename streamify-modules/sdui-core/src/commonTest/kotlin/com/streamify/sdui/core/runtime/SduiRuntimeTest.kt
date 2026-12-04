/**
 * Tests for [SduiRuntime]: create-time state hydration and experiment materialization
 * (deterministic bucketing, cross-session stickiness, in-memory precedence, unassignable
 * experiments), visibility gating and text resolution against the live store, and patch
 * application (structure + UpdateState routing + flow republishing; rejection leaving the
 * document and state untouched).
 */
package com.streamify.sdui.core.runtime

import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.contract.SduiExperimentSpec
import com.streamify.sdui.contract.SduiExperimentVariant
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiNodeMeta
import com.streamify.sdui.contract.SduiPatch
import com.streamify.sdui.contract.SduiPatchDocument
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.core.experiment.SduiExperimentBucketer
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeStoragePort
import com.streamify.sdui.core.fakes.FakeStringResPort
import com.streamify.sdui.core.fakes.RecordingTelemetryPort
import com.streamify.sdui.core.patch.SduiPatchEngine
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SduiRuntimeTest {

    /** Per-test fake bundle plus the create() wiring under test. */
    private class Rig(
        val storage: FakeStoragePort = FakeStoragePort(),
        val stringRes: FakeStringResPort = FakeStringResPort(),
        val telemetry: RecordingTelemetryPort = RecordingTelemetryPort(),
        val clock: FakeClock = FakeClock(),
    ) {
        suspend fun create(
            document: SduiScreenDocument,
            locale: String = "en-US",
            subjectKey: String? = null,
        ): SduiRuntime = SduiRuntime.create(
            document = document,
            shell = ShellConfig(),
            storage = storage,
            stringRes = stringRes,
            telemetry = telemetry,
            clock = clock,
            locale = locale,
            subjectKey = subjectKey,
        )
    }

    private fun document(
        state: List<SduiStateBinding> = emptyList(),
        experiments: List<SduiExperimentSpec> = emptyList(),
        sections: List<SduiSection> = emptyList(),
    ): SduiScreenDocument = SduiScreenDocument(
        schemaVersion = 1,
        screenId = "home",
        revision = 4,
        state = state,
        experiments = experiments,
        sections = sections,
    )

    private fun patch(vararg patches: SduiPatch, baseRevision: Int = 4): SduiPatchDocument =
        SduiPatchDocument(screenId = "home", baseRevision = baseRevision, patches = patches.toList())

    private val patchEngine = SduiPatchEngine(SduiValidator())

    // ------------------------------------------------------------- create: state & experiments

    @Test
    fun `create hydrates the declared state bindings`() = runTest {
        val rig = Rig()

        val runtime = rig.create(
            document(state = listOf(SduiStateBinding(ref = "greeting", initial = JsonPrimitive("hello")))),
        )

        assertEquals(SduiValue.Str("hello"), runtime.store().snapshot()["greeting"])
    }

    @Test
    fun `create materializes experiments through the deterministic bucketer`() = runTest {
        val rig = Rig()
        val experiment = SduiExperimentSpec(
            name = "home_hero",
            variants = listOf(SduiExperimentVariant("control", 1), SduiExperimentVariant("treatment", 3)),
        )

        val runtime = rig.create(document(experiments = listOf(experiment)), subjectKey = "user-42")

        val expected = SduiExperimentBucketer().assign(experiment, "user-42").variant
        assertEquals(SduiValue.Str(expected), runtime.store().snapshot()["exp.home_hero"])
        val assigned = rig.telemetry.events.singleOrNull { it.type == SduiDiagnosticEventType.EXPERIMENT_ASSIGNED }
        assertNotNull(assigned, "a fresh assignment emits EXPERIMENT_ASSIGNED")
        assertEquals(
            mapOf("experiment" to "home_hero", "variant" to expected, "subjectKey" to "user-42"),
            assigned.details,
        )
        // the active variant is re-persisted under the store's key convention
        assertEquals("\"$expected\"", rig.storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.exp.home_hero"))
    }

    @Test
    fun `a persisted experiment variant sticks without a new assignment`() = runTest {
        val rig = Rig()
        rig.storage.write(SduiStateScope.DEVICE_PERSISTED, "sdui.state.exp.home_hero", "\"b\"")
        val experiment = SduiExperimentSpec(
            name = "home_hero",
            variants = listOf(SduiExperimentVariant("a", 1), SduiExperimentVariant("b", 1)),
        )

        val runtime = rig.create(document(experiments = listOf(experiment)), subjectKey = "user-42")

        assertEquals(SduiValue.Str("b"), runtime.store().snapshot()["exp.home_hero"], "the persisted variant wins over a fresh assignment")
        assertNull(
            rig.telemetry.events.singleOrNull { it.type == SduiDiagnosticEventType.EXPERIMENT_ASSIGNED },
            "no EXPERIMENT_ASSIGNED is emitted for a sticky variant",
        )
        assertEquals("\"b\"", rig.storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.exp.home_hero"), "the sticky variant is re-persisted")
    }

    @Test
    fun `a declared binding takes precedence over a persisted variant`() = runTest {
        val rig = Rig()
        rig.storage.write(SduiStateScope.DEVICE_PERSISTED, "sdui.state.exp.home_hero", "\"b\"")
        val experiment = SduiExperimentSpec(
            name = "home_hero",
            variants = listOf(SduiExperimentVariant("a", 1), SduiExperimentVariant("b", 1)),
        )
        // the document declares the experiment ref itself: the hydrated in-memory value wins
        val declaring = document(
            state = listOf(SduiStateBinding(ref = "exp.home_hero", initial = JsonPrimitive("a"))),
            experiments = listOf(experiment),
        )

        val runtime = rig.create(declaring, subjectKey = "user-42")

        assertEquals(SduiValue.Str("a"), runtime.store().snapshot()["exp.home_hero"], "an in-memory binding beats the persisted variant")
        assertNull(rig.telemetry.events.singleOrNull { it.type == SduiDiagnosticEventType.EXPERIMENT_ASSIGNED })
        assertEquals("\"a\"", rig.storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.state.exp.home_hero"), "the winning variant overwrites the persisted one")
    }

    @Test
    fun `an unassignable experiment is skipped with a WARN diagnostic`() = runTest {
        val rig = Rig()
        val dead = SduiExperimentSpec(
            name = "dead_exp",
            variants = listOf(SduiExperimentVariant("a", 0), SduiExperimentVariant("b", 0)),
        )

        val runtime = rig.create(document(experiments = listOf(dead))) // must not crash

        assertNull(runtime.store().snapshot()["exp.dead_exp"], "no variant is materialized")
        val warning = rig.telemetry.events.single()
        // PIN: the skip is reported as VALIDATION_FAILED/WARN with the "no assignable variant"
        // message (see SduiRuntime.create) — creation survives a validator-rejected experiment.
        assertEquals(SduiDiagnosticEventType.VALIDATION_FAILED, warning.type)
        assertEquals(SduiDiagnosticSeverity.WARN, warning.severity)
        assertEquals("Experiment has no assignable variant", warning.message)
        assertEquals("dead_exp", warning.details["experiment"])
    }

    // ------------------------------------------------------------- visibility & text

    @Test
    fun `isVisible gates on visibleWhen against the live store`() = runTest {
        val rig = Rig()
        val visibleWhen = SduiPredicate.Compare(SduiExpr.StateRef("vip"), SduiCompareOp.EQ, SduiExpr.BoolLit(true))
        val gated = Spacer(meta = SduiNodeMeta(visibleWhen = visibleWhen))
        val plain = Spacer()

        val runtime = rig.create(document(state = listOf(SduiStateBinding(ref = "vip", initial = JsonPrimitive(false)))))

        assertTrue(runtime.isVisible(plain), "no visibleWhen means always visible")
        assertFalse(runtime.isVisible(gated), "vip is false right after hydration")
        runtime.store().set("vip", SduiValue.Bool(true))
        assertTrue(runtime.isVisible(gated), "visibility re-evaluates against the updated store")
    }

    @Test
    fun `resolveText routes ResKey through the string port and passes Literal verbatim`() = runTest {
        val rig = Rig()
        rig.stringRes.table["en-US|greeting"] = "Hello"
        val runtime = rig.create(document(), locale = "en-US")

        assertEquals("Hello", runtime.resolveText(SduiText.ResKey("greeting")))
        assertEquals("plain", runtime.resolveText(SduiText.Literal("plain")))
        assertEquals(
            listOf(Triple("greeting", "en-US", emptyList<String>())),
            rig.stringRes.calls,
            "Literal resolution never reaches the string port",
        )
    }

    @Test
    fun `resolveText sees store updates through the exposed store`() = runTest {
        val rig = Rig()
        rig.stringRes.table["en-US|shout"] = "Yo {0}"
        val runtime = rig.create(
            document(state = listOf(SduiStateBinding(ref = "name", initial = JsonPrimitive("bob")))),
            locale = "en-US",
        )
        val shout = SduiText.ResKey("shout", args = listOf(SduiExpr.StateRef("name")))

        runtime.resolveText(shout)
        assertEquals(listOf("\u2068bob\u2069"), rig.stringRes.calls.single().third, "args are bidi-isolated display strings")

        runtime.store().set("name", SduiValue.Str("alice"))
        runtime.resolveText(shout)
        assertEquals(listOf("\u2068alice\u2069"), rig.stringRes.calls.last().third, "the next resolution reads the updated state")
    }

    // ------------------------------------------------------------- patch application

    @Test
    fun `documentFlow starts at the create-time document`() = runTest {
        val rig = Rig()
        val doc = document(sections = listOf(SduiSection(sectionId = "hero")))

        val runtime = rig.create(doc)

        assertEquals(doc, runtime.documentFlow.value)
        assertEquals(doc, runtime.currentDocument)
    }

    @Test
    fun `applyPatch applies structure, routes UpdateState and republishes the flow`() = runTest {
        val rig = Rig()
        val runtime = rig.create(
            document(
                state = listOf(SduiStateBinding(ref = "count", initial = JsonPrimitive(0))),
                sections = listOf(SduiSection(sectionId = "s1")),
            ),
        )
        val emissions = mutableListOf<SduiScreenDocument>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { runtime.documentFlow.take(2).toList(emissions) }

        val outcome = runtime.applyPatch(
            patch(
                SduiPatch.InsertAfter("s1", listOf(SduiSection(sectionId = "s2"))),
                SduiPatch.UpdateState(mapOf("count" to JsonPrimitive(5))),
            ),
            patchEngine,
        )

        assertTrue(outcome is SduiPatchEngine.SduiPatchOutcome.Applied)
        advanceUntilIdle()
        collector.join()
        assertEquals(2, emissions.size, "the flow republishes: initial value + patched document")
        assertEquals(listOf("s1", "s2"), emissions[1].sections.map { it.sectionId })
        assertEquals(emissions[1], runtime.currentDocument)
        assertEquals(SduiValue.IntNum(5), runtime.store().snapshot()["count"], "UpdateState is routed into the runtime store")
    }

    @Test
    fun `a rejected patch leaves the document and the state untouched`() = runTest {
        val rig = Rig()
        val runtime = rig.create(
            document(
                state = listOf(SduiStateBinding(ref = "count", initial = JsonPrimitive(0))),
                sections = listOf(SduiSection(sectionId = "s1")),
            ),
        )
        val initial = runtime.currentDocument

        val outcome = runtime.applyPatch(
            patch(SduiPatch.UpdateState(mapOf("count" to JsonPrimitive(5))), baseRevision = 99),
            patchEngine,
        )

        assertTrue(outcome is SduiPatchEngine.SduiPatchOutcome.Rejected, "the stale baseRevision is rejected")
        assertEquals(initial, runtime.currentDocument, "the document is unchanged")
        assertEquals(SduiValue.IntNum(0), runtime.store().snapshot()["count"], "a rejected UpdateState never reaches the store")
    }
}
