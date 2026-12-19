package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.streamify.navigation.PlatformPredictiveBackHandler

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
    var activeEntry: IosMenuOverlayEntry? by mutableStateOf(null)
        private set

    fun show(entry: IosMenuOverlayEntry) {
        activeEntry = entry
    }

    fun dismiss(id: Any? = null) {
        val current = activeEntry ?: return
        if (id == null || current.id == id) {
            activeEntry = null
        }
    }

    fun requestDismiss() {
        val current = activeEntry ?: return
        current.onDismiss()
    }
}

val LocalMenuOverlayController = staticCompositionLocalOf<IosMenuOverlayController?> { null }

/**
 * Root-window overlay host mounted inside `App.kt` above both `NavHost` and
 * `PlayerBottomSheet`. Handles predictive back dismissal and routes to either
 * [HeldContextMenu] (long-press lift) or [IosMenuPopover] (`⋯`/`⋮`/fallback).
 */
@Composable
fun IosMenuOverlayHost(
    controller: IosMenuOverlayController,
    modifier: Modifier = Modifier,
) {
    val entry = controller.activeEntry
    val heldOrigin = entry?.origin as? MenuOrigin.HeldItem
    val anchorOrigin = entry?.origin as? MenuOrigin.AnchoredButton

    PlatformPredictiveBackHandler(
        enabled = entry != null,
        onProgress = {},
        onCancel = {},
        onCommit = { controller.requestDismiss() },
    )

    Box(modifier = modifier.fillMaxSize()) {
        IosMenuPopover(
            item = entry?.takeIf { heldOrigin == null },
            anchor = anchorOrigin,
            onDismiss = { controller.requestDismiss() },
            preferOpaqueOverVideo = entry?.preferOpaqueOverVideo ?: false,
            forceDark = entry?.forceDark ?: false,
            content = { current -> current.content() },
        )
        HeldContextMenu(
            item = entry?.takeIf { heldOrigin != null },
            held = heldOrigin,
            onDismiss = { controller.requestDismiss() },
            preferOpaqueOverVideo = entry?.preferOpaqueOverVideo ?: false,
            forceDark = entry?.forceDark ?: false,
            content = { current -> current.content() },
        )
    }
}
