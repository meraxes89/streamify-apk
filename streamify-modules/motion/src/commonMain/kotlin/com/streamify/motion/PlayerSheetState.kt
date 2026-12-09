package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Anchor constants for [PlayerSheetState].
 */
object PlayerSheetAnchor {
    const val DISMISSED = 0
    const val COLLAPSED = 1
    const val EXPANDED = 2
}

internal const val PLAYER_SHEET_FLING_VELOCITY_THRESHOLD = 250f

/**
 * Computes normalized sheet progress (`0f` at [collapsedBound], `1f` at [expandedBound],
 * `< 0f` when dragged below [collapsedBound] toward dismissal).
 */
fun computePlayerSheetProgress(
    value: Dp,
    collapsedBound: Dp,
    expandedBound: Dp,
): Float = if (expandedBound > collapsedBound) {
    (value - collapsedBound) / (expandedBound - collapsedBound)
} else {
    0f
}

/**
 * Determines the target anchor from a fling velocity (in px/s upward) and current [value].
 */
fun resolvePlayerSheetFlingTarget(
    velocity: Float,
    value: Dp,
    dismissedBound: Dp,
    collapsedBound: Dp,
    expandedBound: Dp,
    canDismiss: Boolean,
): Int {
    if (velocity > PLAYER_SHEET_FLING_VELOCITY_THRESHOLD) {
        return PlayerSheetAnchor.EXPANDED
    }
    if (velocity < -PLAYER_SHEET_FLING_VELOCITY_THRESHOLD) {
        return if (value < collapsedBound && canDismiss) {
            PlayerSheetAnchor.DISMISSED
        } else {
            PlayerSheetAnchor.COLLAPSED
        }
    }
    val dismissThreshold = dismissedBound + (collapsedBound - dismissedBound) / 2
    val expandThreshold = collapsedBound + (expandedBound - collapsedBound) / 2
    return when {
        value < dismissThreshold -> {
            if (canDismiss) PlayerSheetAnchor.DISMISSED else PlayerSheetAnchor.COLLAPSED
        }
        value < expandThreshold -> PlayerSheetAnchor.COLLAPSED
        else -> PlayerSheetAnchor.EXPANDED
    }
}

/**
 * Persistent [Animatable]-backed sheet state supporting Dismissed / Collapsed / Expanded anchors,
 * 1:1 vertical drag, fling snapping, and nested-scroll handoff for MiniPlayer <-> NowPlaying.
 */
@Stable
class PlayerSheetState(
    draggableState: DraggableState,
    private val coroutineScope: CoroutineScope,
    private val animatable: Animatable<Dp, AnimationVector1D>,
    private val onAnchorChanged: (Int) -> Unit,
    initialCollapsedBound: Dp,
    initialAnchor: Int = PlayerSheetAnchor.DISMISSED,
    private val spatialSpec: AnimationSpec<Dp>,
    private val expandSpatialSpec: AnimationSpec<Dp> = spatialSpec,
    private val isDismissible: Boolean = true,
    private val onCancelPendingDrag: () -> Unit = {},
) : DraggableState by draggableState {
    var collapsedBound by mutableStateOf(initialCollapsedBound)
        private set

    var targetAnchor by mutableIntStateOf(initialAnchor)
        private set

    private var onDismissComplete: (() -> Unit)? = null
    var isDragging by mutableStateOf(false)

    // Animatable bounds are not snapshot state; mirror them so layers and progress follow resizes.
    var dismissedBound by mutableStateOf(animatable.lowerBound ?: 0.dp)
        private set

    var expandedBound by mutableStateOf(animatable.upperBound ?: initialCollapsedBound)
        private set

    val value by animatable.asState()

    val isSettledExpanded by derivedStateOf {
        value == expandedBound && !isDragging && !animatable.isRunning
    }

    val isDismissed by derivedStateOf {
        isDismissible && abs(value.value - dismissedBound.value) < 0.5f
    }

    val isCollapsed by derivedStateOf {
        abs(value.value - collapsedBound.value) < 0.5f
    }

    val isExpanded by derivedStateOf {
        abs(value.value - expandedBound.value) < 0.5f
    }

    val progress by derivedStateOf {
        computePlayerSheetProgress(value, collapsedBound, expandedBound)
    }

    private fun changeAnchor(anchor: Int) {
        targetAnchor = anchor
        onAnchorChanged(anchor)
    }

    private fun completeDismissal() {
        val callback = onDismissComplete
        onDismissComplete = null
        callback?.invoke()
    }

    suspend fun updateBounds(
        dismissed: Dp,
        expanded: Dp,
        collapsed: Dp,
        targetAnchor: Int,
    ) {
        val lowerBound = if (isDismissible) dismissed else collapsed
        this.targetAnchor = targetAnchor
        val target = when (targetAnchor) {
            PlayerSheetAnchor.EXPANDED -> expanded
            PlayerSheetAnchor.COLLAPSED -> collapsed
            PlayerSheetAnchor.DISMISSED -> dismissed
            else -> error("Unknown PlayerSheet anchor: $targetAnchor")
        }
        val wasAnimating = animatable.isRunning
        if (dismissedBound == lowerBound && expandedBound == expanded && collapsedBound == collapsed) {
            if (!isDragging && !wasAnimating && value != target) {
                animatable.snapTo(target)
            }
            return
        }
        val velocity = animatable.velocity
        val resizedValue = when {
            !isDragging && !wasAnimating -> target
            isDismissed -> dismissed
            isCollapsed -> collapsed
            isExpanded -> expanded
            value < collapsedBound -> {
                val denom = collapsedBound - dismissedBound
                if (denom > 0.dp) {
                    dismissed + (collapsed - dismissed) * ((value - dismissedBound) / denom).coerceIn(0f, 1f)
                } else {
                    collapsed
                }
            }
            else -> {
                collapsed + (expanded - collapsed) * progress.coerceIn(0f, 1f)
            }
        }
        collapsedBound = collapsed
        dismissedBound = lowerBound.coerceAtMost(expanded)
        expandedBound = expanded
        animatable.updateBounds(dismissedBound, expanded)
        animatable.snapTo(resizedValue)
        if (wasAnimating) {
            coroutineScope.launch {
                animatable.animateTo(target, spatialSpec, initialVelocity = velocity)
                if (targetAnchor == PlayerSheetAnchor.DISMISSED) completeDismissal()
            }
        }
    }

    fun collapse(animationSpec: AnimationSpec<Dp> = spatialSpec): Job {
        onCancelPendingDrag()
        onDismissComplete = null
        changeAnchor(PlayerSheetAnchor.COLLAPSED)
        return coroutineScope.launch {
            animatable.animateTo(collapsedBound, animationSpec)
        }
    }

    fun expand(animationSpec: AnimationSpec<Dp> = expandSpatialSpec): Job {
        onCancelPendingDrag()
        onDismissComplete = null
        changeAnchor(PlayerSheetAnchor.EXPANDED)
        return coroutineScope.launch {
            animatable.upperBound?.let { animatable.animateTo(it, animationSpec) }
        }
    }

    fun collapseSoft() {
        collapse(spatialSpec)
    }

    fun expandSoft() {
        expand(expandSpatialSpec)
    }

    fun dismiss(onComplete: (() -> Unit)? = null) {
        if (!isDismissible) {
            collapseSoft()
            return
        }
        onCancelPendingDrag()
        onDismissComplete = onComplete
        changeAnchor(PlayerSheetAnchor.DISMISSED)
        coroutineScope.launch {
            animatable.lowerBound?.let {
                animatable.animateTo(it, spatialSpec)
                completeDismissal()
            }
        }
    }

    fun resumeAnimation() {
        onCancelPendingDrag()
        coroutineScope.launch {
            val target = when (targetAnchor) {
                PlayerSheetAnchor.EXPANDED -> expandedBound
                PlayerSheetAnchor.COLLAPSED -> collapsedBound
                PlayerSheetAnchor.DISMISSED -> dismissedBound
                else -> error("Unknown PlayerSheet anchor: $targetAnchor")
            }
            val spec = if (targetAnchor == PlayerSheetAnchor.EXPANDED) expandSpatialSpec else spatialSpec
            animatable.animateTo(target, spec)
            if (targetAnchor == PlayerSheetAnchor.DISMISSED) completeDismissal()
        }
    }

    fun snapTo(value: Dp) {
        onCancelPendingDrag()
        coroutineScope.launch {
            animatable.snapTo(value)
        }
    }

    fun performFling(
        velocity: Float,
        onDismiss: (() -> Unit)?,
    ) {
        when (
            resolvePlayerSheetFlingTarget(
                velocity = velocity,
                value = value,
                dismissedBound = dismissedBound,
                collapsedBound = collapsedBound,
                expandedBound = expandedBound,
                canDismiss = isDismissible && onDismiss != null,
            )
        ) {
            PlayerSheetAnchor.EXPANDED -> expand()
            PlayerSheetAnchor.DISMISSED -> dismiss(onDismiss)
            else -> collapse()
        }
    }

    val preUpPostDownNestedScrollConnection: NestedScrollConnection =
        object : NestedScrollConnection {
            var isTopReached = false

            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (isExpanded && available.y < 0) {
                    isTopReached = false
                }

                return if (!isExpanded && available.y < 0 && source == NestedScrollSource.UserInput) {
                    isDragging = true
                    dispatchRawDelta(available.y)
                    available
                } else if (isTopReached && available.y < 0 && source == NestedScrollSource.UserInput) {
                    isDragging = true
                    dispatchRawDelta(available.y)
                    available
                } else {
                    Offset.Zero
                }
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    isTopReached = true
                }

                return if (isTopReached && available.y != 0f && source == NestedScrollSource.UserInput) {
                    isDragging = true
                    dispatchRawDelta(available.y)
                    available
                } else {
                    Offset.Zero
                }
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                isDragging = false
                return if (isTopReached || (!isExpanded && !isCollapsed)) {
                    performFling(-available.y, null)
                    available
                } else {
                    Velocity.Zero
                }
            }

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity {
                isDragging = false
                isTopReached = false
                return Velocity.Zero
            }
        }
}

@Composable
fun rememberPlayerSheetState(
    dismissedBound: Dp,
    expandedBound: Dp,
    collapsedBound: Dp = dismissedBound,
    initialAnchor: Int = PlayerSheetAnchor.DISMISSED,
    spatialSpec: AnimationSpec<Dp> = spring(dampingRatio = 0.88f, stiffness = 380f),
    expandSpatialSpec: AnimationSpec<Dp> = spatialSpec,
    isDismissible: Boolean = true,
): PlayerSheetState {
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    var previousAnchor by rememberSaveable {
        mutableIntStateOf(initialAnchor)
    }
    val animatable = remember(isDismissible) {
        val initialValue = when (previousAnchor) {
            PlayerSheetAnchor.EXPANDED -> expandedBound
            PlayerSheetAnchor.COLLAPSED -> collapsedBound
            PlayerSheetAnchor.DISMISSED -> dismissedBound
            else -> error("Unknown PlayerSheet anchor: $previousAnchor")
        }
        Animatable(initialValue, Dp.VectorConverter).apply {
            updateBounds(
                lowerBound = (if (isDismissible) dismissedBound else collapsedBound).coerceAtMost(expandedBound),
                upperBound = expandedBound,
            )
        }
    }
    val currentDensity by rememberUpdatedState(density)
    val state = remember(coroutineScope, spatialSpec, expandSpatialSpec, isDismissible) {
        val dragBatcher = DragDeltaBatcher { batchedDelta ->
            animatable.snapTo(animatable.value - with(currentDensity) { batchedDelta.toDp() })
        }
        PlayerSheetState(
            draggableState = DraggableState { delta ->
                dragBatcher.enqueue(delta, coroutineScope) {
                    withFrameNanos { }
                }
            },
            onAnchorChanged = { previousAnchor = it },
            coroutineScope = coroutineScope,
            animatable = animatable,
            initialCollapsedBound = collapsedBound,
            initialAnchor = previousAnchor,
            spatialSpec = spatialSpec,
            expandSpatialSpec = expandSpatialSpec,
            isDismissible = isDismissible,
            onCancelPendingDrag = { dragBatcher.cancelPending() },
        )
    }
    LaunchedEffect(state, dismissedBound, expandedBound, collapsedBound) {
        state.updateBounds(dismissedBound, expandedBound, collapsedBound, previousAnchor)
    }
    return state
}

/**
 * Coalesces per-pointer drag deltas into a single per-frame snap, and allows programmatic
 * animations/flings to cancel any pending frame snap so it cannot interrupt `animateTo`.
 */
internal class DragDeltaBatcher(
    private val onFlushDelta: suspend (Float) -> Unit,
) {
    private var pendingDeltaPx = 0f
    private var scheduledJob: Job? = null

    fun enqueue(
        deltaPx: Float,
        scope: CoroutineScope,
        awaitFrame: suspend () -> Unit,
    ) {
        pendingDeltaPx += deltaPx
        if (scheduledJob == null) {
            scheduledJob = scope.launch {
                try {
                    awaitFrame()
                    val batchedDelta = pendingDeltaPx
                    pendingDeltaPx = 0f
                    if (batchedDelta != 0f) {
                        onFlushDelta(batchedDelta)
                    }
                } finally {
                    scheduledJob = null
                }
            }
        }
    }

    fun cancelPending() {
        scheduledJob?.cancel()
        scheduledJob = null
        pendingDeltaPx = 0f
    }
}
