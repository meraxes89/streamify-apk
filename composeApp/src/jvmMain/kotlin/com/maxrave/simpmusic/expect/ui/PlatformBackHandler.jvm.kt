package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigation.NavHostController
import com.streamify.navigation.BackLayer
import com.streamify.navigation.BackPriorityCoordinator
import com.streamify.navigation.CoordinatorBackHandler

object DesktopBackHandlerRegistry {
    private val handlers = mutableListOf<() -> Boolean>()
    internal var coordinator: BackPriorityCoordinator? = null

    fun register(handler: () -> Boolean) {
        handlers.add(handler)
    }

    fun unregister(handler: () -> Boolean) {
        handlers.remove(handler)
    }

    fun handleBack(): Boolean {
        if (coordinator?.dispatchBack() == true) {
            return true
        }
        for (i in handlers.indices.reversed()) {
            if (handlers[i].invoke()) {
                return true
            }
        }
        return false
    }
}

@Composable
internal actual fun PlatformBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    CoordinatorBackHandler(layer = layer, enabled = enabled, onBack = onBack)
}

@Composable
internal actual fun BindNavigationBackHandler(
    navController: NavHostController,
) {
    val backCoordinator = com.streamify.navigation.LocalBackCoordinator.current
    DisposableEffect(navController, backCoordinator) {
        DesktopBackHandlerRegistry.coordinator = backCoordinator
        val handler: () -> Boolean = {
            if (navController.previousBackStackEntry != null) {
                navController.popBackStack()
                true
            } else {
                false
            }
        }
        DesktopBackHandlerRegistry.register(handler)
        onDispose {
            DesktopBackHandlerRegistry.unregister(handler)
            if (DesktopBackHandlerRegistry.coordinator === backCoordinator) {
                DesktopBackHandlerRegistry.coordinator = null
            }
        }
    }
}

