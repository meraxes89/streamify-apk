package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.streamify.motion.TactileTier
import com.streamify.motion.tactilePress

@Composable
fun RippleIconButton(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    fillMaxSize: Boolean = false,
    tint: Color = Color.White,
    contentDescription: String? = null,
    stateDescription: String? = null,
    tier: TactileTier = TactileTier.Icon,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier =
            modifier
                .tactilePress(interactionSource, tier = tier)
                .then(
                    if (stateDescription != null) {
                        Modifier.semantics { this.stateDescription = stateDescription }
                    } else {
                        Modifier
                    },
                ),
    ) {
        Icon(
            imageVector,
            contentDescription,
            tint = tint,
            modifier = if (fillMaxSize) Modifier.fillMaxSize().padding(4.dp) else Modifier,
        )
    }
}

@Composable
fun PlayPauseButton(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    tier: TactileTier = TactileTier.Hero,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    // Shared contour morph (#538 P1) replacing the fade-only AnimatedIconSwap:
    // genuine play<->pause outline morph with a pinch pulse, drawn in the
    // draw phase. Reduce-motion comes from the player Theme local here (the
    // motion module's own config still drives AnimatedIconSwap elsewhere).
    val reduceMotion = LocalReduceMotion.current
    val motion =
        rememberPlayerPlayPauseMotion(
            isPlaying = isPlaying,
            active = true,
            reduceMotion = reduceMotion,
        )
    IconButton(
        onClick = {
            motion.onTap()
            onClick()
        },
        interactionSource = interactionSource,
        modifier =
            modifier
                .playerPlayPausePressCircle(
                    motion = motion,
                    interactionSource = interactionSource,
                    tint = tint,
                    glyphSize = 24.dp,
                    diameter = 40.dp,
                ).tactilePress(interactionSource, tier = tier),
    ) {
        PlayerPlayPauseGlyph(
            motion = motion,
            play = SimpIcons.PlayArrow,
            pause = SimpIcons.Pause,
            contentDescription = null,
            tint = tint,
        )
    }
}