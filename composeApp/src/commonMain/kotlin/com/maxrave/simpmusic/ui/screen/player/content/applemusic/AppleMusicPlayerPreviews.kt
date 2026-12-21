package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.SimpIcons

private val PreviewControlState =
    ControlState(
        isPlaying = true,
        isShuffle = false,
        repeatState = RepeatState.None,
        isLiked = false,
        isNextAvailable = true,
        isPreviousAvailable = true,
        isCrossfading = false,
        volume = 0.7f,
    )

@Composable
private fun AppleMusicMetricsPreviewShell(
    width: Dp,
    height: Dp,
    isSidePanel: Boolean,
    hasExternalTransportBar: Boolean,
) {
    val metrics =
        AppleMusicMetrics.fromConstraints(
            maxWidth = width,
            maxHeight = height,
            isSidePanel = isSidePanel,
            hasExternalTransportBar = hasExternalTransportBar,
        )
    CompositionLocalProvider(
        LocalAppleMusicMetrics provides metrics,
        LocalPlayerChrome provides true,
        LocalChromeSoftened provides true,
    ) {
        val typography = rememberAppleMusicTypography()
        val artworkHeight = minOf(width, height * metrics.artworkMaxHeightFraction)
        Box(
            modifier =
                Modifier
                    .size(width = width, height = height)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF2E3A59), Color(0xFF141824), Color(0xFF07080D)),
                        ),
                    ),
        ) {
            if (isSidePanel) {
                AppleMusicFloatingCircleButton(
                    icon = SimpIcons.ArrowForwardIos,
                    contentDescription = "Back",
                    onClick = {},
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                )
            }
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(artworkHeight * 0.72f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(text = "Track Title Preview", style = typography.mainTitle)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = "Artist Name", style = typography.mainArtist)
                }
                Spacer(modifier = Modifier.height(12.dp))
                if (metrics.showEmbeddedTransport) {
                    Box(modifier = Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                        AppleMusicThinSlider(
                            value = 0.42f,
                            activeColor = AppleMusicTrackActive,
                            inactiveColor = AppleMusicTrackInactive,
                            onValueChange = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(modifier = Modifier.height((metrics.gapTimesToTransport - 7.dp).coerceAtLeast(0.dp)))
                    AppleMusicTransportRow(
                        controllerState = PreviewControlState,
                        onUIEvent = {},
                    )
                    Spacer(modifier = Modifier.height(metrics.gapVolumeToDock))
                } else {
                    Text(
                        text = "External transport bar active",
                        style = typography.footer,
                    )
                    Spacer(modifier = Modifier.height(metrics.gapDockToCaption))
                }
                Spacer(modifier = Modifier.height(metrics.bottomReserve))
            }
        }
    }
}

@Preview(name = "AppleMusic Phone Portrait", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PhonePortraitPreview() {
    AppleMusicMetricsPreviewShell(
        width = 390.dp,
        height = 844.dp,
        isSidePanel = false,
        hasExternalTransportBar = false,
    )
}

@Preview(name = "AppleMusic Tablet Side Panel", widthDp = 350, heightDp = 700, showBackground = true)
@Composable
private fun TabletSidePanelPreview() {
    AppleMusicMetricsPreviewShell(
        width = 350.dp,
        height = 700.dp,
        isSidePanel = true,
        hasExternalTransportBar = false,
    )
}

@Preview(name = "AppleMusic Desktop Side Panel", widthDp = 400, heightDp = 800, showBackground = true)
@Composable
private fun DesktopSidePanelPreview() {
    AppleMusicMetricsPreviewShell(
        width = 400.dp,
        height = 800.dp,
        isSidePanel = true,
        hasExternalTransportBar = true,
    )
}
