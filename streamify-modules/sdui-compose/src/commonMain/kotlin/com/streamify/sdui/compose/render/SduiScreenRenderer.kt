/**
 * Screen renderer: the flat LazyColumn of sections keyed by sectionId, plus the overlay host
 * (bottom sheet / dialog). This is the module's top entry point — the app hosts
 * [SduiScreen] inside its chrome and wires [SduiOverlayHost] when a document declares an
 * overlay.
 */
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.streamify.sdui.compose.render

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.ports.SduiComposePorts
import com.streamify.sdui.contract.SduiOverlayDetent
import com.streamify.sdui.contract.SduiOverlayPresentation
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.runtime.SduiRuntime

/**
 * Renders a whole server-driven screen: one LazyColumn whose items are the document's flat
 * section list, keyed by `sectionId` with content type "sdui_section" (stable identity across
 * patches — the patch engine reorders/replaces sections by id, and LazyColumn diffs by key).
 * Sections flagged [com.streamify.sdui.contract.SduiSection.stickyHeader] additionally emit a
 * `stickyHeader` item (contentType "sdui_section_header") that pins the section title while the
 * section is visible; the section body then skips its inline title (the sticky slot owns it).
 * [com.streamify.sdui.contract.SduiSection.stickyFooter] has no LazyColumn equivalent — footer
 * nodes render inline as regular section content (documented limitation).
 *
 * The list state is remembered here and handed to the section renderer, which forwards it to
 * top-level hero headers (collapse math) and data-bound lists (scroll prefetch).
 */
@Composable
fun SduiScreen(
    runtime: SduiRuntime,
    ports: SduiComposePorts,
    clock: SduiClockPort,
    modifier: Modifier = Modifier,
) {
    val document by runtime.documentFlow.collectAsState()
    val context = remember(runtime, ports, clock) { SduiRenderContext(runtime, ports, clock) }
    val listState = rememberLazyListState()
    LazyColumn(state = listState, modifier = modifier) {
        var lazyItemIndex = 0
        for (index in document.sections.indices) {
            val section = document.sections[index]
            if (section.stickyHeader) {
                lazyItemIndex++
                stickyHeader(
                    key = "${section.sectionId}__sticky_header",
                    contentType = "sdui_section_header",
                ) {
                    SduiSectionTitle(section, context)
                }
            }
            val sectionItemIndex = lazyItemIndex++
            item(key = section.sectionId, contentType = "sdui_section") {
                SduiSection(section, index, listState, context, listItemIndex = sectionItemIndex)
            }
        }
    }
}

/**
 * Hosts the document's overlay when one is declared: BOTTOM_SHEET renders the overlay section
 * in a Material [ModalBottomSheet]; DIALOG renders it in a [BasicAlertDialog] surface. Both
 * honor [com.streamify.sdui.contract.SduiOverlaySpec.dismissible] — a non-dismissible overlay
 * swallows dismiss requests and disables nothing else (gestures simply cannot close it).
 * Renders nothing when the document has no overlay (or the overlay carries no section).
 */
@Composable
fun SduiOverlayHost(
    runtime: SduiRuntime,
    ports: SduiComposePorts,
    clock: SduiClockPort,
    onDismiss: () -> Unit,
) {
    val document by runtime.documentFlow.collectAsState()
    val overlay = document.overlay ?: return
    val section = overlay.section ?: return
    val context = remember(runtime, ports, clock) { SduiRenderContext(runtime, ports, clock) }
    val dismissRequest = { if (overlay.dismissible) onDismiss() }

    when (overlay.presentation) {
        SduiOverlayPresentation.BOTTOM_SHEET -> {
            val sheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = overlay.initialDetent == SduiOverlayDetent.EXPANDED,
                confirmValueChange = { target ->
                    overlay.dismissible || target != SheetValue.Hidden
                },
            )
            ModalBottomSheet(
                onDismissRequest = dismissRequest,
                sheetState = sheetState,
                properties = ModalBottomSheetProperties(
                    shouldDismissOnBackPress = overlay.dismissible,
                ),
            ) {
                SduiOverlaySectionContent(section, context)
            }
        }

        SduiOverlayPresentation.DIALOG ->
            BasicAlertDialog(onDismissRequest = dismissRequest) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    SduiOverlaySectionContent(section, context)
                }
            }
    }
}

/**
 * Overlay section body: title + children in a scrollable column with sheet/dialog padding.
 * No sticky headers, no list-state wiring inside overlays (they own their scroll container).
 */
@Composable
private fun SduiOverlaySectionContent(section: SduiSection, context: SduiRenderContext) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        SduiSectionTitle(section, context)
        for (childIndex in section.children.indices) {
            SduiNode(section.children[childIndex], context)
        }
    }
}
