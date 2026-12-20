package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * Explicit backdrop sampling mode so modal surfaces never pay a live per-frame
 * blur tax for a background that is frozen behind them.
 */
enum class BackdropMode {
    /** Capture once per modal session and sample the cached snapshot for free. */
    FrozenSnapshot,

    /** Continuous live blur via Haze 2.0 (miniplayer, bars, persistent chrome). */
    Live,
}

/**
 * Single-owner specification for a frosted glass surface.
 *
 * Callers never attach a separate `.background(...)` coat alongside a glass
 * modifier: [tintColor] is applied **once** when glass is active, and
 * [fallbackColor] is applied **only** when glass is unavailable.
 */
@Immutable
data class GlassSurfaceSpec(
    val blurRadius: Dp,
    val saturation: Float,
    val tintColor: Color,
    val fallbackColor: Color,
    val borderTopColor: Color,
    val borderBottomColor: Color,
    val mode: BackdropMode,
) {
    /** Returns the single active overlay color for the given capability flag. */
    fun activeOverlayColor(glassActive: Boolean): Color =
        if (glassActive) tintColor else fallbackColor
}

/**
 * Calibrated menu material specs tuned for BitChord vibrancy parity.
 */
object MenuGlassSpecs {
    private val DarkBase = Color(0xFF141418)
    private val DarkOpaqueBase = Color(0xFF16161B)
    private val LightBase = Color(0xFFF5F5F7)
    private val LightOpaqueBase = Color(0xFFF8F8FA)

    fun popoverCard(dark: Boolean): GlassSurfaceSpec = GlassSurfaceSpec(
        blurRadius = 22.dp,
        saturation = 1.8f,
        tintColor = if (dark) DarkBase.copy(alpha = 0.60f) else LightBase.copy(alpha = 0.68f),
        fallbackColor = if (dark) DarkOpaqueBase.copy(alpha = 0.94f) else LightOpaqueBase.copy(alpha = 0.96f),
        borderTopColor = if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f),
        borderBottomColor = if (dark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.04f),
        mode = BackdropMode.FrozenSnapshot,
    )

    fun heldCard(dark: Boolean): GlassSurfaceSpec = GlassSurfaceSpec(
        blurRadius = 20.dp,
        saturation = 1.8f,
        tintColor = if (dark) DarkBase.copy(alpha = 0.54f) else LightBase.copy(alpha = 0.66f),
        fallbackColor = if (dark) DarkOpaqueBase.copy(alpha = 0.95f) else LightOpaqueBase.copy(alpha = 0.96f),
        borderTopColor = if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f),
        borderBottomColor = if (dark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.04f),
        mode = BackdropMode.FrozenSnapshot,
    )

    fun heldScrim(dark: Boolean): GlassSurfaceSpec = GlassSurfaceSpec(
        blurRadius = 24.dp,
        saturation = 1.35f,
        tintColor = if (dark) Color.Black.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.14f),
        fallbackColor = if (dark) Color.Black.copy(alpha = 0.62f) else Color.Black.copy(alpha = 0.34f),
        borderTopColor = Color.Transparent,
        borderBottomColor = Color.Transparent,
        mode = BackdropMode.FrozenSnapshot,
    )

    fun popoverScrim(dark: Boolean): GlassSurfaceSpec = GlassSurfaceSpec(
        blurRadius = 0.dp,
        saturation = 1f,
        tintColor = if (dark) Color.Black.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.14f),
        fallbackColor = if (dark) Color.Black.copy(alpha = 0.52f) else Color.Black.copy(alpha = 0.28f),
        borderTopColor = Color.Transparent,
        borderBottomColor = Color.Transparent,
        mode = BackdropMode.FrozenSnapshot,
    )
}

/**
 * Pure-state holder for the single cached backdrop snapshot captured when a
 * modal [MenuSession] opens. Recording is only armed while [isRecordingArmed]
 * is true so normal app scrolling pays zero `GraphicsLayer.record` overhead.
 */
@Stable
class FrozenBackdropState(
    internal val contentLayer: GraphicsLayer? = null,
) {
    /** Session ID that owns the currently cached [snapshot], if any. */
    var ownerSessionId: Long? by mutableStateOf(null)
        private set

    /** Captured snapshot bitmap shared by all glass layers of the active session. */
    var snapshot: ImageBitmap? by mutableStateOf(null)
        private set

    /** Window-space origin of the recorded host content box, read in draw phase. */
    var hostOffsetInWindow: Offset = Offset.Zero

    /** True only during the single frame armed to record the snapshot. */
    internal var isRecordingArmed: Boolean by mutableStateOf(false)

    /** Arms recording for [sessionId]; caller waits one frame before calling [commitCapture]. */
    fun beginCapture(sessionId: Long) {
        if (ownerSessionId == sessionId && snapshot != null) return
        ownerSessionId = sessionId
        isRecordingArmed = true
    }

    /** Completes a capture from [contentLayer] and disarms per-frame recording. */
    suspend fun commitCapture(sessionId: Long): Boolean {
        if (ownerSessionId != sessionId) return false
        val layer = contentLayer ?: run {
            isRecordingArmed = false
            return false
        }
        return try {
            val bitmap = layer.toImageBitmap()
            if (ownerSessionId == sessionId) {
                snapshot = bitmap
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            if (ownerSessionId == sessionId) {
                isRecordingArmed = false
            }
        }
    }

    /** Releases the cached snapshot when [sessionId] finishes exiting. */
    fun release(sessionId: Long) {
        if (ownerSessionId == sessionId) {
            ownerSessionId = null
            snapshot = null
            isRecordingArmed = false
        }
    }

    /** Test/helper setter to inject a pre-captured snapshot without a GPU layer. */
    internal fun installSnapshotForTest(sessionId: Long, bitmap: ImageBitmap?) {
        ownerSessionId = sessionId
        snapshot = bitmap
        isRecordingArmed = false
    }
}

/**
 * Capability handle for glass blur above a [GlassBackdropHost] source tree.
 *
 * Descendants inside `content` always receive [Unavailable] so a surface can never
 * accidentally blur its own ancestor `hazeSource`.
 */
@Immutable
data class GlassBackdrop(
    val hazeState: HazeState?,
    val frozenBackdrop: FrozenBackdropState?,
    val liveBlurSupported: Boolean,
) {
    val canRenderGlass: Boolean
        get() = liveBlurSupported && (frozenBackdrop != null || hazeState != null)

    companion object {
        val Unavailable = GlassBackdrop(
            hazeState = null,
            frozenBackdrop = null,
            liveBlurSupported = false,
        )
    }
}

val LocalGlassBackdrop = staticCompositionLocalOf { GlassBackdrop.Unavailable }

/**
 * Two-slot root container that makes glass blur topology structurally unbreakable:
 * - [content] is wrapped in `Modifier.hazeSource(hazeState)` and a capture hook
 *   that only records into [FrozenBackdropState.contentLayer] during the single
 *   frame armed on modal session open.
 * - [overlay] is guaranteed to be a sibling above `hazeSource` and is the only scope
 *   where [LocalGlassBackdrop.current.canRenderGlass] can be `true`.
 */
@Composable
fun GlassBackdropHost(
    liveBlurSupported: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val hazeState = rememberHazeState()
    val contentLayer = rememberGraphicsLayer()
    val frozenBackdrop = remember(contentLayer) { FrozenBackdropState(contentLayer) }

    Box(modifier = modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalGlassBackdrop provides GlassBackdrop.Unavailable) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { frozenBackdrop.hostOffsetInWindow = it.positionInWindow() }
                    .hazeSource(hazeState)
                    .drawWithContent {
                        if (frozenBackdrop.isRecordingArmed) {
                            contentLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(contentLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                content()
            }
        }

        val backdrop = remember(hazeState, frozenBackdrop, liveBlurSupported) {
            GlassBackdrop(
                hazeState = hazeState,
                frozenBackdrop = frozenBackdrop,
                liveBlurSupported = liveBlurSupported,
            )
        }
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            overlay()
        }
    }
}
