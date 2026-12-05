package com.streamify.sdui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.streamify.navigation.StreamifyNavigator
import com.streamify.sdui.SduiMediaActionHandler
import com.streamify.sdui.SduiMediaContextRegistry
import com.streamify.sdui.SduiPlaybackStatePort
import com.streamify.sdui.SduiScreenCoordinator
import com.streamify.sdui.SduiScreenUiState
import com.streamify.sdui.compose.render.SduiOverlayHost
import com.streamify.sdui.compose.render.SduiRenderContext
import com.streamify.sdui.compose.render.SduiScreen
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPageResult
import com.streamify.sdui.core.ports.SduiClockPort
import kotlinx.serialization.json.JsonObject
import org.koin.compose.koinInject

/**
 * Screen-scoped bindings supplied by a host screen to [SduiHostedScreen].
 */
data class SduiScreenBindings(
    val slotContent: Map<String, @Composable (LocalSlot, SduiRenderContext) -> Unit> = emptyMap(),
    val pageLoaders: Map<String, suspend (Int) -> SduiPageResult<Map<String, SduiValue>>?> = emptyMap(),
    val customHandlers: Map<String, (JsonObject?, SduiRenderContext) -> Unit> = emptyMap(),
    val mediaActionHandler: SduiMediaActionHandler? = null,
    val mediaRegistry: SduiMediaContextRegistry = SduiMediaContextRegistry(),
)

/**
 * Shared SDUI screen host wrapping [nativeFallback]. Handles coordinator loading, mount-pinned
 * revisions, pre-render [SduiCircuitBreaker] clearing via `withFrameNanos`, overlay hosting,
 * and automatic [SduiMediaContextRegistry] cleanup on disposal.
 */
@Composable
fun SduiHostedScreen(
    screenId: String,
    modifier: Modifier = Modifier,
    entityKey: String? = null,
    initialParams: Map<String, String> = emptyMap(),
    navigator: StreamifyNavigator? = null,
    navController: NavController? = null,
    backdrop: PlatformBackdrop? = null,
    bindings: SduiScreenBindings = SduiScreenBindings(),
    nativeFallback: @Composable () -> Unit,
) {
    val coordinator: SduiScreenCoordinator? = koinInject<SduiScreenCoordinator?>()
    val clock: SduiClockPort? = koinInject<SduiClockPort?>()
    val playbackStatePort: SduiPlaybackStatePort? = koinInject<SduiPlaybackStatePort?>()
    val coroutineScope = rememberCoroutineScope()

    DisposableEffect(screenId, entityKey) {
        onDispose {
            bindings.mediaRegistry.clear()
        }
    }

    if (coordinator == null || clock == null) {
        nativeFallback()
        return
    }

    val sduiState by coordinator.stateFor(screenId).collectAsState()
    LaunchedEffect(coordinator, screenId, entityKey) {
        coordinator.loadScreen(
            screenId = screenId,
            allowHotSwap = false,
            entityKey = entityKey,
            initialParams = initialParams,
        )
    }

    val ready = sduiState as? SduiScreenUiState.Ready
    if (ready != null) {
        var overlayDismissed by remember(ready.revision) { mutableStateOf(false) }
        val ports =
            remember(
                navigator,
                navController,
                backdrop,
                bindings,
                playbackStatePort,
                coroutineScope,
            ) {
                StreamifySduiComposePorts(
                    navigator = navigator,
                    navController = navController,
                    backdrop = backdrop,
                    slotContent = bindings.slotContent,
                    pageLoaders = bindings.pageLoaders,
                    customHandlers = bindings.customHandlers,
                    mediaRegistry = bindings.mediaRegistry,
                    mediaActionHandler = bindings.mediaActionHandler,
                    playbackStatePort = playbackStatePort,
                    scope = coroutineScope,
                )
            }
        SduiScreen(
            runtime = ready.runtime,
            ports = ports,
            clock = clock,
            modifier = modifier,
        )
        if (!overlayDismissed) {
            SduiOverlayHost(
                runtime = ready.runtime,
                ports = ports,
                clock = clock,
                onDismiss = { overlayDismissed = true },
            )
        }
        LaunchedEffect(ready.revision) {
            withFrameNanos { }
            coordinator.markRenderHealthy(screenId, ready.revision)
        }
    } else {
        nativeFallback()
    }
}

/**
 * Low-frequency overlay host for [com.streamify.sdui.SduiRuntimeConfig.PLAYER_OVERLAYS_SCREEN_ID].
 * Renders only [SduiOverlayHost] (sheets/banners) and never replaces the 60 Hz native player.
 */
@Composable
fun SduiPlayerOverlayHost(
    screenId: String = com.streamify.sdui.SduiRuntimeConfig.PLAYER_OVERLAYS_SCREEN_ID,
    navigator: StreamifyNavigator? = null,
    navController: NavController? = null,
    bindings: SduiScreenBindings = SduiScreenBindings(),
) {
    val coordinator: SduiScreenCoordinator? = koinInject<SduiScreenCoordinator?>()
    val clock: SduiClockPort? = koinInject<SduiClockPort?>()
    val playbackStatePort: SduiPlaybackStatePort? = koinInject<SduiPlaybackStatePort?>()
    val coroutineScope = rememberCoroutineScope()

    if (coordinator == null || clock == null) return
    val sduiState by coordinator.stateFor(screenId).collectAsState()
    LaunchedEffect(coordinator, screenId) {
        coordinator.loadScreen(screenId = screenId, allowHotSwap = false)
    }
    val ready = sduiState as? SduiScreenUiState.Ready ?: return
    var overlayDismissed by remember(ready.revision) { mutableStateOf(false) }
    if (!overlayDismissed) {
        val ports = remember(navigator, navController, bindings, playbackStatePort, coroutineScope) {
            StreamifySduiComposePorts(
                navigator = navigator,
                navController = navController,
                slotContent = bindings.slotContent,
                pageLoaders = bindings.pageLoaders,
                customHandlers = bindings.customHandlers,
                mediaRegistry = bindings.mediaRegistry,
                mediaActionHandler = bindings.mediaActionHandler,
                playbackStatePort = playbackStatePort,
                scope = coroutineScope,
            )
        }
        SduiOverlayHost(
            runtime = ready.runtime,
            ports = ports,
            clock = clock,
            onDismiss = { overlayDismissed = true },
        )
        LaunchedEffect(ready.revision) {
            withFrameNanos { }
            coordinator.markRenderHealthy(screenId, ready.revision)
        }
    }
}