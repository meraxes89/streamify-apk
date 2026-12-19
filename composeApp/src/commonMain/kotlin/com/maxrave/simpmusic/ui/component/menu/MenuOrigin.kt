package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Origin metadata describing how a context menu was invoked so the root
 * overlay host can choose between [HeldContextMenu] (long-press lift) and
 * [IosMenuPopover] (anchored to `⋯` / `⋮` or bottom-end fallback).
 */
sealed interface MenuOrigin {
    val recordedAt: TimeMark
    val anchorBoundsInWindow: Rect

    data class AnchoredButton(
        override val anchorBoundsInWindow: Rect,
        override val recordedAt: TimeMark,
    ) : MenuOrigin

    @Stable
    class HeldItem(
        override val anchorBoundsInWindow: Rect,
        override val recordedAt: TimeMark,
        snapshot: ImageBitmap? = null,
        val cornerRadiusDp: Float = 12f,
    ) : MenuOrigin {
        /** Arrives on the frame after the long-press; cleared on overlay exit. */
        var snapshot: ImageBitmap? by mutableStateOf(snapshot)
            internal set

        fun dispose() {
            snapshot = null
        }
    }
}

/**
 * Single-slot registry bridging tap/long-press sites to `NowPlayingBottomSheet`
 * without altering any of its 66 caller signatures.
 *
 * Uses [TimeSource.Monotonic] so TTL checks work identically across Android,
 * Desktop, iOS, and WasmJS.
 */
@Stable
class MenuOriginRegistry(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private var pendingAnchor: MenuOrigin.AnchoredButton? = null
    private var pendingHeld: MenuOrigin.HeldItem? = null

    /**
     * Bounds of the row currently being snapshotted so its trailing `⋮` button
     * collapses to zero width via [Modifier.leftOutOfHeldPicture] for that frame.
     */
    var capturingBounds: Rect? by mutableStateOf(null)
        internal set

    /**
     * Bounds of the row currently lifted inside [HeldContextMenu] so the resting
     * source row hides cleanly beneath the menu instead of appearing twice.
     */
    var activeHeldBounds: Rect? by mutableStateOf(null)
        internal set

    fun recordAnchor(boundsInWindow: Rect) {
        pendingAnchor = MenuOrigin.AnchoredButton(
            anchorBoundsInWindow = boundsInWindow,
            recordedAt = timeSource.markNow(),
        )
    }

    fun recordHeldItem(
        boundsInWindow: Rect,
        snapshot: ImageBitmap? = null,
        cornerRadiusDp: Float = 12f,
    ): MenuOrigin.HeldItem {
        val item = MenuOrigin.HeldItem(
            anchorBoundsInWindow = boundsInWindow,
            recordedAt = timeSource.markNow(),
            snapshot = snapshot,
            cornerRadiusDp = cornerRadiusDp,
        )
        pendingHeld = item
        return item
    }

    /**
     * Atomically clears both slots and returns the freshest origin within [maxAge],
     * prioritizing [MenuOrigin.HeldItem] over [MenuOrigin.AnchoredButton].
     */
    fun consume(maxAge: Duration = DEFAULT_MAX_AGE): MenuOrigin? {
        val held = pendingHeld
        val anchor = pendingAnchor
        pendingHeld = null
        pendingAnchor = null

        val freshHeld = held?.takeIf { it.recordedAt.elapsedNow() <= maxAge }
        if (freshHeld != null) return freshHeld
        return anchor?.takeIf { it.recordedAt.elapsedNow() <= maxAge }
    }

    companion object {
        val DEFAULT_MAX_AGE: Duration = 1_500.milliseconds
    }
}

val LocalMenuOriginRegistry = staticCompositionLocalOf { MenuOriginRegistry() }

/**
 * Pure placement math for [IosMenuPopover] extracted so `commonTest` can verify
 * edge clamping and quadrant selection across 320..1280 dp viewports.
 */
data class IosMenuPlacement(
    val xPx: Int,
    val yPx: Int,
    val opensAbove: Boolean,
    val transformOriginX: Float,
    val transformOriginY: Float,
)

internal fun computeIosMenuPlacement(
    containerWidthPx: Int,
    containerHeightPx: Int,
    panelWidthPx: Int,
    panelHeightPx: Int,
    anchorBoundsLocal: Rect?,
    edgeMarginPx: Int,
    topSafePx: Int,
    bottomSafePx: Int,
): IosMenuPlacement {
    val maxX = (containerWidthPx - edgeMarginPx - panelWidthPx).coerceAtLeast(edgeMarginPx)
    val lowestY = (containerHeightPx - bottomSafePx - panelHeightPx).coerceAtLeast(topSafePx)
    val anchorRight = anchorBoundsLocal?.right?.roundToInt() ?: (containerWidthPx - edgeMarginPx)
    val xPx = (anchorRight - panelWidthPx).coerceIn(edgeMarginPx, maxX)

    // Lower-half anchors (e.g. main player ⋯) open above; upper-half anchors (e.g. row ⋮) hang below.
    val opensAbove = anchorBoundsLocal == null || anchorBoundsLocal.center.y >= containerHeightPx / 2f
    val yPx = if (opensAbove) {
        val desiredTop = (anchorBoundsLocal?.top?.roundToInt() ?: (containerHeightPx - bottomSafePx)) - panelHeightPx
        desiredTop.coerceIn(topSafePx, lowestY)
    } else {
        anchorBoundsLocal.top.roundToInt().coerceIn(topSafePx, lowestY)
    }

    return IosMenuPlacement(
        xPx = xPx,
        yPx = yPx,
        opensAbove = opensAbove,
        transformOriginX = 0.92f,
        transformOriginY = if (opensAbove) 0.96f else 0.04f,
    )
}

/**
 * Records this button's window bounds into [LocalMenuOriginRegistry] on
 * [PointerEventPass.Initial] without consuming the pointer event, so existing
 * `onClick` handlers stay untouched.
 */
@Composable
fun Modifier.menuAnchor(): Modifier {
    val registry = LocalMenuOriginRegistry.current
    val holder = remember { AnchorCoordinates() }
    return this
        .onPlaced { holder.coordinates = it }
        .pointerInput(registry) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                holder.coordinates?.takeIf { it.isAttached }?.let {
                    registry.recordAnchor(it.boundsInWindow())
                }
            }
        }
}

private class AnchorCoordinates {
    var coordinates: LayoutCoordinates? = null
}

/**
 * [combinedClickable] variant that also snapshots the item into a
 * [MenuOrigin.HeldItem] one frame after long-press so [HeldContextMenu] can
 * lift the exact row pixels off the page.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.longPressMenuOrigin(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    enabled: Boolean = true,
    liftPadding: PaddingValues = NoLiftPadding,
    cornerRadiusDp: Float = 12f,
): Modifier {
    val registry = LocalMenuOriginRegistry.current
    val capture = remember { HoldCapture() }
    val graphicsContext = LocalGraphicsContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    val longClick = onLongClick?.let { held ->
        {
            capture.coordinates?.takeIf { it.isAttached }?.let { coordinates ->
                val whole = Rect(coordinates.positionInWindow(), coordinates.size.toSize())
                with(density) {
                    capture.trimLeft = liftPadding.calculateLeftPadding(layoutDirection).toPx()
                    capture.trimRight = liftPadding.calculateRightPadding(layoutDirection).toPx()
                }
                val trimmed = Rect(
                    left = whole.left + capture.trimLeft,
                    top = whole.top,
                    right = whole.right - capture.trimRight,
                    bottom = whole.bottom,
                )
                val item = registry.recordHeldItem(
                    boundsInWindow = trimmed,
                    snapshot = null,
                    cornerRadiusDp = cornerRadiusDp,
                )
                registry.capturingBounds = item.anchorBoundsInWindow
                capture.activeBounds = item.anchorBoundsInWindow
                capture.pending = item
                capture.requests++
            }
            held()
        }
    }

    return this
        .onPlaced { capture.coordinates = it }
        .graphicsLayer {
            val active = registry.activeHeldBounds
            alpha = if (active != null && active == capture.activeBounds) 0f else 1f
        }
        .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = longClick)
        .drawWithContent {
            drawContent()
            val request = capture.requests
            if (request == capture.handled) return@drawWithContent
            capture.handled = request
            val item = capture.pending ?: return@drawWithContent
            capture.pending = null
            val layer = graphicsContext.createGraphicsLayer()
            val trimLeft = capture.trimLeft
            val width = (size.width - trimLeft - capture.trimRight).roundToInt().coerceAtLeast(1)
            val height = size.height.roundToInt().coerceAtLeast(1)
            val recorded =
                try {
                    layer.record(size = IntSize(width, height)) {
                        translate(left = -trimLeft) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    true
                } catch (_: Throwable) {
                    graphicsContext.releaseGraphicsLayer(layer)
                    if (registry.capturingBounds == item.anchorBoundsInWindow) {
                        registry.capturingBounds = null
                    }
                    false
                }
            if (!recorded) return@drawWithContent
            scope.launch {
                try {
                    item.snapshot = layer.toImageBitmap()
                } finally {
                    graphicsContext.releaseGraphicsLayer(layer)
                    if (registry.capturingBounds == item.anchorBoundsInWindow) {
                        registry.capturingBounds = null
                    }
                }
            }
        }
}

internal class HoldCapture {
    var coordinates: LayoutCoordinates? = null
    var pending: MenuOrigin.HeldItem? = null
    var activeBounds: Rect? = null
    var trimLeft = 0f
    var trimRight = 0f
    var requests by mutableIntStateOf(0)
    var handled = 0
}

private val NoLiftPadding = PaddingValues()

/**
 * Reusable long-press snapshot controller for rows that already own their own
 * [combinedClickable] (e.g. `SongFullWidthItems` with custom press-scale).
 */
@Stable
class MenuHoldCapture internal constructor(
    private val registry: MenuOriginRegistry,
    private val liftPadding: PaddingValues,
    private val cornerRadiusDp: Float,
) {
    internal val state = HoldCapture()
    internal var density: androidx.compose.ui.unit.Density? = null
    internal var layoutDirection: androidx.compose.ui.unit.LayoutDirection? = null

    fun capture() {
        val coordinates = state.coordinates?.takeIf { it.isAttached } ?: return
        val d = density ?: return
        val ld = layoutDirection ?: return
        val whole = Rect(coordinates.positionInWindow(), coordinates.size.toSize())
        with(d) {
            state.trimLeft = liftPadding.calculateLeftPadding(ld).toPx()
            state.trimRight = liftPadding.calculateRightPadding(ld).toPx()
        }
        val trimmed = Rect(
            left = whole.left + state.trimLeft,
            top = whole.top,
            right = whole.right - state.trimRight,
            bottom = whole.bottom,
        )
        val item = registry.recordHeldItem(
            boundsInWindow = trimmed,
            snapshot = null,
            cornerRadiusDp = cornerRadiusDp,
        )
        registry.capturingBounds = item.anchorBoundsInWindow
        state.activeBounds = item.anchorBoundsInWindow
        state.pending = item
        state.requests++
    }
}

@Composable
fun rememberMenuHoldCapture(
    liftPadding: PaddingValues = NoLiftPadding,
    cornerRadiusDp: Float = 12f,
): MenuHoldCapture {
    val registry = LocalMenuOriginRegistry.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    return remember(registry, liftPadding, cornerRadiusDp) {
        MenuHoldCapture(registry, liftPadding, cornerRadiusDp)
    }.also {
        it.density = density
        it.layoutDirection = layoutDirection
    }
}

@Composable
fun Modifier.captureHeldOrigin(holdCapture: MenuHoldCapture): Modifier {
    val registry = LocalMenuOriginRegistry.current
    val graphicsContext = LocalGraphicsContext.current
    val scope = rememberCoroutineScope()
    val capture = holdCapture.state
    return this
        .onPlaced { capture.coordinates = it }
        .graphicsLayer {
            val active = registry.activeHeldBounds
            alpha = if (active != null && active == capture.activeBounds) 0f else 1f
        }
        .drawWithContent {
            drawContent()
            val request = capture.requests
            if (request == capture.handled) return@drawWithContent
            capture.handled = request
            val item = capture.pending ?: return@drawWithContent
            capture.pending = null
            val layer = graphicsContext.createGraphicsLayer()
            val trimLeft = capture.trimLeft
            val width = (size.width - trimLeft - capture.trimRight).roundToInt().coerceAtLeast(1)
            val height = size.height.roundToInt().coerceAtLeast(1)
            val recorded =
                try {
                    layer.record(size = IntSize(width, height)) {
                        translate(left = -trimLeft) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    true
                } catch (_: Throwable) {
                    graphicsContext.releaseGraphicsLayer(layer)
                    if (registry.capturingBounds == item.anchorBoundsInWindow) {
                        registry.capturingBounds = null
                    }
                    false
                }
            if (!recorded) return@drawWithContent
            scope.launch {
                try {
                    item.snapshot = layer.toImageBitmap()
                } finally {
                    graphicsContext.releaseGraphicsLayer(layer)
                    if (registry.capturingBounds == item.anchorBoundsInWindow) {
                        registry.capturingBounds = null
                    }
                }
            }
        }
}

/**
 * Collapses a row's trailing `⋮` button to zero width while its parent row is
 * being snapshotted for [HeldContextMenu], so the lifted card shows a clean
 * item without a redundant menu trigger.
 */
@Composable
fun Modifier.leftOutOfHeldPicture(): Modifier {
    val registry = LocalMenuOriginRegistry.current
    val position = remember { HeldPosition() }
    return this
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val capturing = registry.capturingBounds
            if (capturing != null && position.center?.let(capturing::contains) == true) {
                layout(0, placeable.height) {}
            } else {
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
        }
        .onPlaced { position.center = it.boundsInWindow().center }
}

private class HeldPosition {
    var center: Offset? = null
}
