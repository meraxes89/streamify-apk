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
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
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
    val burstTurn by
        if (!reduceMotion) {
            rememberInfiniteTransition(label = "WrappedHomeBurst").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Restart),
                label = "WrappedHomeBurst",
            )
        } else {
            androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        }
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
                            .graphicsLayer { rotationZ = burstTurn }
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
