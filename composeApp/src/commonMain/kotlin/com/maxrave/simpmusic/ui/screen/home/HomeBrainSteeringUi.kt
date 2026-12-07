package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.brain.api.ArousalNudge
import com.streamify.brain.api.FamiliarityNudge
import com.streamify.brain.api.SessionSteeringState
import com.streamify.brain.api.TrustRepairDirective
import com.streamify.brain.api.VocalNudge
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.brain_play_zero_effort
import simpmusic.composeapp.generated.resources.brain_repair_banner
import simpmusic.composeapp.generated.resources.brain_repair_keep_calmer
import simpmusic.composeapp.generated.resources.brain_repair_undo
import simpmusic.composeapp.generated.resources.brain_room_dj_banner
import simpmusic.composeapp.generated.resources.brain_room_dj_keep_private
import simpmusic.composeapp.generated.resources.brain_room_dj_toggle
import simpmusic.composeapp.generated.resources.brain_steer_calmer
import simpmusic.composeapp.generated.resources.brain_steer_more_discovery
import simpmusic.composeapp.generated.resources.brain_steer_more_familiar
import simpmusic.composeapp.generated.resources.brain_steer_no_lyrics
import simpmusic.composeapp.generated.resources.brain_steer_reset

/**
 * Single-row collaborative micro-steering strip (`<= 3` pills + optional Reset) with
 * `>= 48.dp` accessible touch targets and `>= 8.dp` spacing.
 */
@Composable
fun HomeSteeringStrip(
    steering: SessionSteeringState,
    vocalShieldActive: Boolean,
    showPrimaryZeroEffortPlay: Boolean,
    onPrimaryPlayClick: () -> Unit,
    onFamiliarityToggle: (FamiliarityNudge) -> Unit,
    onCalmerToggle: () -> Unit,
    onVocalToggle: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showPrimaryZeroEffortPlay) {
            Button(
                onClick = onPrimaryPlayClick,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(Res.string.brain_play_zero_effort))
            }
        }
        FilterChip(
            selected = steering.familiarity == FamiliarityNudge.MORE_FAMILIAR,
            onClick = {
                val next = if (steering.familiarity == FamiliarityNudge.MORE_FAMILIAR) {
                    FamiliarityNudge.NEUTRAL
                } else {
                    FamiliarityNudge.MORE_FAMILIAR
                }
                onFamiliarityToggle(next)
            },
            label = { Text(stringResource(Res.string.brain_steer_more_familiar), maxLines = 1) },
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        )
        FilterChip(
            selected = steering.familiarity == FamiliarityNudge.MORE_DISCOVERY,
            onClick = {
                val next = if (steering.familiarity == FamiliarityNudge.MORE_DISCOVERY) {
                    FamiliarityNudge.NEUTRAL
                } else {
                    FamiliarityNudge.MORE_DISCOVERY
                }
                onFamiliarityToggle(next)
            },
            label = { Text(stringResource(Res.string.brain_steer_more_discovery), maxLines = 1) },
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        )
        if (vocalShieldActive || steering.vocal == VocalNudge.LYRIC_FREE_ONLY) {
            FilterChip(
                selected = steering.vocal == VocalNudge.LYRIC_FREE_ONLY || vocalShieldActive,
                onClick = onVocalToggle,
                label = { Text(stringResource(Res.string.brain_steer_no_lyrics), maxLines = 1) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            )
        } else {
            FilterChip(
                selected = steering.arousal == ArousalNudge.CALMER,
                onClick = onCalmerToggle,
                label = { Text(stringResource(Res.string.brain_steer_calmer), maxLines = 1) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            )
        }
        if (!steering.isDefault) {
            TextButton(
                onClick = onReset,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(Res.string.brain_steer_reset))
            }
        }
    }
}

@Composable
fun RoomDjContextualBanner(
    roomDjActive: Boolean,
    onToggleRoomDj: (Boolean) -> Unit,
    onKeepPrivate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        tonalElevation = 2.dp,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.brain_room_dj_banner),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = { onToggleRoomDj(!roomDjActive) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(Res.string.brain_room_dj_toggle))
            }
            TextButton(
                onClick = onKeepPrivate,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(Res.string.brain_room_dj_keep_private))
            }
        }
    }
}

@Composable
fun TrustRepairBannerPill(
    directive: TrustRepairDirective,
    onKeepCalmer: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        tonalElevation = 3.dp,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.brain_repair_banner),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AssistChip(
                onClick = onKeepCalmer,
                label = { Text(stringResource(Res.string.brain_repair_keep_calmer)) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            )
            TextButton(
                onClick = onUndo,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(Res.string.brain_repair_undo))
            }
        }
    }
}
