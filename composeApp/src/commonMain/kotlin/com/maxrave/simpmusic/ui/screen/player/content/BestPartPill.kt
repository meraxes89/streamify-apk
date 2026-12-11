package com.maxrave.simpmusic.ui.screen.player.content

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.LocalPlayerChrome
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.chromeDiscFill
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.glassRim
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.vibrantChrome
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.best_part
import simpmusic.composeapp.generated.resources.best_part_description

/**
 * "Best Part": a pill under the artwork that skips to the part of the song
 * people replay most, or failing that to its chorus (see
 * `data/bestpart/BestPartRepository`).
 *
 * Offered only while it is still ahead: once the playhead has reached the best
 * part — by tapping this or by just listening — it goes for the rest of the
 * track, and it never shows for a track with no best part known. It also stays
 * away during a crossfade (what is ahead then is the next song), in picture-in
 * -picture, and on live streams that have no length to seek within.
 */
@Composable
internal fun BestPartPill(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    modifier: Modifier = Modifier,
) {
    if (!state.showBestPartPill) return
    val startMs = state.bestPartStartMs ?: return
    // No `by` delegation at the root (#587): every read below goes through derivedStateOf, so
    // the pill scope subscribes only to the derived booleans, not to each 50ms tick.
    val timelineState = state.timelineFlow.collectAsStateWithLifecycle()

    // Remembered per track: having been heard is what puts the button away.
    var heard by remember(state.videoId) { mutableStateOf(false) }
    // Read through derivedStateOf, so the pill recomposes as the playhead
    // crosses the best part, not on every tick of it.
    val ahead by remember(startMs) {
        derivedStateOf { timelineState.value.current < startMs - AHEAD_SLACK_MS }
    }
    val reaching by remember(startMs) {
        // Only a playhead inside the best part counts as hearing it. Further on
        // is a reading left over from the last track, or a skip past it, and
        // the button should come back for a seek to before it.
        derivedStateOf { timelineState.value.current in (startMs - AHEAD_SLACK_MS)..(startMs + HEARD_WINDOW_MS) }
    }
    val isLive by remember { derivedStateOf { timelineState.value.isLive } }
    LaunchedEffect(reaching) { if (reaching) heard = true }

    val visible =
        ahead &&
            !heard &&
            !state.controllerState.isCrossfading &&
            !state.isInPipMode &&
            !isLive
    val haptics = LocalHapticFeedback.current
    val description = stringResource(Res.string.best_part_description)

    AnimatedVisibility(
        visible = visible,
        enter =
            expandVertically(tween(BEST_PART_FADE_MS)) +
                fadeIn(tween(BEST_PART_FADE_MS, delayMillis = BEST_PART_FADE_MS / 2)),
        exit =
            fadeOut(tween(BEST_PART_FADE_MS)) +
                shrinkVertically(tween(BEST_PART_FADE_MS, delayMillis = BEST_PART_FADE_MS / 2)),
        modifier = modifier,
    ) {
        val chrome = LocalPlayerChrome.current
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier =
                    Modifier
                        .padding(top = 8.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            heard = true
                            actions.onBestPartClick()
                        }.semantics { contentDescription = description },
            ) {
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .vibrantChrome(chrome)
                            .background(chromeDiscFill(chrome)),
                )
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .then(
                                if (chrome) {
                                    Modifier.glassRim(CircleShape)
                                } else {
                                    Modifier.border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                                },
                            ),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, end = 15.dp, top = 7.dp, bottom = 7.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(Res.string.best_part),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Just short of the best part already counts as there, so the pill doesn't flash back on a late reading. */
private const val AHEAD_SLACK_MS = 400L

/** How far into the best part a playhead still counts as having heard it. */
private const val HEARD_WINDOW_MS = 20_000L

private const val BEST_PART_FADE_MS = 280