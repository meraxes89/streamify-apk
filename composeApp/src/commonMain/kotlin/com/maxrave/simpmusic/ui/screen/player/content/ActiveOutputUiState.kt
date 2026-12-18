package com.maxrave.simpmusic.ui.screen.player.content

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.Speaker
import com.streamify.continuity.router.PlaybackSurfaceState

enum class ActiveOutputTargetKind {
    LOCAL_SPEAKER,
    LOCAL_ACCESSORY,
    CAST,
    CONNECT_REMOTE_PHONE,
    CONNECT_REMOTE_SPEAKER,
    CONNECT_DORMANT,
}

/**
 * Single unified representation of "Where is my music coming out?" across all 4 player themes
 * and MiniPlayer. Precedence: Streamify Connect Remote > Cast > BT/Wired/USB > Dormant/Local.
 */
@Immutable
data class ActiveOutputUiState(
    val kind: ActiveOutputTargetKind = ActiveOutputTargetKind.LOCAL_SPEAKER,
    val label: String? = null,
    val isExternalOrRemote: Boolean = false,
    val hasAvailableConnectPeers: Boolean = false,
    val isDormant: Boolean = false,
) {
    val isRemoteConnect: Boolean
        get() =
            kind == ActiveOutputTargetKind.CONNECT_REMOTE_PHONE ||
                kind == ActiveOutputTargetKind.CONNECT_REMOTE_SPEAKER

    fun icon(): ImageVector =
        when (kind) {
            ActiveOutputTargetKind.CONNECT_REMOTE_PHONE -> SimpIcons.Smartphone
            ActiveOutputTargetKind.CONNECT_REMOTE_SPEAKER -> SimpIcons.Speaker
            ActiveOutputTargetKind.CAST -> SimpIcons.MusicCast
            ActiveOutputTargetKind.CONNECT_DORMANT -> SimpIcons.MusicCast
            ActiveOutputTargetKind.LOCAL_ACCESSORY,
            ActiveOutputTargetKind.LOCAL_SPEAKER -> SimpIcons.Headphones
        }

    fun accessibilityStateLabel(): String =
        when {
            isRemoteConnect -> "Audio output, playing on ${label ?: "remote device"}. Double tap to switch device"
            kind == ActiveOutputTargetKind.CAST -> "Audio output, casting to ${label ?: "Cast device"}. Double tap to switch device"
            hasAvailableConnectPeers -> "Audio output, ${label ?: "this device"}. Other devices available. Double tap to switch"
            else -> "Audio output, ${label ?: "this device"}. Double tap to switch device"
        }
}

fun resolveActiveOutputUiState(
    playbackSurface: PlaybackSurfaceState,
    castState: GenericCastState,
    activeAudioOutput: AudioOutput?,
    activeOutputDisplayName: String?,
): ActiveOutputUiState {
    val peersAvailable = playbackSurface.hasOtherOnlineDevices && !playbackSurface.isRemoteControlling
    return when {
        playbackSurface.isRemoteControlling -> {
            val isMobile =
                playbackSurface.activeDevicePlatform?.lowercase() in setOf("android", "ios")
            ActiveOutputUiState(
                kind =
                    if (isMobile) {
                        ActiveOutputTargetKind.CONNECT_REMOTE_PHONE
                    } else {
                        ActiveOutputTargetKind.CONNECT_REMOTE_SPEAKER
                    },
                label = playbackSurface.activeDeviceName?.takeIf { it.isNotBlank() } ?: "Remote device",
                isExternalOrRemote = true,
                hasAvailableConnectPeers = false,
                isDormant = false,
            )
        }

        castState.isRemote -> {
            ActiveOutputUiState(
                kind = ActiveOutputTargetKind.CAST,
                label = castState.deviceName?.takeIf { it.isNotBlank() } ?: "Cast",
                isExternalOrRemote = true,
                hasAvailableConnectPeers = peersAvailable,
                isDormant = false,
            )
        }

        activeAudioOutput != null && activeAudioOutput.kind != AudioOutputKind.DEVICE_SPEAKER -> {
            ActiveOutputUiState(
                kind = ActiveOutputTargetKind.LOCAL_ACCESSORY,
                label = activeOutputDisplayName?.takeIf { it.isNotBlank() },
                isExternalOrRemote = false,
                hasAvailableConnectPeers = peersAvailable,
                isDormant = false,
            )
        }

        playbackSurface.isDormant -> {
            val dormantName = playbackSurface.activeDeviceName?.takeIf { it.isNotBlank() }
            ActiveOutputUiState(
                kind = ActiveOutputTargetKind.CONNECT_DORMANT,
                label = dormantName?.let { "Last on $it" } ?: activeOutputDisplayName?.takeIf { it.isNotBlank() },
                isExternalOrRemote = false,
                hasAvailableConnectPeers = peersAvailable,
                isDormant = true,
            )
        }

        else -> {
            ActiveOutputUiState(
                kind = ActiveOutputTargetKind.LOCAL_SPEAKER,
                label = activeOutputDisplayName?.takeIf { it.isNotBlank() },
                isExternalOrRemote = false,
                hasAvailableConnectPeers = peersAvailable,
                isDormant = false,
            )
        }
    }
}

/**
 * Renders an output glyph with an optional 6.dp top-end presence dot (carved out with a
 * background-tinted ring) when other Connect devices are online while playing locally.
 */
@Composable
fun OutputGlyphWithPresenceDot(
    icon: ImageVector,
    tint: Color,
    showPresenceDot: Boolean,
    dotColor: Color,
    dotCutoutColor: Color,
    iconSize: Dp = 22.dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
        AnimatedVisibility(
            visible = showPresenceDot,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .background(dotCutoutColor, CircleShape)
                        .border(width = 1.5.dp, color = dotCutoutColor, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(5.5.dp)
                            .background(dotColor, CircleShape),
                )
            }
        }
    }
}
