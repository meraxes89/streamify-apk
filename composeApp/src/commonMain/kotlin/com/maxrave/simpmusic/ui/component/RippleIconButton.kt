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
import com.streamify.motion.AnimatedIconSwap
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
    IconButton(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.tactilePress(interactionSource, tier = tier),
    ) {
        AnimatedIconSwap(targetState = isPlaying, label = "playPauseSwap") { playing ->
            Icon(
                imageVector = if (!playing) SimpIcons.PlayArrow else SimpIcons.Pause,
                contentDescription = null,
                tint = tint,
            )
        }
    }
}
