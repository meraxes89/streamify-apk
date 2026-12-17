package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.SkipNext
import com.maxrave.simpmusic.ui.icon.SkipPrevious
import com.maxrave.simpmusic.ui.icon.Speaker
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(SimpIcons.MusicCast, contentDescription = null)
                Text(
                    text = "Streamify Connect",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }

            if (state.role == ConnectRole.QUARANTINED) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Connect paused (${state.quarantineReason ?: "private session"}).",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                if (state.role == ConnectRole.ACTIVE_SPEAKER) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = SimpIcons.Speaker,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = "Listening on this device",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                if (state.role == ConnectRole.CONTROLLER) {
                    val activeTrack = state.windowTracks.firstOrNull { it.queueItemId == state.currentQueueItemId }
                        ?: state.windowTracks.firstOrNull()
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = activeTrack?.title?.ifBlank { "Remote Playback" } ?: "Remote Playback",
                                style = MaterialTheme.typography.titleMedium,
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
                                    Icon(SimpIcons.SkipPrevious, contentDescription = "Previous track")
                                }
                                IconButton(
                                    onClick = viewModel::togglePlayPause,
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = if (state.isPlaying) SimpIcons.Pause else SimpIcons.PlayArrow,
                                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::skipNext,
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                ) {
                                    Icon(SimpIcons.SkipNext, contentDescription = "Next track")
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
                                style = MaterialTheme.typography.labelMedium,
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
                            )
                            Button(
                                onClick = viewModel::transferPlaybackToThisDevice,
                                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp),
                            ) {
                                Text("Play on this device")
                            }
                        }
                    }
                }

                Text(
                    text = "Available Devices (${devices.size})",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.semantics { heading() },
                )

                if (devices.isEmpty()) {
                    Text(
                        text = "No other online devices detected on this account.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    devices.forEach { dev ->
                        val isSelf = dev.deviceId == state.selfDeviceId
                        val isActive = dev.isActiveSpeaker || dev.deviceId == state.activeDeviceId
                        Surface(
                            onClick = {
                                if (!isActive) {
                                    viewModel.transferPlaybackToDevice(dev.deviceId)
                                }
                            },
                            enabled = !isActive,
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(SimpIcons.Speaker, contentDescription = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isSelf) "${dev.deviceName} (This device)" else dev.deviceName,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = when {
                                            isActive -> "${dev.platform} · Active"
                                            else -> "${dev.platform} · Tap to transfer"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
