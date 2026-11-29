package com.streamify.graphics.api

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import kotlin.concurrent.Volatile
import kotlinx.coroutines.channels.Channel

/**
 * Live offscreen backdrop capture feeding the Sovereign GPU Engine's
 * refraction pipeline (S24 Track B).
 *
 * `GraphicsLayer.toImageBitmap()` is a suspend API — layer pixels are only
 * reachable **outside** the draw phase. This holder pairs the captured
 * layer with its latest snapshot: [rememberGlassBackdrop] drives the
 * capture on the composition's animation frame clock (never inside a draw
 * pass and respecting `DesktopFrameGovernor`), and the engine's draw phase
 * reads [latestForDraw] — zero allocation, zero recomposition.
 *
 * Constructed exclusively by [rememberGlassBackdrop].
 */
class GlassBackdropSnapshot internal constructor(
    internal val layer: GraphicsLayer,
) {

    private val captureSignals = Channel<Unit>(Channel.CONFLATED)

    /** Draw-phase snapshot counter so sibling glass drawers invalidate on fresh captures without recomposition. */
    private val versionState = mutableLongStateOf(0L)

    /**
     * Latest captured backdrop pixels — a new [ImageBitmap] instance per
     * capture tick. The engine re-renders its offscreen pass only when
     * this identity changes; unchanged frames reuse the cached result.
     */
    @Volatile
    internal var latestInternal: ImageBitmap? = null

    /** Marks the backing [GraphicsLayer] dirty so an on-demand capture loop snapshots it on the next governed frame. */
    fun requestCapture() {
        captureSignals.trySend(Unit)
    }

    /** Draw-phase reader subscribing only to the Draw scope (zero recompositions). */
    internal fun latestForDraw(): ImageBitmap? {
        versionState.longValue
        return latestInternal
    }

    internal suspend fun awaitCaptureRequest() {
        captureSignals.receive()
    }

    internal fun update(bitmap: ImageBitmap?) {
        if (bitmap != null) {
            latestInternal = bitmap
            versionState.longValue++
        }
    }
}

/**
 * Captures [backdrop] off the draw phase and feeds the engine's offscreen
 * refraction / DRS pipeline (S24 Track B).
 *
 * Uses [withInfiniteAnimationFrameNanos] so Desktop's `DesktopFrameGovernor`
 * can throttle unfocused windows and pause off-screen windows. When
 * [captureOnDemand] is `true`, captures run only after [GlassBackdropSnapshot.requestCapture]
 * signals that the backing layer re-recorded, keeping idle frame cost at zero.
 */
@Composable
fun rememberGlassBackdrop(
    backdrop: GraphicsLayer,
    captureOnDemand: Boolean = false,
): GlassBackdropSnapshot {
    val holder = remember(backdrop) {
        GlassBackdropSnapshot(backdrop).apply {
            if (captureOnDemand) requestCapture()
        }
    }
    LaunchedEffect(backdrop, captureOnDemand) {
        while (true) {
            if (captureOnDemand) {
                holder.awaitCaptureRequest()
            }
            withInfiniteAnimationFrameNanos { }
            // Off the draw phase by contract: this suspend rasterization is
            // the "adapter querying" the engine invariants demand outside
            // the draw pass. Failures (unrecorded layer, disposed layer)
            // keep the previous snapshot — the stopgap lane covers the rest.
            runCatching { backdrop.toImageBitmap() }.getOrNull()
                ?.let(holder::update)
        }
    }
    return holder
}
