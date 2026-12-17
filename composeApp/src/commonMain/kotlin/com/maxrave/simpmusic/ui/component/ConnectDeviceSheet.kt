package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.SkipNext
import com.maxrave.simpmusic.ui.icon.SkipPrevious
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.Speaker
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.ConnectViewModel
import com.streamify.continuity.ConnectRole
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectDeviceSheet(
    onDismiss: () -> Unit,
    viewModel: ConnectViewModel = koinViewModel(),
) {
    val state by viewModel.sessionState.collectAsStateWithLifecycle()
    val devices by viewModel.onlineDevices.collectAsStateWithLifecycle()
    val colors = rememberSurfaceDarkColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val localDensity = LocalDensity.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = colors.container),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .width(60.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.handle),
                )
                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.MusicCast,
                        contentDescription = null,
                        tint = colors.content,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Streamify Connect",
                        style = typo().labelMedium,
                        color = colors.content,
                        modifier = Modifier.semantics { heading() },
                    )
                }

                if (state.role == ConnectRole.QUARANTINED) {
                    Surface(
                        color = Color.White.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "Connect paused (${state.quarantineReason ?: "private session"}).",
                            style = typo().bodySmall,
                            color = colors.subtitle,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                } else {
                    if (state.role == ConnectRole.DORMANT) {
                        val dormantTrack = state.windowTracks.firstOrNull { it.queueItemId == state.currentQueueItemId }
                            ?: state.windowTracks.firstOrNull()
                        Surface(
                            color = Color.White.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = dormantTrack?.title?.ifBlank { "Saved Session" } ?: "Saved Session",
                                    style = typo().labelSmall,
                                    color = colors.content,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Last played on ${state.activeDeviceId ?: "another device"}",
                                    style = typo().bodySmall,
                                    color = colors.subtitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Button(
                                    onClick = viewModel::transferPlaybackToThisDevice,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 44.dp),
                                ) {
                                    Text("Resume on this device")
                                }
                            }
                        }
                    }

                    if (state.role == ConnectRole.CONTROLLER) {
                        val activeTrack = state.windowTracks.firstOrNull { it.queueItemId == state.currentQueueItemId }
                            ?: state.windowTracks.firstOrNull()
                        val activeName = devices.firstOrNull { it.deviceId == state.activeDeviceId }?.deviceName
                            ?: "Remote device"
                        Surface(
                            color = Color.White.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = activeTrack?.title?.ifBlank { "Remote Playback" } ?: "Remote Playback",
                                    style = typo().labelSmall,
                                    color = colors.content,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Playing on $activeName",
                                    style = typo().bodySmall,
                                    color = colors.subtitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = viewModel::skipPrev,
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                    ) {
                                        Icon(
                                            SimpIcons.SkipPrevious,
                                            contentDescription = "Previous track",
                                            tint = colors.content,
                                        )
                                    }
                                    IconButton(
                                        onClick = viewModel::togglePlayPause,
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (state.isPlaying) SimpIcons.Pause else SimpIcons.PlayArrow,
                                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                                            tint = colors.content,
                                        )
                                    }
                                    IconButton(
                                        onClick = viewModel::skipNext,
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                    ) {
                                        Icon(
                                            SimpIcons.SkipNext,
                                            contentDescription = "Next track",
                                            tint = colors.content,
                                        )
                                    }
                                }
                                var isDraggingVolume by remember { mutableStateOf(false) }
                                var dragVolume by remember { mutableFloatStateOf(state.volumePct.toFloat()) }
                                LaunchedEffect(state.volumePct) {
                                    if (!isDraggingVolume) {
                                        dragVolume = state.volumePct.toFloat()
                                    }
                                }
                                Text(
                                    text = "Remote Volume (${dragVolume.toInt()}%)",
                                    style = typo().bodySmall,
                                    color = colors.subtitle,
                                )
                                Slider(
                                    value = dragVolume,
                                    onValueChange = {
                                        isDraggingVolume = true
                                        dragVolume = it
                                        viewModel.setRemoteVolume(it.toInt())
                                    },
                                    onValueChangeFinished = { isDraggingVolume = false },
                                    valueRange = 0f..100f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = colors.content,
                                        activeTrackColor = colors.content,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                                    ),
                                )
                                Button(
                                    onClick = viewModel::transferPlaybackToThisDevice,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 44.dp),
                                ) {
                                    Text("Play on this device")
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )

                    Text(
                        text = "Available Devices (${devices.size})",
                        style = typo().bodySmall,
                        color = colors.subtitle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 2.dp)
                            .semantics { heading() },
                    )

                    if (devices.isEmpty()) {
                        Text(
                            text = "No other online devices detected on this account.",
                            style = typo().bodySmall,
                            color = colors.subtitle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    } else {
                        devices.forEach { dev ->
                            val isSelf = dev.deviceId == state.selfDeviceId
                            val isActive = dev.isActiveSpeaker || dev.deviceId == state.activeDeviceId
                            val icon = when (dev.platform.lowercase()) {
                                "android", "ios" -> SimpIcons.Smartphone
                                else -> SimpIcons.Speaker
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp)
                                    .clickable(enabled = !isActive) {
                                        viewModel.transferPlaybackToDevice(dev.deviceId)
                                    }
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (isActive) MaterialTheme.colorScheme.primary else colors.content,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(
                                        text = if (isSelf) "${dev.deviceName} (This device)" else dev.deviceName,
                                        style = typo().labelSmall,
                                        color = colors.content,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (isActive) "${dev.platform} · Active" else "${dev.platform} · Tap to transfer",
                                        style = typo().bodySmall,
                                        color = colors.subtitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = isActive,
                                    enter = fadeIn() + scaleIn(),
                                    exit = fadeOut() + scaleOut(),
                                ) {
                                    Icon(
                                        imageVector = SimpIcons.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(
                    modifier = Modifier.height(
                        with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() } + 12.dp,
                    ),
                )
            }
        }
    }
}
