package com.streamify.supabase.realtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

object AndroidNetworkMonitorHolder {
    @Volatile
    internal var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}

private class AndroidPlatformNetworkMonitor : PlatformNetworkMonitor {
    private val _snapshot = MutableStateFlow(NetworkSnapshot())
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<NetworkChangeEvent> = _events.asSharedFlow()

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var manager: ConnectivityManager? = null

    override fun start() {
        if (callback != null) return
        val ctx = AndroidNetworkMonitorHolder.appContext ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        manager = cm

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                publishCurrent(cm, network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                publishFromCapabilities(networkCapabilities)
            }

            override fun onLost(network: Network) {
                val next = NetworkSnapshot(
                    isOnline = false,
                    transport = NetworkTransport.OFFLINE,
                    generation = _snapshot.value.generation + 1L,
                )
                _snapshot.value = next
                _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
            }
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun publishCurrent(cm: ConnectivityManager, network: Network) {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        publishFromCapabilities(caps)
    }

    private fun publishFromCapabilities(caps: NetworkCapabilities?) {
        val transport = when {
            caps == null -> NetworkTransport.UNKNOWN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.WIFI_OR_ETHERNET
            else -> NetworkTransport.UNKNOWN
        }
        val next = NetworkSnapshot(
            isOnline = true,
            transport = transport,
            generation = _snapshot.value.generation + 1L,
        )
        _snapshot.value = next
        _events.tryEmit(NetworkChangeEvent.InterfaceSwitched(next))
    }

    override fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { manager?.unregisterNetworkCallback(cb) }
        manager = null
    }
}

actual fun createPlatformNetworkMonitor(): PlatformNetworkMonitor = AndroidPlatformNetworkMonitor()
