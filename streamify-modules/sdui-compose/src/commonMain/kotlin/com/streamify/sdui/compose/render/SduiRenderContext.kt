/**
 * The render context: runtime + ports + clock + item scope, threaded through the whole render
 * tree. Pure (non-composable) resolution helpers live here; reactive state reads go through
 * [stateOf].
 */
package com.streamify.sdui.compose.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.streamify.sdui.compose.ports.SduiComposePorts
import com.streamify.sdui.contract.SduiMotionTier
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.runtime.SduiRuntime

/**
 * Per-screen render context handed to every renderer and port call.
 *
 * - [runtime] provides the document, text resolution and the state store.
 * - [ports] reaches app-owned widgets/adapters.
 * - [clock] is REQUIRED (non-optional) because pagination backoff needs a wall clock; the host
 *   already owns one for [SduiRuntime.create].
 * - Item scope: a context created via [withItem] resolves `"item.<field>"` refs and text
 *   interpolation against that item's value map (the store's own `asEvalScope(itemScope)`
 *   semantics), while all other refs read the screen store.
 *
 * The context is a plain class, cheap to copy; item-scoped copies are created inside keyed
 * item compositions, not per frame. The private [evaluator] is shared across copies (it is
 * stateless and reusable by contract).
 *
 * @property runtime the screen runtime.
 * @property ports app-provided rendering/data adapters.
 * @property clock wall clock for pagination backoff.
 */
class SduiRenderContext(
    val runtime: SduiRuntime,
    val ports: SduiComposePorts,
    val clock: SduiClockPort,
    internal val itemScope: Map<String, SduiValue>? = null,
    private val evaluator: SduiExprEvaluator = SduiExprEvaluator(),
) {

    /**
     * Null-safe text resolution: null (or unresolvable) becomes "" — renderers render an empty
     * string rather than crash on partial documents. Text is resolved against the item scope
     * when present so item-template interpolation ("{0}" over `item.title`) works. Subscribes
     * to store state changes when [text] references non-item dynamic state (e.g. [SduiText.Plural]
     * or format args).
     */
    @Composable
    fun resolveText(text: SduiText?): String {
        if (text == null) return ""
        if (textNeedsStateSubscription(text)) {
            observeStates()
        }
        return runtime.textResolver
            .resolve(
                text,
                runtime.locale,
                runtime.store().asEvalScope(itemScope),
                evaluator,
                runtime.currentDocument.tables,
            )
            .value
            ?: ""
    }

    private fun textNeedsStateSubscription(text: SduiText): Boolean = when (text) {
        is SduiText.Plural ->
            !(itemScope != null && text.countRef.startsWith(ITEM_REF_PREFIX)) || text.args.isNotEmpty()

        is SduiText.ResKey -> text.args.isNotEmpty()
        is SduiText.TableRef -> text.args.isNotEmpty()
        is SduiText.Literal,
        is SduiText.LocalizedMap,
        -> false
    }

    /**
     * Visibility gate for [node] (`SduiNodeMeta.visibleWhen`), evaluated with the same
     * fail-closed semantics as [SduiRuntime.isVisible] but against this context's item scope.
     * True when no predicate is set. Callers that need state-write reactivity subscribe with
     * [observeStates] first.
     */
    fun visible(node: SduiNode): Boolean =
        node.meta.visibleWhen?.let { evaluatePredicate(it) } ?: true

    /**
     * Evaluates [predicate] against the store snapshot (plus item scope). Predicates fail
     * closed: anything unresolvable is false — the evaluator's contract.
     */
    fun evaluatePredicate(predicate: SduiPredicate): Boolean =
        evaluator.evaluate(predicate, runtime.store().asEvalScope(itemScope))

    /**
     * Item-scoped copy used by data-bound list rendering: `"item.<field>"` refs (both direct
     * state reads and text interpolation) resolve against [item]; everything else is unchanged.
     */
    fun withItem(item: Map<String, SduiValue>): SduiRenderContext =
        SduiRenderContext(runtime, ports, clock, item, evaluator)

    /** Motion tier of the current document's chrome. */
    val motionTier: SduiMotionTier
        get() = runtime.currentDocument.chrome.motionTier

    /** True unless the chrome pins [SduiMotionTier.REDUCED] (battery saver / low-end tier). */
    val motionEnabled: Boolean
        get() = motionTier != SduiMotionTier.REDUCED
}

/**
 * Reactive state read for renderers: `"item.<field>"` refs resolve against the enclosing item
 * scope (immutable snapshot — no subscription needed); every other ref reads the store's
 * published [kotlinx.coroutines.flow.StateFlow] through [collectAsState], so reads recompose on
 * state writes. Multiple calls subscribe to the same shared flow — cheap.
 *
 * @return the current value, or null when the ref is unset.
 */
@Composable
fun SduiRenderContext.stateOf(ref: String): SduiValue? {
    val item = itemScope
    if (item != null && ref.startsWith(ITEM_REF_PREFIX)) {
        return item[ref.removePrefix(ITEM_REF_PREFIX)]
    }
    val states = runtime.store().states.collectAsState().value
    return states[ref]
}

/**
 * Subscribes the calling composable to the store's state flow so subsequent non-composable
 * reads (visibility predicates, `enabledWhen`) recompose when state changes. Only call this
 * when a predicate-driven branch actually depends on it — unconditional subscriptions would
 * recompose the whole tree on every write.
 */
@Composable
fun SduiRenderContext.observeStates() {
    runtime.store().states.collectAsState()
}

/**
 * README-mandated key of the inline pager footer item appended after a paginated
 * [com.streamify.sdui.contract.LocalDataBoundList]: `<sectionId>__pager_footer`. Stable across
 * recompositions so the footer's loading/retry row keeps its identity (and animations) while
 * items stream in. Public so app-side UI tests can target the footer node by the same key.
 */
fun sduiPagerFooterKey(sectionId: String): String = "${sectionId}__pager_footer"

/** Prefix of item-scope state refs inside data-bound list templates. */
private const val ITEM_REF_PREFIX: String = "item."
