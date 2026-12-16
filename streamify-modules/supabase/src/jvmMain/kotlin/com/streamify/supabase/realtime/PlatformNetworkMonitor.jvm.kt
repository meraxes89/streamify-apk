package com.streamify.supabase.realtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.NetworkInterface

private class JvmPlatformNetworkMonitor : PlatformNetworkMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var lastSignature: String? = null

    private val _snapshot = MutableStateFlow(
        NetworkSnapshot(isOnline = true, transport = NetworkTransport.WIFI_OR_ETHERNET),
    )
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<NetworkChangeEvent> = _events.asSharedFlow()

    override fun start() {
        if (pollJob != null) return
        pollJob = scope.launch {
            while (isActive) {
                val sig = runCatching {
                    NetworkInterface.getNetworkInterfaces()
                        ?.toList()
                        ?.filter { it.isUp && !it.isLoopback }
                        ?.joinToString(",") { it.name }
                        .orEmpty()
                }.getOrDefault("")
                if (lastSignature != null && sig != lastSignature) {
                    val online = sig.isNotBlank()
                    val next = NetworkSnapshot(
                        isOnline = online,
                        transport = if (online) NetworkTransport.WIFI_OR_ETHERNET else NetworkTransport.OFFLINE,
                        generation = _snapshot.value.generation + 1L,
                    )
                    _snapshot.value = next
                    _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
                }
                lastSignature = sig
                delay(5_000L)
            }
        }
    }

    override fun stop() {
        pollJob?.cancel()
        pollJob = null
    }
}

actual fun createPlatformNetworkMonitor(): PlatformNetworkMonitor = JvmPlatformNetworkMonitor()
