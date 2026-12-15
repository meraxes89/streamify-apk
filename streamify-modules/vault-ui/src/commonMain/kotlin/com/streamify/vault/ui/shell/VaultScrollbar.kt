package com.streamify.vault.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.util.VaultScrollbarThumb
import com.streamify.vault.ui.util.vaultScrollbarDragTargetIndex
import com.streamify.vault.ui.util.vaultScrollbarThumb
import kotlinx.coroutines.launch

/**
 * Cross-platform vertical scrollbars (commonMain — no desktop-only foundation
 * scrollbar dependency). Thumb geometry comes from `VaultScrollbarMath`;
 * dragging the thumb scrolls by index. No-op rendering when content fits.
 */
@Composable
fun VaultListScrollbar(
    state: LazyListState,
    totalItems: Int,
    modifier: Modifier = Modifier,
) {
    val thumb =
        vaultScrollbarThumb(
            totalItems = totalItems,
            firstVisibleIndex = state.firstVisibleItemIndex,
            visibleCount = state.layoutInfo.visibleItemsInfo.size,
        )
    VaultScrollbarChrome(
        thumb = thumb,
        totalItems = totalItems,
        firstVisibleIndex = { state.firstVisibleItemIndex },
        scrollToIndex = { index -> state.scrollToItem(index) },
        modifier = modifier,
    )
}

@Composable
fun VaultGridScrollbar(
    state: LazyGridState,
    totalItems: Int,
    modifier: Modifier = Modifier,
) {
    val thumb =
        vaultScrollbarThumb(
            totalItems = totalItems,
            firstVisibleIndex = state.firstVisibleItemIndex,
            visibleCount = state.layoutInfo.visibleItemsInfo.size,
        )
    VaultScrollbarChrome(
        thumb = thumb,
        totalItems = totalItems,
        firstVisibleIndex = { state.firstVisibleItemIndex },
        scrollToIndex = { index -> state.scrollToItem(index) },
        modifier = modifier,
    )
}

@Composable
private fun VaultScrollbarChrome(
    thumb: VaultScrollbarThumb?,
    totalItems: Int,
    firstVisibleIndex: () -> Int,
    scrollToIndex: suspend (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (thumb == null) return
    val scope = rememberCoroutineScope()
    BoxWithConstraints(
        modifier =
            modifier
                .width(VaultDimens.md)
                .fillMaxHeight()
                .semantics {
                    contentDescription = "Scrollbar"
                    stateDescription = "Showing item ${firstVisibleIndex() + 1} of $totalItems"
                }.pointerInput(totalItems) {
                    awaitPointerEventScope {
                        var startIndex = -1
                        var startY = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            when (event.type) {
                                PointerEventType.Press -> {
                                    startIndex = firstVisibleIndex()
                                    startY = change.position.y
                                }
                                PointerEventType.Move -> {
                                    val trackHeightPx = size.height.toFloat()
                                    if (change.pressed && startIndex >= 0 && trackHeightPx > 0f) {
                                        val deltaFraction = (change.position.y - startY) / trackHeightPx
                                        val target =
                                            vaultScrollbarDragTargetIndex(
                                                startIndex = startIndex,
                                                dragDeltaFraction = deltaFraction,
                                                totalItems = totalItems,
                                            )
                                        // awaitPointerEventScope is a restricted scope:
                                        // hop to the composable scope instead of
                                        // suspending scrollToItem inline.
                                        scope.launch { scrollToIndex(target) }
                                    }
                                }
                                PointerEventType.Release -> {
                                    startIndex = -1
                                }
                                else -> {
                                    Unit
                                }
                            }
                        }
                    }
                },
    ) {
        Box(
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (maxHeight * thumb.offsetFraction))
                    .width(6.dp)
                    .height(maxHeight * thumb.sizeFraction)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
        )
    }
}

/** Faint track behind the thumb so the scroll affordance reads at rest. */
@Composable
fun VaultScrollbarTrack(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier
                .width(VaultDimens.md)
                .fillMaxHeight()
                .background(Color.Transparent),
    )
}