package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.AudioPipelineInfo
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.rememberCastReceivers
import com.maxrave.simpmusic.expect.ui.rememberDeviceVolumeController
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.SurfaceDarkColors
import com.maxrave.simpmusic.ui.component.rememberSurfaceDarkColors
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.GraphicEq
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.Speaker
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.continuity.ConnectRole
import com.streamify.continuity.ConnectSessionState
import com.streamify.continuity.bridge.ConnectOnlineDevice
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.protocol.ConnectCommandType
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.audio_output
import simpmusic.composeapp.generated.resources.audio_output_bluetooth
import simpmusic.composeapp.generated.resources.audio_output_cast
import simpmusic.composeapp.generated.resources.audio_output_hdmi
import simpmusic.composeapp.generated.resources.audio_output_playing_here
import simpmusic.composeapp.generated.resources.audio_output_system_default
import simpmusic.composeapp.generated.resources.audio_output_usb
import simpmusic.composeapp.generated.resources.audio_output_wired
import simpmusic.composeapp.generated.resources.audio_pipeline
import simpmusic.composeapp.generated.resources.audio_pipeline_subtitle

/**
 * [AppleMusicOutputSheet] wired straight to the player, for the Now Playing styles that only need
 * the output list inside the sheet (Classic and M3 Expressive open it from their headphones button).
 *
 * Always composed by the call sites (never gated on [showOutputSheet]): the sheet and the
 * audio-pipeline dialog are siblings here, so dismissing the sheet can never dispose the
 * pipeline dialog underneath it — its visibility lives in this host, above the sheet gate.
 */
@Composable
internal fun AudioOutputSheetHost(
    showOutputSheet: Boolean,
    castState: GenericCastState,
    onDismiss: () -> Unit,
    outputsOverride: List<AudioOutput>? = null,
    audioPipelineOverride: AudioPipelineInfo? = null,
    deviceVolumeControllerOverride: DeviceVolumeController? = null,
    onSelectOutputOverride: ((AudioOutput) -> Unit)? = null,
    onRefreshOverride: (() -> Unit)? = null,
) {
    val player = koinInject<MediaPlayerHandler>().player
    val collectedOutputs by player.audioOutputs.collectAsStateWithLifecycle()
    val collectedPipeline by player.audioPipeline.collectAsStateWithLifecycle()
    val audioOutputs = outputsOverride ?: collectedOutputs
    val audioPipeline = audioPipelineOverride ?: collectedPipeline
    val koin = getKoin()
    val connectBridge = remember(koin) { koin.getOrNull<ConnectPlaybackBridge>() }
    val connectState = connectBridge?.coordinator?.state?.collectAsStateWithLifecycle()?.value
    val connectDevices = connectBridge?.onlineDevices?.collectAsStateWithLifecycle()?.value.orEmpty()
    var showAudioPipeline by rememberSaveable { mutableStateOf(false) }
    if (showOutputSheet) {
        AppleMusicOutputSheet(
            outputs = audioOutputs,
            castState = castState,
            audioPipeline = audioPipeline,
            deviceVolumeController = deviceVolumeControllerOverride ?: rememberDeviceVolumeController(),
            onSelectOutput = onSelectOutputOverride ?: { output -> player.selectAudioOutput(output.id) },
            onRefresh = onRefreshOverride ?: { player.refreshAudioOutputs() },
            onDismiss = onDismiss,
            onAudioPipelineClick = { showAudioPipeline = true },
            connectState = connectState,
            connectDevices = connectDevices,
            onConnectHandoffToSelf = { connectBridge?.coordinator?.requestHandoffToSelf() },
            onConnectTransferToDevice = { targetId -> connectBridge?.coordinator?.requestTransferToDevice(targetId) },
            onConnectSetVolume = { pct ->
                connectBridge?.coordinator?.sendCommand(
                    ConnectCommandType.SET_VOLUME,
                    volumePct = pct.coerceIn(0, 100),
                )
            },
        )
    }
    if (showAudioPipeline) {
        AudioPipelineDialog(
            pipeline = audioPipeline,
            castState = castState,
            onDismiss = { showAudioPipeline = false },
        )
    }
}

/**
 * Where the sound goes — opened from the headphones half of the action row's capsule.
 *
 * The phone's own outputs and the Cast receivers are one list, the way Apple lists AirPlay speakers
 * beside the iPhone: they answer the same question, so they belong in the same place. Picking a
 * local output while casting ends the Cast session first. Built in the app's own sheet style (the
 * same card, handle and rows as the Now Playing ⋯ sheet), not a new one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppleMusicOutputSheet(
    outputs: List<AudioOutput>,
    castState: GenericCastState,
    audioPipeline: AudioPipelineInfo? = null,
    deviceVolumeController: DeviceVolumeController?,
    onSelectOutput: (AudioOutput) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onAudioPipelineClick: () -> Unit = {},
    connectState: ConnectSessionState? = null,
    connectDevices: List<ConnectOnlineDevice> = emptyList(),
    onConnectHandoffToSelf: () -> Unit = {},
    onConnectTransferToDevice: (String) -> Unit = {},
    onConnectSetVolume: (Int) -> Unit = {},
) {
    val colors = rememberSurfaceDarkColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // A pick is the whole job: the sheet slides away and the caption under the button names the new
    // output. onDismiss runs however the slide ends — waiting for a finished hide is how a sheet gets
    // left parked half-way with no scrim to close it.
    val closeSheet: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }
    val localDensity = LocalDensity.current
    // Scanning for receivers only while this is open: discovery keeps the radio busy.
    val cast = rememberCastReceivers(discover = true)
    // Devices coming and going update the list on their own; the system's own route changing does not.
    LaunchedEffect(Unit) { onRefresh() }

    val isConnectRemote = connectState?.role == ConnectRole.CONTROLLER
    val activeConnectDevice =
        connectState?.activeDeviceId?.let { id -> connectDevices.firstOrNull { it.deviceId == id } }
    val activeLocalOutput = outputs.firstOrNull { it.isActive }
    val activeHeroTitle =
        when {
            isConnectRemote -> activeConnectDevice?.deviceName ?: "Remote device"
            castState.isRemote -> castState.deviceName ?: stringResource(Res.string.audio_output_cast)
            else -> activeLocalOutput?.displayName() ?: stringResource(Res.string.audio_output_system_default)
        }
    val activeHeroSubtitle =
        when {
            isConnectRemote -> "Streamify Connect"
            castState.isRemote -> stringResource(Res.string.audio_output_cast)
            else -> "This Device"
        }
    val activeHeroIcon =
        when {
            isConnectRemote ->
                if (activeConnectDevice?.platform?.lowercase() in setOf("android", "ios")) {
                    SimpIcons.Smartphone
                } else {
                    SimpIcons.Speaker
                }
            castState.isRemote -> SimpIcons.MusicCast
            else -> activeLocalOutput?.icon() ?: SimpIcons.Headphones
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = colors.container),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier =
                        Modifier
                            .width(60.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(colors.handle),
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = stringResource(Res.string.audio_output),
                    style = typo().labelMedium,
                    color = colors.content,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp)
                            .semantics { heading() },
                )

                // Active Output Hero Card + Volume Control
                Surface(
                    color = Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = activeHeroIcon,
                                    contentDescription = null,
                                    tint =
                                        if (isConnectRemote || castState.isRemote) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            colors.content
                                        },
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(
                                    text = activeHeroTitle,
                                    style = typo().labelSmall,
                                    color = colors.content,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = activeHeroSubtitle,
                                    style = typo().bodySmall,
                                    color = colors.subtitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isConnectRemote && connectState != null) {
                            var isDraggingVolume by remember { mutableStateOf(false) }
                            var dragVolume by remember { mutableFloatStateOf(connectState.volumePct.toFloat()) }
                            LaunchedEffect(connectState.volumePct) {
                                if (!isDraggingVolume) {
                                    dragVolume = connectState.volumePct.toFloat()
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Slider(
                                value = dragVolume,
                                onValueChange = {
                                    isDraggingVolume = true
                                    dragVolume = it
                                    onConnectSetVolume(it.toInt())
                                },
                                onValueChangeFinished = { isDraggingVolume = false },
                                valueRange = 0f..100f,
                                colors =
                                    SliderDefaults.colors(
                                        thumbColor = colors.content,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                                    ),
                            )
                        } else if (deviceVolumeController != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            AppleMusicVolumeRow(controller = deviceVolumeController)
                        }
                    }
                }

                if (connectState?.role == ConnectRole.QUARANTINED) {
                    Surface(
                        color = Color.White.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Connect paused (${connectState.quarantineReason ?: "private session"}).",
                            style = typo().bodySmall,
                            color = colors.subtitle,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else if (connectState?.role == ConnectRole.DORMANT) {
                    val dormantTrack =
                        connectState.windowTracks.firstOrNull { it.queueItemId == connectState.currentQueueItemId }
                            ?: connectState.windowTracks.firstOrNull()
                    Surface(
                        color = Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = dormantTrack?.title?.ifBlank { "Saved Session" } ?: "Saved Session",
                                style = typo().labelSmall,
                                color = colors.content,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Last played on ${activeConnectDevice?.deviceName ?: "another device"}",
                                style = typo().bodySmall,
                                color = colors.subtitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    onConnectHandoffToSelf()
                                    closeSheet()
                                },
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Resume on this device")
                            }
                        }
                    }
                }

                // Section 1: This Device (Local routes + smart handoff back to self if remote)
                Text(
                    text = "This Device",
                    style = typo().bodySmall,
                    color = colors.subtitle,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 2.dp)
                            .semantics { heading() },
                )
                outputs.forEach { output ->
                    val playingHere = output.isActive && !castState.isRemote && !isConnectRemote
                    OutputRow(
                        icon = output.icon(),
                        name = output.displayName(),
                        status = if (playingHere) stringResource(Res.string.audio_output_playing_here) else output.kindLabel(),
                        selected = playingHere,
                        colors = colors,
                        onClick = {
                            if (castState.isRemote) cast.disconnect()
                            if (isConnectRemote) onConnectHandoffToSelf()
                            onSelectOutput(output)
                            closeSheet()
                        },
                    )
                }

                // Section 2: Streamify Connect peers
                if (connectState != null && connectState.role != ConnectRole.QUARANTINED) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    Text(
                        text = "Streamify Connect (${connectDevices.size})",
                        style = typo().bodySmall,
                        color = colors.subtitle,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 2.dp)
                                .semantics { heading() },
                    )
                    if (connectDevices.isEmpty()) {
                        Text(
                            text = "No other online devices on this account.",
                            style = typo().bodySmall,
                            color = colors.subtitle,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    } else {
                        connectDevices.forEach { dev ->
                            val isSelf = dev.deviceId == connectState.selfDeviceId
                            val isActive = dev.isActiveSpeaker || dev.deviceId == connectState.activeDeviceId
                            val devIcon =
                                when (dev.platform.lowercase()) {
                                    "android", "ios" -> SimpIcons.Smartphone
                                    else -> SimpIcons.Speaker
                                }
                            OutputRow(
                                icon = devIcon,
                                name = if (isSelf) "${dev.deviceName} (This device)" else dev.deviceName,
                                status = if (isActive) "${dev.platform} · Active" else "${dev.platform} · Tap to transfer",
                                selected = isActive,
                                colors = colors,
                                onClick = {
                                    if (!isActive) {
                                        if (isSelf) onConnectHandoffToSelf() else onConnectTransferToDevice(dev.deviceId)
                                        closeSheet()
                                    }
                                },
                            )
                        }
                    }
                }

                // Section 3: Cast & Other Speakers
                if (cast.receivers.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    Text(
                        text = stringResource(Res.string.audio_output_cast),
                        style = typo().bodySmall,
                        color = colors.subtitle,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 2.dp)
                                .semantics { heading() },
                    )
                    cast.receivers.forEach { receiver ->
                        OutputRow(
                            icon = SimpIcons.MusicCast,
                            name = receiver.name,
                            status = if (receiver.isConnected) stringResource(Res.string.audio_output_playing_here) else null,
                            selected = receiver.isConnected,
                            colors = colors,
                            onClick = {
                                if (!receiver.isConnected) {
                                    cast.connect(receiver.id)
                                    closeSheet()
                                }
                            },
                        )
                    }
                }

                // Audio Pipeline drill-down
                if (audioPipeline != null || castState.isRemote) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    OutputRow(
                        icon = SimpIcons.GraphicEq,
                        name = stringResource(Res.string.audio_pipeline),
                        status =
                            if (castState.isRemote) {
                                castState.deviceName ?: stringResource(Res.string.audio_output_cast)
                            } else {
                                audioPipeline?.summaryLabel() ?: stringResource(Res.string.audio_pipeline_subtitle)
                            },
                        selected = false,
                        colors = colors,
                        onClick = onAudioPipelineClick,
                    )
                }
                Spacer(
                    modifier =
                        Modifier.height(
                            with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() } + 12.dp,
                        ),
                )
            }
        }
    }
}

// One output: the ⋯ sheet's ActionButton metrics (48dp icon box, labelSmall), with a status line
// under the name and a tick on the one playing.
@Composable
private fun OutputRow(
    icon: ImageVector,
    name: String,
    status: String?,
    selected: Boolean,
    colors: SurfaceDarkColors,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(imageVector = icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
            Text(text = name, style = typo().labelSmall, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (status != null) {
                Text(text = status, style = typo().bodySmall, color = colors.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AnimatedVisibility(visible = selected, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            Icon(imageVector = SimpIcons.Check, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * What to call an output. A backend leaves the name blank when all it has is meaningless — the
 * desktop's "auto", or a wire reporting the phone's own model — and the kind names it instead.
 */
@Composable
internal fun AudioOutput.displayName(): String =
    name.ifBlank {
        when (kind) {
            AudioOutputKind.DEVICE_SPEAKER -> stringResource(Res.string.audio_output_system_default)
            AudioOutputKind.WIRED -> stringResource(Res.string.audio_output_wired)
            AudioOutputKind.BLUETOOTH -> stringResource(Res.string.audio_output_bluetooth)
            AudioOutputKind.USB -> stringResource(Res.string.audio_output_usb)
            AudioOutputKind.HDMI -> stringResource(Res.string.audio_output_hdmi)
            AudioOutputKind.OTHER -> stringResource(Res.string.audio_output_system_default)
        }
    }

// The second line under a device that is not playing: what kind of connection it is, when the name
// alone does not say so.
@Composable
private fun AudioOutput.kindLabel(): String? =
    when (kind) {
        AudioOutputKind.BLUETOOTH -> stringResource(Res.string.audio_output_bluetooth)
        AudioOutputKind.USB -> if (name.isNotBlank()) stringResource(Res.string.audio_output_usb) else null
        AudioOutputKind.HDMI -> if (name.isNotBlank()) stringResource(Res.string.audio_output_hdmi) else null
        else -> null
    }

private fun AudioOutput.icon(): ImageVector =
    when (kind) {
        // The phone's own speaker on Android; the system default on desktop, which is a computer.
        AudioOutputKind.DEVICE_SPEAKER -> if (getPlatform() == Platform.Android) SimpIcons.Smartphone else SimpIcons.Speaker
        AudioOutputKind.WIRED, AudioOutputKind.BLUETOOTH, AudioOutputKind.USB -> SimpIcons.Headphones
        AudioOutputKind.HDMI, AudioOutputKind.OTHER -> SimpIcons.Speaker
    }
