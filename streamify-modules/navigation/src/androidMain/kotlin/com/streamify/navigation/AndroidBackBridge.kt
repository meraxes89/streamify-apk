package com.streamify.navigation

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner

private fun BackEventCompat.toPlatformBackEvent(): PlatformBackEvent =
    PlatformBackEvent(
        touchX = touchX,
        touchY = touchY,
        progress = progress,
        swipeEdge = swipeEdge,
    )

@Composable
actual fun InstallPlatformBackBridge(coordinator: BackPriorityCoordinator) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return
    val lifecycleOwner = LocalLifecycleOwner.current

    val bridge =
        remember(coordinator, dispatcher, lifecycleOwner) {
            lateinit var session: BackBridgeDispatchSession
            val callback =
                object : OnBackPressedCallback(coordinator.hasActiveHandler.value) {
                    override fun handleOnBackStarted(backEvent: BackEventCompat) {
                        session.handleOnBackStarted(backEvent.toPlatformBackEvent())
                    }

                    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                        session.handleOnBackProgressed(backEvent.toPlatformBackEvent())
                    }

                    override fun handleOnBackCancelled() {
                        session.handleOnBackCancelled()
                    }

                    override fun handleOnBackPressed() {
                        session.handleOnBackPressed()
                    }
                }
            session =
                BackBridgeDispatchSession(
                    coordinator = coordinator,
                    onPromoteNow = {
                        callback.remove()
                        dispatcher.addCallback(lifecycleOwner, callback)
                    },
                    onEnabledChanged = { active ->
                        callback.isEnabled = active
                    },
                )
            callback to session
        }

    val (callback, session) = bridge

    DisposableEffect(coordinator, dispatcher, lifecycleOwner) {
        dispatcher.addCallback(lifecycleOwner, callback)
        coordinator.onPromoteBridge = { session.promoteToTop() }
        onDispose {
            coordinator.onPromoteBridge = null
            callback.remove()
        }
    }

    LaunchedEffect(coordinator, callback) {
        coordinator.hasActiveHandler.collect { active ->
            if (!session.hasInFlightGesture) {
                callback.isEnabled = active
            }
        }
    }
}