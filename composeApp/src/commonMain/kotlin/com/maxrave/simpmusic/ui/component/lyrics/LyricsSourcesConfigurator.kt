package com.maxrave.simpmusic.ui.component.lyrics

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.maxrave.simpmusic.data.lyrics.LyricsLadderSettings
import com.maxrave.simpmusic.data.lyrics.LyricsSource
import com.maxrave.simpmusic.ui.icon.DragHandle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.prioritize_syllable_sync
import simpmusic.composeapp.generated.resources.prioritize_syllable_sync_subtitle

/** [order] with [source] moved to [targetIndex] (clamped); unchanged when already there. */
internal fun movedSource(
    order: List<LyricsSource>,
    source: LyricsSource,
    targetIndex: Int,
): List<LyricsSource> {
    val from = order.indexOf(source)
    if (from < 0) return order
    val to = targetIndex.coerceIn(order.indices)
    if (to == from) return order
    val result = order.toMutableList()
    result.removeAt(from)
    result.add(to, source)
    return result
}

/**
 * Enables, disables, and reorders the ladder's sources.
 *
 * Priority and participation are independent controls: unticking a source
 * removes it from the race without forgetting where it stood, and dragging
 * only changes the order. The last enabled source cannot be unticked — a
 * ladder of nothing is just no lyrics. Changes commit on toggle and on
 * drag end; a cancelled drag restores the order it started from.
 */
@Composable
internal fun LyricsSourcesConfigurator(
    settings: LyricsLadderSettings,
    onSettingsChange: (LyricsLadderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    var liveOrder by remember(settings) { mutableStateOf(LyricsSource.ordered(settings.order)) }
    var enabled by remember(settings) { mutableStateOf(settings.enabledSources) }
    var prioritize by remember(settings) { mutableStateOf(settings.prioritizeSyllableSync) }

    val latestOrder by rememberUpdatedState(liveOrder)
    var draggingSource by remember { mutableStateOf<LyricsSource?>(null) }
    var dragOffsetPx by remember { mutableStateOf(0f) }
    var orderAtDragStart by remember { mutableStateOf<List<LyricsSource>>(emptyList()) }
    var rowHeightPx by remember { mutableIntStateOf(0) }

    fun commit() {
        onSettingsChange(
            LyricsLadderSettings(
                enabledSources = enabled,
                order = liveOrder,
                prioritizeSyllableSync = prioritize,
            ),
        )
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState(), enabled = draggingSource == null)
                .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(Res.string.prioritize_syllable_sync),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(Res.string.prioritize_syllable_sync_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = prioritize,
                onCheckedChange = { checked ->
                    prioritize = checked
                    commit()
                },
            )
        }

        liveOrder.forEachIndexed { _, source ->
            key(source) {
                val isDragging = draggingSource == source
                val isEnabled = source in enabled
                val canDisable = enabled.size > 1
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coordinates ->
                                if (rowHeightPx == 0) rowHeightPx = coordinates.size.height
                            }.zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer { translationY = if (isDragging) dragOffsetPx else 0f }
                            .padding(vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.DragHandle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier.pointerInput(source) {
                                detectDragGestures(
                                    onDragStart = {
                                        draggingSource = source
                                        orderAtDragStart = latestOrder
                                        dragOffsetPx = 0f
                                    },
                                    onDragEnd = {
                                        draggingSource = null
                                        dragOffsetPx = 0f
                                        commit()
                                    },
                                    onDragCancel = {
                                        liveOrder = orderAtDragStart
                                        draggingSource = null
                                        dragOffsetPx = 0f
                                    },
                                ) { change, amount ->
                                    change.consume()
                                    dragOffsetPx += amount.y
                                    val rowHeight = rowHeightPx.coerceAtLeast(1).toFloat()
                                    // Swap once the drag passes most of a row, and carry
                                    // the remainder so one long drag walks row by row.
                                    // Read through latestOrder: keying the gesture on the
                                    // order would restart it at the first swap.
                                    while (dragOffsetPx > rowHeight * 0.6f) {
                                        val index = latestOrder.indexOf(source)
                                        if (index < 0 || index >= latestOrder.lastIndex) break
                                        liveOrder = movedSource(latestOrder, source, index + 1)
                                        dragOffsetPx -= rowHeight
                                    }
                                    while (dragOffsetPx < -rowHeight * 0.6f) {
                                        val index = latestOrder.indexOf(source)
                                        if (index <= 0) break
                                        liveOrder = movedSource(latestOrder, source, index - 1)
                                        dragOffsetPx += rowHeight
                                    }
                                }
                            },
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = source.label,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = source.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = isEnabled,
                        enabled = isEnabled.not() || canDisable,
                        onCheckedChange = { checked ->
                            enabled =
                                if (checked) {
                                    enabled + source
                                } else if (canDisable) {
                                    enabled - source
                                } else {
                                    enabled
                                }
                            commit()
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}