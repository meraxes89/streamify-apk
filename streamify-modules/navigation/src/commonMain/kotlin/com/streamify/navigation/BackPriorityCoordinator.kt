package com.streamify.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Semantic Z-order layers for in-app back handling.
 *
 * `NavHost` sits implicitly below all entries (priority `0`). Cross-layer resolution
 * strictly follows [priority]; ties within the same layer break by monotonic activation
 * sequence (LIFO).
 */
enum class BackLayer(
    val priority: Int,
) {
    SCREEN_MODE(100),
    PLAYER_SHEET(200),
    PLAYER_SUB_PANEL(300),
    MODAL_SHEET(400),
    OVERLAY_MENU(500),
}

/**
 * Platform-neutral snapshot of a predictive back gesture event.
 */
data class PlatformBackEvent(
    val touchX: Float = 0f,
    val touchY: Float = 0f,
    val progress: Float = 0f,
    val swipeEdge: Int = 0,
)

/**
 * Receiver for predictive and discrete back gestures dispatched by [BackPriorityCoordinator].
 */
interface BackGestureHandler {
    fun onBackStarted(event: PlatformBackEvent) {}

    fun onBackProgressed(event: PlatformBackEvent) {}

    fun onBackCancelled() {}

    fun onBackCommitted()
}

internal data class BackRegistration(
    val id: Long,
    val layer: BackLayer,
    val seq: Long,
    val enabled: Boolean,
    val handler: BackGestureHandler,
)

/**
 * Single KMP Z-order arbiter for back handling across Android, Desktop JVM, iOS, and WasmJS.
 *
 * All mutations must happen on the Main thread.
 */
class BackPriorityCoordinator {
    private val entries = mutableMapOf<Long, BackRegistration>()
    private var nextId = 0L
    private var nextSeq = 0L

    private val _hasActiveHandler = MutableStateFlow(false)
    val hasActiveHandler: StateFlow<Boolean> = _hasActiveHandler.asStateFlow()

    /** Hook installed by `AndroidBackBridge` to re-promote itself above `NavHost`. */
    internal var onPromoteBridge: (() -> Unit)? = null

    fun register(
        layer: BackLayer,
        enabled: Boolean,
        handler: BackGestureHandler,
    ): Long {
        val id = ++nextId
        val seq = if (enabled) ++nextSeq else 0L
        entries[id] =
            BackRegistration(
                id = id,
                layer = layer,
                seq = seq,
                enabled = enabled,
                handler = handler,
            )
        refreshHasActiveHandler()
        return id
    }

    fun update(
        id: Long,
        layer: BackLayer,
        enabled: Boolean,
        handler: BackGestureHandler,
    ) {
        val existing = entries[id] ?: return
        val seq = if (enabled && !existing.enabled) ++nextSeq else existing.seq
        entries[id] =
            BackRegistration(
                id = id,
                layer = layer,
                seq = seq,
                enabled = enabled,
                handler = handler,
            )
        refreshHasActiveHandler()
    }

    fun unregister(id: Long) {
        if (entries.remove(id) != null) {
            refreshHasActiveHandler()
        }
    }

    internal fun topActive(): BackRegistration? =
        entries.values
            .asSequence()
            .filter { it.enabled }
            .maxWithOrNull(compareBy<BackRegistration> { it.layer.priority }.thenBy { it.seq })

    /**
     * Commit-only dispatch for platforms without native predictive back (JVM, iOS, WasmJS).
     * Returns `true` if a coordinator handler consumed the back event.
     */
    fun dispatchBack(): Boolean {
        val winner = topActive() ?: return false
        winner.handler.onBackCommitted()
        return true
    }

    /**
     * Asks the active platform bridge (Android) to move itself back to the top of
     * `OnBackPressedDispatcher` so it stays strictly above `NavHost`.
     */
    fun ensureBridgeAboveNavHost() {
        onPromoteBridge?.invoke()
    }

    private fun refreshHasActiveHandler() {
        _hasActiveHandler.value = (topActive() != null)
    }
}

/**
 * Pure state machine backing `AndroidBackBridge` so in-flight gesture pinning and deferred
 * bridge promotion can be unit-tested without an Android runtime.
 */
internal class BackBridgeDispatchSession(
    private val coordinator: BackPriorityCoordinator,
    private val onPromoteNow: () -> Unit,
    private val onEnabledChanged: (Boolean) -> Unit,
) {
    private var inFlight: BackRegistration? = null
    private var pendingPromotion = false

    val hasInFlightGesture: Boolean
        get() = inFlight != null

    fun promoteToTop() {
        if (inFlight != null) {
            pendingPromotion = true
            return
        }
        onPromoteNow()
    }

    fun handleOnBackStarted(event: PlatformBackEvent) {
        val winner = coordinator.topActive() ?: return
        inFlight = winner
        winner.handler.onBackStarted(event)
    }

    fun handleOnBackProgressed(event: PlatformBackEvent) {
        inFlight?.handler?.onBackProgressed(event)
    }

    fun handleOnBackCancelled() {
        inFlight?.handler?.onBackCancelled()
        finishGesture()
    }

    fun handleOnBackPressed() {
        val target = inFlight ?: coordinator.topActive()
        try {
            target?.handler?.onBackCommitted()
        } finally {
            finishGesture()
        }
    }

    private fun finishGesture() {
        inFlight = null
        onEnabledChanged(coordinator.hasActiveHandler.value)
        if (pendingPromotion) {
            pendingPromotion = false
            promoteToTop()
        }
    }
}

val LocalBackCoordinator: ProvidableCompositionLocal<BackPriorityCoordinator?> =
    staticCompositionLocalOf { null }

@Composable
fun rememberBackPriorityCoordinator(): BackPriorityCoordinator = remember { BackPriorityCoordinator() }

/**
 * Installs the platform bridge connecting system back dispatch to [coordinator].
 * Android registers a single persistent predictive-capable `OnBackPressedCallback`;
 * JVM, iOS, and WasmJS dispatch through [BackPriorityCoordinator.dispatchBack] from their
 * host back hooks.
 */
@Composable
expect fun InstallPlatformBackBridge(coordinator: BackPriorityCoordinator)

@Composable
internal fun RegisterCoordinatorBackHandler(
    coordinator: BackPriorityCoordinator,
    layer: BackLayer,
    enabled: Boolean,
    handler: BackGestureHandler,
) {
    val registrationId =
        remember(coordinator) {
            LongArray(1)
        }
    DisposableEffect(coordinator) {
        val id = coordinator.register(layer = layer, enabled = enabled, handler = handler)
        registrationId[0] = id
        onDispose {
            coordinator.unregister(id)
            registrationId[0] = 0L
        }
    }
    DisposableEffect(coordinator, layer, enabled, handler) {
        val id = registrationId[0]
        if (id != 0L) {
            coordinator.update(id = id, layer = layer, enabled = enabled, handler = handler)
        }
        onDispose {}
    }
}

@Composable
fun CoordinatorBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    val coordinator = LocalBackCoordinator.current ?: return
    val currentOnBack by rememberUpdatedState(onBack)
    val handler =
        remember {
            object : BackGestureHandler {
                override fun onBackCommitted() {
                    currentOnBack()
                }
            }
        }
    RegisterCoordinatorBackHandler(
        coordinator = coordinator,
        layer = layer,
        enabled = enabled,
        handler = handler,
    )
}

@Composable
fun CoordinatorPredictiveBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onCancel: () -> Unit,
    onCommit: () -> Unit,
) {
    val coordinator = LocalBackCoordinator.current ?: return
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val handler =
        remember {
            object : BackGestureHandler {
                override fun onBackProgressed(event: PlatformBackEvent) {
                    currentOnProgress(event.progress)
                }

                override fun onBackCancelled() {
                    currentOnCancel()
                }

                override fun onBackCommitted() {
                    currentOnCommit()
                }
            }
        }
    RegisterCoordinatorBackHandler(
        coordinator = coordinator,
        layer = layer,
        enabled = enabled,
        handler = handler,
    )
}