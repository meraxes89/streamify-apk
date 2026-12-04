/**
 * Hybrid data renderers: LocalSlot (app-native slot with server fallback) and
 * LocalDataBoundList (app-provided items, server-authored item template, single-flight
 * generation-guarded pagination through the core pagination actor).
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.logic.shouldTriggerPrefetch
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPageResult
import com.streamify.sdui.core.pagination.SduiPaginationOutcome
import com.streamify.sdui.core.pagination.SectionPaginationState
import kotlinx.coroutines.launch

/**
 * Hybrid native slot: when the app's slot adapter provides content
 * ([com.streamify.sdui.compose.ports.SduiComposePorts.SduiLocalSlot] returns true) the slot is
 * done; otherwise the server-authored fallback tree renders. Loading/empty trees belong to the
 * adapter (it renders its own states); the fallback only covers "no adapter registered".
 */
@Composable
internal fun SduiLocalSlotNode(node: LocalSlot, context: SduiRenderContext, modifier: Modifier) {
    Box(modifier = Modifier.sduiNodeModifier(node.meta, modifier)) {
        val provided = context.ports.SduiLocalSlot(node, context)
        if (!provided) {
            SduiNodeList(node.fallback, context)
        }
    }
}

/**
 * The heart of the hybrid model: a data-bound list over a local source.
 *
 * Lifecycle: the pager ([SectionPaginationState], single-flight + generation-guarded) is
 * remembered per (section, sourceKey, pagination spec); the initial page loads through the same
 * actor (a fresh actor's first loadNext() IS page 1), so backoff/retry semantics are identical
 * for the initial and subsequent pages. A patch that changes the pagination spec or sourceKey
 * recreates the pager and re-seeds from page 1 (documented behavior).
 *
 * Item scope: each item's template renders under `context.withItem(item)` — `"item.<field>"`
 * state refs and text interpolation resolve against that item.
 *
 * Prefetch wiring (scroll-driven): with a host [listState] the renderer evaluates
 * [shouldTriggerPrefetch] over the host LazyColumn's visible window inside a [snapshotFlow] —
 * one page is loaded per trigger, and the effect re-arms on every item-count change. NOTE: the
 * hybrid model renders a section as ONE LazyColumn item, so per-item scroll offsets inside the
 * section are not observable; the trigger is therefore the host list's end-of-list signal
 * (last visible global index within prefetchDistance of the total item count), which keeps the
 * buffer warm for the section that currently owns the viewport bottom. Without [listState]
 * (or without [LocalDataBoundList.pagination]) pages load only via the footer's Retry.
 *
 * Footer: the inline footer (keyed `<sectionId>__pager_footer`) renders loading/retry states —
 * see [SduiPagerFooter]; [loadEpoch] forces its recomposition on load lifecycle changes.
 */
@Composable
fun SduiLocalDataBoundList(
    node: LocalDataBoundList,
    sectionId: String,
    context: SduiRenderContext,
    listState: LazyListState? = null,
    modifier: Modifier = Modifier,
) {
    val sourceKey = node.sourceKey
    val spec = node.pagination ?: SduiPaginationSpec(sourceKey = sourceKey)
    val pager = remember(sectionId, sourceKey, node.pagination) {
        SectionPaginationState(
            sectionId = sectionId,
            spec = spec,
            clock = context.clock,
            fetchPage = { page, _ ->
                context.ports.loadPage(sourceKey, page)
                    ?: SduiPageResult(emptyList(), hasMore = false)
            },
        )
    }
    var items by remember(sectionId, sourceKey, node.pagination) {
        mutableStateOf<List<Map<String, SduiValue>>>(emptyList())
    }
    var initialLoading by remember(sectionId, sourceKey, node.pagination) { mutableStateOf(true) }
    var loadEpoch by remember(sectionId, sourceKey, node.pagination) { mutableStateOf(0) }

    /** One single-flight load attempt: epoch++ before (Loading visible) and after (result
     *  visible), appending on Loaded. */
    suspend fun runLoad() {
        loadEpoch++
        when (val outcome = pager.loadNext()) {
            is SduiPaginationOutcome.Loaded -> items = items + outcome.newItems
            else -> Unit
        }
        loadEpoch++
    }

    // Initial page: a fresh pager's first loadNext() is page 1. Unknown sources (null from the
    // port) degrade to an empty, exhausted list — the empty content renders, no retry loop.
    LaunchedEffect(sectionId, sourceKey, node.pagination) {
        items = emptyList()
        initialLoading = true
        runLoad()
        initialLoading = false
    }

    // Scroll-driven prefetch: guard empty/unmeasured layouts, convert 0-based index to
    // 1-based position for shouldTriggerPrefetch, and keep collecting across retries.
    val pagination = node.pagination
    if (listState != null && pagination != null) {
        val prefetchDistance = pagination.prefetchDistance
        LaunchedEffect(listState, sectionId, sourceKey, node.pagination) {
            snapshotFlow {
                val totalItems = listState.layoutInfo.totalItemsCount
                val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                if (items.isEmpty() || totalItems <= 0 || lastVisibleIndex == null) {
                    false
                } else {
                    shouldTriggerPrefetch(
                        lastVisibleIndex = lastVisibleIndex + 1,
                        totalItems = totalItems,
                        prefetchDistance = prefetchDistance,
                    )
                }
            }.collect { shouldFetch ->
                if (shouldFetch && pager.canRetryNow()) runLoad()
            }
        }
    }

    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context),
    ) {
        when {
            initialLoading -> {
                if (node.loadingContent.isNotEmpty()) {
                    SduiNodeList(node.loadingContent, context)
                } else {
                    // Default initial loading affordance (no label — avoids a hardcoded string).
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            items.isEmpty() -> {
                if (node.emptyContent.isNotEmpty()) {
                    SduiNodeList(node.emptyContent, context)
                }
                // No default empty state: an empty source renders nothing but the footer
                // (which may offer Retry when the initial load failed).
            }

            else -> {
                items.forEachIndexed { index, item ->
                    val stableKey = (item["id"] as? SduiValue.Str)?.v ?: index
                    key(sectionId, sourceKey, stableKey) {
                        SduiNodeList(node.itemTemplate, context.withItem(item))
                    }
                }
            }
        }
        if (!initialLoading && pagination != null) {
            key(sduiPagerFooterKey(sectionId)) {
                SduiPagerFooter(
                    sectionId = sectionId,
                    pager = pager,
                    context = context,
                    loadEpoch = loadEpoch,
                    onLoadMore = { scope.launch { runLoad() } },
                )
            }
        }
    }
}
