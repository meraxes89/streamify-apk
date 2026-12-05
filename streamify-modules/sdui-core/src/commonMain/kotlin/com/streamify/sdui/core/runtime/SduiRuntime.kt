/**
 * Thin integration seam for one server-driven screen: a hydrated state store, materialized
 * experiments, visibility/text resolution and patch application over the pure collaborators.
 */
package com.streamify.sdui.core.runtime

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.contract.SduiExperimentSpec
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiPatch
import com.streamify.sdui.contract.SduiPatchDocument
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.experiment.SduiExperimentBucketer
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.patch.SduiPatchEngine
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiStringResPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.state.SduiRuntimeStore
import com.streamify.sdui.core.text.SduiTextResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Runtime seam for one screen instance. This class is deliberately thin: every behavior lives
 * in the injected pure collaborators (the [SduiRuntimeStore], [SduiTextResolver],
 * [SduiExprEvaluator], [SduiPatchEngine] and `SduiValidator`) and the runtime only wires them
 * together — hydrate, materialize experiments, evaluate, resolve and republish the document.
 *
 * Revision flow: the runtime starts from the create-time document; every applied patch keeps
 * the base revision (the SERVER bumps the revision in the next full bundle, which is why
 * consecutive patches chain against the same revision); a patch whose baseRevision mismatches
 * is rejected by the engine (PATCH_REVISION_MISMATCH) and the caller refetches.
 *
 * @property shell shell configuration captured at creation — the policy every patch is
 * validated against ([SduiPatchEngine.apply] receives it from here).
 * @property textResolver the stateless text resolver shared with the renderer.
 * @property locale active BCP-47 locale for text resolution.
 */
class SduiRuntime private constructor(
    document: SduiScreenDocument,
    private val shell: ShellConfig,
    val textResolver: SduiTextResolver,
    private val evaluator: SduiExprEvaluator,
    val locale: String,
    private val telemetry: SduiTelemetryPort,
    private val clock: SduiClockPort,
    private val store: SduiRuntimeStore,
) {

    private val _documentFlow = MutableStateFlow(document)

    /** Current document; every change republishes [documentFlow]. */
    var currentDocument: SduiScreenDocument
        get() = _documentFlow.value
        private set(value) {
            _documentFlow.value = value
        }

    /** Hot document stream; collectors re-render on every applied patch. */
    val documentFlow: StateFlow<SduiScreenDocument> get() = _documentFlow

    /**
     * The screen's runtime state store — hydrated at creation, and the dispatch surface for
     * [SduiPatch.UpdateState] and `SduiAction.SetState` writes; the renderer reads it through
     * [com.streamify.sdui.core.state.SduiRuntimeStore.states] / `asEvalScope`.
     */
    fun store(): SduiRuntimeStore = store

    /**
     * Visibility gate for [node]: `SduiNodeMeta.visibleWhen` evaluated against the store
     * snapshot, true when absent. Throws [IllegalStateException] only for over-deep predicates
     * — validator-rejected documents never reach the runtime (defense in depth).
     */
    fun isVisible(node: SduiNode): Boolean =
        node.meta.visibleWhen?.let { evaluator.evaluate(it, store.asEvalScope()) } ?: true

    /**
     * Resolves [text] for the active locale against the store snapshot and the current
     * document's tables; null means unresolvable — the renderer shows its fallback.
     */
    fun resolveText(text: SduiText): String? =
        textResolver.resolve(text, locale, store.asEvalScope(), evaluator, currentDocument.tables).value

    /**
     * Validates and applies [patchDocument] through [patchEngine] against the create-time
     * [shell]: on [SduiPatchEngine.SduiPatchOutcome.Applied], UpdateState entries are routed
     * through [SduiRuntimeStore.applyUpdates] FIRST (flow collectors then observe the new
     * document with its state already updated) and the structural result is published to
     * [documentFlow]. Rejections pass through untouched. Patch application is not internally
     * serialized — the bundle delivery pipeline is the single writer per screen.
     */
    suspend fun applyPatch(
        patchDocument: SduiPatchDocument,
        patchEngine: SduiPatchEngine,
    ): SduiPatchEngine.SduiPatchOutcome {
        val base = currentDocument
        return when (val outcome = patchEngine.apply(base, patchDocument, shell)) {
            is SduiPatchEngine.SduiPatchOutcome.Rejected -> outcome
            is SduiPatchEngine.SduiPatchOutcome.Applied -> {
                for (patch in outcome.applied) {
                    if (patch is SduiPatch.UpdateState) {
                        store.applyUpdates(patch.updates)
                    }
                }
                currentDocument = outcome.document
                outcome
            }
        }
    }

    companion object {
        /**
         * Builds a runtime for [document]: hydrates the store from the document's state
         * bindings, then materializes every experiment as the state ref "exp.&lt;name&gt;".
         *
         * Experiment stickiness, in precedence order: an existing in-memory value (a declared
         * binding), then the variant persisted under the "sdui.state.exp.&lt;name&gt;"
         * DEVICE_PERSISTED key (cross-session stickiness, the store's key convention), then a
         * fresh deterministic assignment through [SduiExperimentBucketer] (emitting an
         * EXPERIMENT_ASSIGNED/INFO event). The active variant is always re-persisted.
         * Unassignable experiments (no positive-weight variant — validator-rejected documents
         * only) are skipped with a WARN diagnostic instead of crashing screen creation.
         */
        suspend fun create(
            document: SduiScreenDocument,
            shell: ShellConfig,
            storage: SduiStoragePort,
            stringRes: SduiStringResPort,
            telemetry: SduiTelemetryPort,
            clock: SduiClockPort,
            locale: String,
            subjectKey: String? = null,
        ): SduiRuntime {
            val store = SduiRuntimeStore(storage)
            store.hydrate(document.state)
            val resolver = SduiTextResolver(stringRes)
            val evaluator = SduiExprEvaluator()
            val bucketer = SduiExperimentBucketer()
            val subject = subjectKey ?: ANONYMOUS_SUBJECT
            for (index in document.experiments.indices) {
                val experiment = document.experiments[index]
                val ref = "$EXPERIMENT_PREFIX${experiment.name}"
                val variant = (store.snapshot()[ref] as? SduiValue.Str)?.s
                    ?: decodePersistedVariant(
                        storage.read(SduiStateScope.DEVICE_PERSISTED, persistedKey(ref)),
                    )
                    ?: assignFreshVariant(bucketer, experiment, subject, document.screenId, telemetry)
                    ?: continue
                store.set(ref, SduiValue.Str(variant))
                storage.write(SduiStateScope.DEVICE_PERSISTED, persistedKey(ref), encodePersistedVariant(variant))
            }
            return SduiRuntime(
                document = document,
                shell = shell,
                textResolver = resolver,
                evaluator = evaluator,
                locale = locale,
                telemetry = telemetry,
                clock = clock,
                store = store,
            )
        }

        // ---------------------------------------------------------- private helpers

        /**
         * Fresh deterministic assignment; null (with a WARN diagnostic) when the experiment
         * has no assignable variant.
         */
        private fun assignFreshVariant(
            bucketer: SduiExperimentBucketer,
            experiment: SduiExperimentSpec,
            subject: String,
            screenId: String,
            telemetry: SduiTelemetryPort,
        ): String? = try {
            val variant = bucketer.assign(experiment, subject).variant
            telemetry.emit(
                SduiDiagnosticEvent(
                    type = SduiDiagnosticEventType.EXPERIMENT_ASSIGNED,
                    severity = SduiDiagnosticSeverity.INFO,
                    screenId = screenId,
                    message = "Experiment variant assigned",
                    details = mapOf(
                        "experiment" to experiment.name,
                        "variant" to variant,
                        "subjectKey" to subject,
                    ),
                ),
            )
            variant
        } catch (e: IllegalArgumentException) {
            telemetry.emit(
                SduiDiagnosticEvent(
                    type = SduiDiagnosticEventType.VALIDATION_FAILED,
                    severity = SduiDiagnosticSeverity.WARN,
                    screenId = screenId,
                    message = "Experiment has no assignable variant",
                    details = mapOf(
                        "experiment" to experiment.name,
                        "reason" to (e.message ?: "invalid variants"),
                    ),
                ),
            )
            null
        }

        /** Same key convention as the runtime store's persisted bindings. */
        private fun persistedKey(ref: String): String = "sdui.state.$ref"

        private fun encodePersistedVariant(variant: String): String =
            SduiContractJson.json.encodeToString(JsonElement.serializer(), JsonPrimitive(variant))

        private fun decodePersistedVariant(raw: String?): String? {
            if (raw == null) return null
            return try {
                (SduiContractJson.json.parseToJsonElement(raw) as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
            } catch (e: Exception) {
                null // corrupted persisted variant: fall through to a fresh assignment
            }
        }

        private const val EXPERIMENT_PREFIX: String = "exp."
        private const val ANONYMOUS_SUBJECT: String = "anonymous"
    }
}
