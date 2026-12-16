package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.ViewModel
import com.streamify.continuity.ConnectRole
import com.streamify.continuity.ConnectSessionCoordinator
import com.streamify.continuity.ConnectSessionState
import com.streamify.continuity.bridge.ConnectOnlineDevice
import com.streamify.continuity.bridge.ConnectPlaybackBridge
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock

class ConnectViewModel(
    private val bridge: ConnectPlaybackBridge,
    private val realtimeClient: SupabaseRealtimeClient,
) : ViewModel() {
    private val coordinator: ConnectSessionCoordinator get() = bridge.coordinator

    val sessionState: StateFlow<ConnectSessionState> = coordinator.state
    val onlineDevices: StateFlow<List<ConnectOnlineDevice>> = bridge.onlineDevices

    fun currentPlayheadMs(): Long {
        val serverNow = realtimeClient.clockFilter.currentServerTimeMs(Clock.System.now().toEpochMilliseconds())
        return sessionState.value.computePlayheadMs(serverNow)
    }

    fun togglePlayPause() {
        val state = sessionState.value
        if (state.role != ConnectRole.CONTROLLER) return
        coordinator.sendCommand(
            if (state.isPlaying) ConnectCommandType.PAUSE else ConnectCommandType.PLAY,
        )
    }

    fun skipNext() {
        coordinator.sendCommand(ConnectCommandType.SKIP_NEXT)
    }

    fun skipPrev() {
        coordinator.sendCommand(ConnectCommandType.SKIP_PREV)
    }

    fun seekTo(positionMs: Long) {
        coordinator.sendCommand(ConnectCommandType.SEEK, positionMs = positionMs)
    }

    fun setRemoteVolume(volumePct: Int) {
        coordinator.sendCommand(ConnectCommandType.SET_VOLUME, volumePct = volumePct.coerceIn(0, 100))
    }

    fun transferPlaybackToThisDevice() {
        coordinator.requestHandoffToSelf()
    }

    fun transferPlaybackToDevice(targetDeviceId: String) {
        coordinator.requestTransferToDevice(targetDeviceId)
    }
}
