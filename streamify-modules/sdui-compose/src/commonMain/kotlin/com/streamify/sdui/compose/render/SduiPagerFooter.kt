/**
 * The inline pager footer appended after a paginated data list: a loading row while a page is
 * in flight, a Retry action once a failure's backoff window has elapsed, nothing otherwise.
 * Identity is pinned by the caller through the README-mandated
 * `<sectionId>__pager_footer` key.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.logic.SduiFooterState
import com.streamify.sdui.compose.logic.footerState
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPaginationStatus
import com.streamify.sdui.core.pagination.SectionPaginationState
import kotlinx.coroutines.delay

/**
 * Inline pager footer for one section's data list.
 *
 * - [loadEpoch] is the owning renderer's load-counter: it changes after every load start/finish
 *   so this footer recomposes even when the outcome changed nothing else (e.g. a failed
 *   prefetch). It is intentionally a parameter — the value itself is not read.
 * - The backoff timer: while a failure is still inside its exponential backoff window, a
 *   LaunchedEffect waits out the remaining milliseconds (via [SduiRenderContext.clock]) and
 *   bumps a local clock read so the Retry action appears exactly when the pager accepts it.
 * - Labels ("Loading…", "Retry") are module-level fallback literals (English) — a diagnostics
 *   affordance; production surfaces should rely on server-authored empty/loading content where
 *   localization matters. Deviation noted in the module README.
 *
 * @param sectionId owning section id (test tag carrier).
 * @param pager the section's single-flight pagination actor.
 * @param context render context (clock source).
 * @param loadEpoch load-counter that forces recomposition on load lifecycle changes.
 * @param onLoadMore invokes one loadNext() attempt (the owning renderer appends on Loaded).
 */
@Composable
internal fun SduiPagerFooter(
    sectionId: String,
    pager: SectionPaginationState<Map<String, SduiValue>>,
    context: SduiRenderContext,
    loadEpoch: Int,
    onLoadMore: () -> Unit,
) {
    var nowMs by remember { mutableStateOf(context.clock.nowMs()) }
    val status = pager.status
    val failed = status as? SduiPaginationStatus.Failed
    if (failed != null && nowMs < failed.nextRetryAtMs) {
        LaunchedEffect(failed.nextRetryAtMs) {
            while (context.clock.nowMs() < failed.nextRetryAtMs) {
                delay((failed.nextRetryAtMs - context.clock.nowMs()).coerceAtLeast(1L))
            }
            nowMs = context.clock.nowMs()
        }
    }
    val canRetry = failed == null || nowMs >= failed.nextRetryAtMs

    when (val footer = footerState(status, canRetry)) {
        SduiFooterState.Hidden -> Unit
        is SduiFooterState.Loading -> {
            Row(
                modifier = Modifier
                    .testTag(sduiPagerFooterKey(sectionId))
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LinearProgressIndicator(modifier = Modifier.size(width = 48.dp, height = 3.dp))
                // Module fallback literal — see KDoc.
                Text(
                    text = "Loading…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        is SduiFooterState.Retry -> {
            if (footer.visible) {
                TextButton(
                    onClick = onLoadMore,
                    modifier = Modifier.testTag(sduiPagerFooterKey(sectionId)),
                ) {
                    // Module fallback literal — see KDoc.
                    Text(text = "Retry")
                }
            }
        }
    }
}
