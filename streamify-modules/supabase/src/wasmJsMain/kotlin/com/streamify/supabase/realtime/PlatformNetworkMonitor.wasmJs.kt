package com.streamify.supabase.realtime

import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.w3c.dom.events.Event

private class WasmJsPlatformNetworkMonitor : PlatformNetworkMonitor {
    private val _snapshot = MutableStateFlow(
        NetworkSnapshot(isOnline = true, transport = NetworkTransport.WIFI_OR_ETHERNET),
    )
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<NetworkChangeEvent> = _events.asSharedFlow()

    private var onlineListener: ((Event) -> Unit)? = null
    private var offlineListener: ((Event) -> Unit)? = null
    private var visibilityListener: ((Event) -> Unit)? = null

    override fun start() {
        if (onlineListener != null) return
        val onOnline: (Event) -> Unit = {
            val next = NetworkSnapshot(
                isOnline = true,
                transport = NetworkTransport.WIFI_OR_ETHERNET,
                generation = _snapshot.value.generation + 1L,
            )
            _snapshot.value = next
            _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
        }
        val onOffline: (Event) -> Unit = {
            val next = NetworkSnapshot(
                isOnline = false,
                transport = NetworkTransport.OFFLINE,
                generation = _snapshot.value.generation + 1L,
            )
            _snapshot.value = next
            _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
        }
        val onVisibility: (Event) -> Unit = {
            if (isDocumentVisible()) {
                _events.tryEmit(NetworkChangeEvent.BecameVisible)
            }
        }
        onlineListener = onOnline
        offlineListener = onOffline
        visibilityListener = onVisibility
        window.addEventListener("online", onOnline)
        window.addEventListener("offline", onOffline)
        document.addEventListener("visibilitychange", onVisibility)
    }

    override fun stop() {
        onlineListener?.let { window.removeEventListener("online", it) }
        offlineListener?.let { window.removeEventListener("offline", it) }
        visibilityListener?.let { document.removeEventListener("visibilitychange", it) }
        onlineListener = null
        offlineListener = null
        visibilityListener = null
    }
}

private fun isDocumentVisible(): Boolean = js("document.visibilityState === 'visible'")

actual fun createPlatformNetworkMonitor(): PlatformNetworkMonitor = WasmJsPlatformNetworkMonitor()
