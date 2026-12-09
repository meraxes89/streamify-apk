package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.streamify.motion.LocalMotionConfig
import com.streamify.motion.PlayerSheetState
import com.streamify.navigation.PlatformPredictiveBackHandler
import kotlin.math.abs
import kotlin.math.pow

/**
 * Persistent in-tree sheet that morphs between [collapsedContent] (MiniPlayer) and [content]
 * (full-screen NowPlaying) with 1:1 vertical drag, velocity fling, and container bounds interpolation.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayerBottomSheet(
    state: PlayerSheetState,
    modifier: Modifier = Modifier,
    collapsedHeaderHeight: Dp = state.collapsedBound,
    expandedBackgroundColor: Color = Color.Black,
    background: @Composable BoxScope.() -> Unit = {},
    prepareDismissal: (() -> (() -> Unit))? = null,
    isCollapsedContentClickable: Boolean = true,
    collapsedContent: (@Composable BoxScope.() -> Unit)? = null,
    externalContainerState: PlayerSheetContainerState? = null,
    isExpandable: Boolean = true,
    isDraggableWhenCollapsed: Boolean = true,
    preserveContentWhenCollapsed: Boolean = false,
    morphCollapsedContainer: Boolean = true,
    backHandlerEnabled: Boolean = true,
    contentScale: () -> Float = { 1f },
    onPredictiveBackProgress: (Float) -> Unit = {},
    onPredictiveBackCancel: () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val motionConfig = LocalMotionConfig.current
    val motionScheme = remember { MotionScheme.expressive() }
    val motion = remember(motionScheme) { PlayerSheetMotion(motionScheme) }
    val container = externalContainerState
        ?: remember(morphCollapsedContainer) { if (morphCollapsedContainer) PlayerSheetContainerState() else null }
    val hasExternalCollapsedSurface = collapsedContent == null
    val outlineCache = remember { PlayerSheetOutlineCache() }
    val expandedColor = expandedBackgroundColor.copy(alpha = 1f)

    val expandedAlpha: (Float) -> Float = when {
        hasExternalCollapsedSurface && morphCollapsedContainer && !motionConfig.reduceMotion -> ::externalExpandedAlpha
        morphCollapsedContainer && !motionConfig.reduceMotion -> motion::expandedAlpha
        else -> { progress -> ((progress - 0.15f) * 4f).coerceIn(0f, 1f) }
    }
    val miniPlayerAlpha: (Float) -> Float = if (morphCollapsedContainer && !motionConfig.reduceMotion) {
        motion::collapsedAlpha
    } else {
        { progress -> 1f - (progress * 4f).coerceAtMost(1f) }
    }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mandatoryGestureBottom by rememberUpdatedState(WindowInsets.mandatorySystemGestures.getBottom(density))
    val currentHeaderHeight by rememberUpdatedState(collapsedHeaderHeight)
    val currentPrepareDismissal by rememberUpdatedState(prepareDismissal)

    val isOpening by remember(state) { derivedStateOf { state.progress > 0f } }
    val handlesBack by remember(state) { derivedStateOf { state.progress > 0.2f && !state.isDismissed } }
    val isContentAlphaVisible by remember(state, expandedAlpha) {
        derivedStateOf { !state.isCollapsed && !state.isDismissed && expandedAlpha(state.progress) > 0f }
    }

    PlatformPredictiveBackHandler(
        enabled = backHandlerEnabled && handlesBack,
        onProgress = onPredictiveBackProgress,
        onCancel = onPredictiveBackCancel,
        onCommit = { state.collapseSoft() },
    )

    LaunchedEffect(state.isExpanded) {
        if (state.isExpanded) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    val dragGestureModifier = if (isExpandable) {
        Modifier.pointerInput(state) {
            val velocityTracker = VelocityTracker()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (hasExternalCollapsedSurface && state.isCollapsed) return@awaitEachGesture
                val headerHeightPx = with(density) { currentHeaderHeight.toPx() }
                if (state.isCollapsed && down.position.y > headerHeightPx) return@awaitEachGesture
                val translationY = with(density) { (state.expandedBound - state.value).toPx().coerceAtLeast(0f) }
                val dragAccepted = down.position.y + translationY < size.height - mandatoryGestureBottom
                if (!dragAccepted) return@awaitEachGesture

                val onDismiss = currentPrepareDismissal?.invoke()
                velocityTracker.resetTracking()
                var verticalGesture: Boolean? = null
                val drag = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                    if (verticalGesture == null) {
                        val direction = if (overSlop == Offset.Zero) change.position - down.position else overSlop
                        verticalGesture = abs(direction.y) > abs(direction.x)
                    }
                    if (verticalGesture == true) {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        velocityTracker.addPointerInputChange(change)
                        change.consume()
                        state.dispatchRawDelta(overSlop.y)
                    }
                } ?: return@awaitEachGesture
                state.isDragging = true
                var completed = false
                try {
                    completed = verticalDrag(drag.id) { change ->
                        velocityTracker.addPointerInputChange(change)
                        state.dispatchRawDelta(change.positionChange().y)
                        change.consume()
                    }
                } finally {
                    state.isDragging = false
                    if (!completed) state.resumeAnimation()
                }
                if (completed) {
                    val velocity = -velocityTracker.calculateVelocity().y
                    velocityTracker.resetTracking()
                    state.performFling(velocity, onDismiss)
                } else {
                    velocityTracker.resetTracking()
                }
            }
        }
    } else {
        Modifier
    }

    val showSheetOverlay = !hasExternalCollapsedSurface || preserveContentWhenCollapsed || isOpening || state.isDragging
    if (!showSheetOverlay) return

    // Scrim / backdrop behind the morphing sheet
    Box(
        modifier = modifier
            .layout { measurable, constraints ->
                if (hasExternalCollapsedSurface && !isOpening && !state.isDragging) {
                    return@layout layout(0, 0) {}
                }
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.placeRelative(0, 0)
                }
            }
            .graphicsLayer {
                alpha = if (morphCollapsedContainer) {
                    state.progress.coerceIn(0f, 1f)
                } else {
                    (1.4f * (state.progress.coerceAtLeast(0.1f) - 0.1f).pow(0.5f)).coerceIn(0f, 1f)
                }
            }.fillMaxSize(),
        content = background,
    )

    // Morphing sheet container
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val isVisibleSheet = !hasExternalCollapsedSurface || isOpening || state.isDragging
                alpha = if (isVisibleSheet) 1f else 0f
                val bounds = container?.bounds
                val style = container?.style
                val y = if (hasExternalCollapsedSurface && bounds != null) {
                    0f
                } else {
                    (state.expandedBound - state.value).toPx().coerceAtLeast(0f)
                }
                translationY = y
                val clampedProgress = state.progress.coerceIn(0f, 1f)
                if (isVisibleSheet) {
                    shape = if (bounds != null && style != null) {
                        outlineCache.shape(bounds, style, clampedProgress)
                    } else {
                        RoundedCornerShape(
                            if (state.isSettledExpanded) 0.dp else 16.dp * (1f - clampedProgress),
                        )
                    }
                    shadowElevation = if (style != null) {
                        style.elevation.toPx() * (1f - (clampedProgress * 2f).coerceIn(0f, 1f))
                    } else {
                        0f
                    }
                    clip = clampedProgress < 1f
                } else {
                    shadowElevation = 0f
                    clip = false
                }
            }
            .onGloballyPositioned {
                if (externalContainerState == null) {
                    container?.coordinates = it
                }
            }
            .drawWithContent {
                if (hasExternalCollapsedSurface && !isOpening && !state.isDragging) return@drawWithContent
                val style = container?.style
                val bounds = container?.bounds
                val progress = state.progress.coerceIn(0f, 1f)
                if (morphCollapsedContainer) {
                    val outline = if (bounds != null && style != null) {
                        outlineCache.outline(bounds, style, progress, size, layoutDirection, this)
                    } else {
                        outlineCache.fallbackOutline(
                            cornerRadius = if (state.isSettledExpanded) 0.dp else 16.dp * (1f - progress),
                            size = size,
                            layoutDirection = layoutDirection,
                            density = this,
                        )
                    }
                    val baseColor = if (style != null) lerp(style.color.copy(alpha = 1f), expandedColor, progress) else expandedColor
                    val fillAlpha = if (hasExternalCollapsedSurface) externalContainerFillAlpha(progress) else 1f
                    drawOutline(outline, baseColor.copy(alpha = baseColor.alpha * fillAlpha))
                    drawContent()
                    if (style?.border != null && bounds != null && progress < 1f) {
                        drawOutline(
                            outline,
                            style.border.brush,
                            alpha = 1f - progress,
                            style = outlineCache.borderStroke(style.border.width.toPx() * 2f),
                        )
                    }
                } else {
                    drawContent()
                }
            }
            .then(
                if ((state.isCollapsed && !isDraggableWhenCollapsed) || (hasExternalCollapsedSurface && state.isCollapsed)) {
                    Modifier
                } else {
                    dragGestureModifier
                },
            ),
    ) {
        if (shouldComposePlayerSheetContent(state.isDismissed, preserveContentWhenCollapsed, isContentAlphaVisible)) {
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        if (state.isCollapsed || state.isDismissed || expandedAlpha(state.progress) <= 0f) {
                            return@layout layout(0, 0) {}
                        }
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                    .fillMaxSize()
                    .focusProperties {
                        onEnter = { if (!state.isExpanded) cancelFocusChange() }
                        onExit = { if (state.isExpanded) cancelFocusChange() }
                    }
                    .focusGroup()
                    .graphicsLayer {
                        val contentAlpha = expandedAlpha(state.progress).coerceIn(0f, 1f)
                        val bounds = container?.bounds
                        val scale = contentScale()
                        scaleX = scale
                        scaleY = scale
                        translationY = if (hasExternalCollapsedSurface && bounds != null) {
                            externalContentTranslationY(bounds.top, state.progress)
                        } else {
                            0f
                        }
                        compositingStrategy = if (contentAlpha > 0f && contentAlpha < 1f) {
                            CompositingStrategy.ModulateAlpha
                        } else {
                            CompositingStrategy.Auto
                        }
                        alpha = contentAlpha
                    },
            ) {
                content()
            }
        }

        if (!state.isDismissed && collapsedContent != null) {
            val collapsedModifier = Modifier
                .layout { measurable, constraints ->
                    if (state.isExpanded || miniPlayerAlpha(state.progress) <= 0f) {
                        return@layout layout(0, 0) {}
                    }
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(0, 0)
                    }
                }
                .focusProperties {
                    onEnter = { if (state.isExpanded || miniPlayerAlpha(state.progress) <= 0f) cancelFocusChange() }
                }
                .focusGroup()
                .semantics {
                    if (state.isExpanded || miniPlayerAlpha(state.progress) <= 0f) hideFromAccessibility()
                }
                .graphicsLayer {
                    compositingStrategy = if (morphCollapsedContainer) {
                        CompositingStrategy.Auto
                    } else {
                        CompositingStrategy.ModulateAlpha
                    }
                    alpha = miniPlayerAlpha(state.progress).coerceIn(0f, 1f)
                }
                .then(
                    if (isCollapsedContentClickable) {
                        Modifier
                            .focusProperties { canFocus = false }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { if (isExpandable) state.expandSoft() },
                            )
                    } else {
                        Modifier
                    },
                )
                .fillMaxWidth()
                .height(collapsedHeaderHeight)

            Box(modifier = collapsedModifier) {
                CompositionLocalProvider(LocalPlayerSheetContainer provides container) {
                    collapsedContent()
                }
            }
        }
    }
}

/**
 * Determines whether the expanded sheet content should remain in composition.
 * Must stay composed while [isContentAlphaVisible] is true even during active drags,
 * otherwise dragging the sheet hides the player behind the black container fill.
 */
internal fun shouldComposePlayerSheetContent(
    isDismissed: Boolean,
    preserveContentWhenCollapsed: Boolean,
    isContentAlphaVisible: Boolean,
): Boolean = !isDismissed && (preserveContentWhenCollapsed || isContentAlphaVisible)
