package com.streamify.supabase.realtime

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkTransport {
    WIFI_OR_ETHERNET,
    CELLULAR,
    OFFLINE,
    UNKNOWN,
}

data class NetworkSnapshot(
    val isOnline: Boolean = true,
    val transport: NetworkTransport = NetworkTransport.UNKNOWN,
    val generation: Long = 0L,
)

sealed interface NetworkChangeEvent {
    data class InterfaceSwitched(val snapshot: NetworkSnapshot) : NetworkChangeEvent
    data object BecameVisible : NetworkChangeEvent
}

interface PlatformNetworkMonitor {
    val snapshot: StateFlow<NetworkSnapshot>
    val events: SharedFlow<NetworkChangeEvent>
    fun start()
    fun stop()
}

class InMemoryNetworkMonitor(
    initial: NetworkSnapshot = NetworkSnapshot(isOnline = true, transport = NetworkTransport.WIFI_OR_ETHERNET),
) : PlatformNetworkMonitor {
    private val _snapshot = MutableStateFlow(initial)
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<NetworkChangeEvent> = _events.asSharedFlow()

    override fun start() = Unit
    override fun stop() = Unit

    fun emitSwitch(isOnline: Boolean, transport: NetworkTransport) {
        val next = NetworkSnapshot(
            isOnline = isOnline,
            transport = transport,
            generation = _snapshot.value.generation + 1L,
        )
        _snapshot.value = next
        _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
    }

    fun emitVisible() {
        _events.tryEmit(NetworkChangeEvent.BecameVisible)
    }
}

expect fun createPlatformNetworkMonitor(): PlatformNetworkMonitor
