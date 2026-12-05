/**
 * Section renderer: the flat section slice — optional title heading plus the section's node
 * tree, with the LazyColumn-state wiring handed to top-level hero headers and data-bound lists.
 * Sticky handling lives at screen level (LazyColumn stickyHeader); the section itself renders
 * plain content.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.sdui.contract.HeroCollapseHeader
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.SduiSection

/**
 * Renders one section: title (skipped when the screen pins it as a sticky header — the sticky
 * slot owns the title in that case) and children. Top-level [HeroCollapseHeader] and
 * [LocalDataBoundList] children receive the owning [listState] (hero collapse math + scroll
 * prefetch); nested occurrences render static (KDoc'd in their renderers).
 *
 * [index] is the section's position in the document (reserved for trigger/telemetry wiring;
 * currently informational).
 */
@Composable
fun SduiSection(
    section: SduiSection,
    index: Int,
    listState: LazyListState?,
    context: SduiRenderContext,
    listItemIndex: Int = index,
) {
    if (!section.stickyHeader) {
        SduiSectionTitle(section, context)
    }
    val children = section.children
    for (childIndex in children.indices) {
        val child = children[childIndex]
        when (child) {
            is HeroCollapseHeader ->
                SduiHeroCollapseHeaderNode(child, context, listState, Modifier, itemIndex = listItemIndex)

            is LocalDataBoundList ->
                SduiLocalDataBoundList(child, section.sectionId, context, listState)

            else -> SduiNode(child, context)
        }
    }
}

/**
 * Section title heading: TITLE_LARGE typography with the heading semantics (screen-reader
 * section navigation) on an opaque surface so it stays legible when pinned as a sticky header.
 */
@Composable
internal fun SduiSectionTitle(section: SduiSection, context: SduiRenderContext) {
    val title = section.title ?: return
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .sduiInteractive(section.a11y, context),
        color = MaterialTheme.colorScheme.background,
    ) {
        Text(
            text = context.resolveText(title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .semantics { heading() },
        )
    }
}
