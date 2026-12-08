package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.ui.screen.home.wrapped.wholeMinutes
import com.maxrave.simpmusic.ui.theme.LocalPlaybackActive
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.LocalWeftScrollActive
import dev.weft.compose.rememberWeftPhaseSource
import dev.weft.compose.weftPhaseLayer
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.WrappedYear
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.wrapped_entry_subtitle
import simpmusic.composeapp.generated.resources.wrapped_entry_title

/**
 * Seasonal December Home shortcut card using Streamify's exact [EntryCard] / `MaterialTheme`
 * tokens and `SwipeToDismissBox` retirement. Mounted in both native Home and SDUI Home via
 * `LocalSlot("home.seasonal_wrapped")`.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WrappedHomeCard(
    wrapped: WrappedYear,
    onClick: () -> Unit,
    onDismissed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissState = rememberSwipeToDismissBoxState()
    if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
        onDismissed()
    }
    val reduceMotion = LocalReduceMotion.current
    val scrollActive = LocalWeftScrollActive.current
    val playbackActive = LocalPlaybackActive.current
    val burstActive = !reduceMotion && playbackActive && !scrollActive()
    val burstSource =
        rememberWeftPhaseSource(
            tag = "WrappedHomeBurst",
            active = burstActive,
            durationMs = 24_000,
            reverse = false,
            initialPhase = 0f,
        )
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        backgroundContent = {},
        onDismiss = { onDismissed() },
    ) {
        EntryCard(
            title = stringResource(Res.string.wrapped_entry_title, wrapped.year.toString()),
            subtitle = stringResource(
                Res.string.wrapped_entry_subtitle,
                formatCount(wholeMinutes(wrapped.stats.listenedSeconds)),
                formatCount(wrapped.stats.distinctArtists),
            ),
            discIcon = SimpIcons.PlayArrow,
            onClick = onClick,
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .weftPhaseLayer(source = burstSource, active = burstActive) { _, phase ->
                                rotationZ = phase * 360f
                            }
                            .clip(MaterialShapes.SoftBurst.toShape())
                            .background(MaterialTheme.colorScheme.primaryContainer),
                )
                Text(
                    text = wrapped.year.toString().takeLast(2),
                    style = typo().titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}
