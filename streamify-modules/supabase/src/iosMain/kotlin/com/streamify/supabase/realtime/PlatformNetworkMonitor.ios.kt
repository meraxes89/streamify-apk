package com.streamify.supabase.realtime

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_interface_type_wired
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_monitor_t
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_UTILITY

private class IosPlatformNetworkMonitor : PlatformNetworkMonitor {
    private val _snapshot = MutableStateFlow(NetworkSnapshot())
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<NetworkChangeEvent> = _events.asSharedFlow()

    private var monitor: nw_path_monitor_t = null

    override fun start() {
        if (monitor != null) return
        val m = nw_path_monitor_create() ?: return
        monitor = m
        nw_path_monitor_set_queue(m, dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u))
        nw_path_monitor_set_update_handler(m) { path ->
            if (path == null) return@nw_path_monitor_set_update_handler
            val online = nw_path_get_status(path) == nw_path_status_satisfied
            val transport = when {
                !online -> NetworkTransport.OFFLINE
                nw_path_uses_interface_type(path, nw_interface_type_cellular) -> NetworkTransport.CELLULAR
                nw_path_uses_interface_type(path, nw_interface_type_wifi) ||
                    nw_path_uses_interface_type(path, nw_interface_type_wired) -> NetworkTransport.WIFI_OR_ETHERNET
                else -> NetworkTransport.UNKNOWN
            }
            val next = NetworkSnapshot(
                isOnline = online,
                transport = transport,
                generation = _snapshot.value.generation + 1L,
            )
            _snapshot.value = next
            _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
        }
        nw_path_monitor_start(m)
    }

    override fun stop() {
        monitor?.let { nw_path_monitor_cancel(it) }
        monitor = null
    }
}

actual fun createPlatformNetworkMonitor(): PlatformNetworkMonitor = IosPlatformNetworkMonitor()
