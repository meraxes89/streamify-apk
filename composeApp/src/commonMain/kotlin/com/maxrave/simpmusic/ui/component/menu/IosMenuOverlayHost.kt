package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import com.streamify.navigation.BackLayer
import com.streamify.navigation.PlatformPredictiveBackHandler

/** Lifecycle phase of a single [MenuSession] rendered by [IosMenuOverlayHost]. */
enum class MenuPhase {
    Active,
    Exiting,
}

/** Pure-value snapshot representing one menu presentation inside [IosMenuOverlayHost]. */
@Immutable
data class MenuSession<T : Any>(
    val id: Long,
    val request: T,
    val phase: MenuPhase,
)

/**
 * Pure state-machine holder tracking at most one [active] and one [exiting] menu session.
 *
 * When a session exits or is replaced, it is immediately demoted to [exiting] (where the host
 * strips all pointer-input modifiers) so the next menu or underlying list is interactive on frame 0.
 */
@Stable
internal class MenuSessionState<T : Any> {
    private var nextId = 1L

    var active: MenuSession<T>? by mutableStateOf(null)
        private set

    var exiting: MenuSession<T>? by mutableStateOf(null)
        private set

    fun sync(request: T?) {
        val current = active
        if (request == null) {
            if (current != null) {
                exiting = current.copy(phase = MenuPhase.Exiting)
                active = null
            }
            return
        }
        if (current != null && current.request === request) {
            return
        }
        if (current != null) {
            exiting = current.copy(phase = MenuPhase.Exiting)
        }
        active = MenuSession(
            id = nextId++,
            request = request,
            phase = MenuPhase.Active,
        )
    }

    fun onExitFinished(sessionId: Long) {
        if (exiting?.id == sessionId) {
            exiting = null
        }
    }
}

/**
 * Payload currently displayed inside the root-window [IosMenuOverlayHost].
 */
@Stable
class IosMenuOverlayEntry(
    val id: Any,
    val origin: MenuOrigin?,
    val preferOpaqueOverVideo: Boolean = false,
    val forceDark: Boolean = false,
    val onDismiss: () -> Unit,
    val content: @Composable () -> Unit,
)

/**
 * Single-slot controller hoisted at the root of `App.kt` so any screen (including
 * `NowPlayingBottomSheet` inside `PlayerBottomSheet`) can render frosted menus
 * inside the **same** Compose window without creating a separate OS Popup/Dialog.
 */
@Stable
class IosMenuOverlayController {
    internal val sessions = MenuSessionState<IosMenuOverlayEntry>()

    var activeEntry: IosMenuOverlayEntry? by mutableStateOf(null)
        private set

    fun show(entry: IosMenuOverlayEntry) {
        activeEntry = entry
        sessions.sync(entry)
    }

    fun dismiss(id: Any? = null) {
        val current = activeEntry ?: return
        if (id == null || current.id == id) {
            activeEntry = null
            sessions.sync(null)
        }
    }

    fun requestDismiss() {
        val current = activeEntry ?: return
        current.onDismiss()
    }
}

val LocalMenuOverlayController = staticCompositionLocalOf<IosMenuOverlayController?> { null }

/**
 * Root-window overlay host mounted in [GlassBackdropHost]'s sibling `overlay` slot.
 *
 * Uses a single-session state machine ([MenuSessionState]) keyed by `session.id`:
 * - Exiting sessions are strictly non-interactive so closing animations never block input.
 * - Switching between popover and held menus never reuses `Animatable` or scroll state.
 */
@Composable
fun IosMenuOverlayHost(
    controller: IosMenuOverlayController,
    modifier: Modifier = Modifier,
) {
    val sessions = controller.sessions
    val activeSession = sessions.active
    val exitingSession = sessions.exiting
    val glassBackdrop = LocalGlassBackdrop.current

    // Capture the root content layer once per modal session open. Normal scrolling
    // pays zero GraphicsLayer.record overhead because recording is only armed for
    // the single frame between beginCapture and commitCapture.
    LaunchedEffect(activeSession?.id, glassBackdrop.frozenBackdrop, glassBackdrop.liveBlurSupported) {
        val session = activeSession ?: return@LaunchedEffect
        val frozen = glassBackdrop.frozenBackdrop ?: return@LaunchedEffect
        if (!glassBackdrop.liveBlurSupported) return@LaunchedEffect
        frozen.beginCapture(session.id)
        withFrameNanos { }
        frozen.commitCapture(session.id)
    }

    PlatformPredictiveBackHandler(
        layer = BackLayer.OVERLAY_MENU,
        enabled = activeSession != null,
        onProgress = {},
        onCancel = {},
        onCommit = { controller.requestDismiss() },
    )

    Box(modifier = modifier.fillMaxSize()) {
        if (exitingSession != null) {
            key(exitingSession.id) {
                MenuSessionContent(
                    session = exitingSession,
                    onDismiss = {},
                    onExitComplete = {
                        sessions.onExitFinished(exitingSession.id)
                        glassBackdrop.frozenBackdrop?.release(exitingSession.id)
                    },
                )
            }
        }
        if (activeSession != null) {
            key(activeSession.id) {
                MenuSessionContent(
                    session = activeSession,
                    onDismiss = { controller.requestDismiss() },
                    onExitComplete = null,
                )
            }
        }
    }
}

@Composable
private fun MenuSessionContent(
    session: MenuSession<IosMenuOverlayEntry>,
    onDismiss: () -> Unit,
    onExitComplete: (() -> Unit)?,
) {
    val entry = session.request
    val isActive = session.phase == MenuPhase.Active
    val heldOrigin = entry.origin as? MenuOrigin.HeldItem
    val anchorOrigin = entry.origin as? MenuOrigin.AnchoredButton

    if (heldOrigin != null) {
        HeldContextMenu(
            item = entry,
            held = heldOrigin,
            isActive = isActive,
            onDismiss = onDismiss,
            onExitComplete = onExitComplete,
            preferOpaqueOverVideo = entry.preferOpaqueOverVideo,
            forceDark = entry.forceDark,
            content = { current -> current.content() },
        )
    } else {
        IosMenuPopover(
            item = entry,
            anchor = anchorOrigin,
            isActive = isActive,
            onDismiss = onDismiss,
            onExitComplete = onExitComplete,
            preferOpaqueOverVideo = entry.preferOpaqueOverVideo,
            forceDark = entry.forceDark,
            content = { current -> current.content() },
        )
    }
}
