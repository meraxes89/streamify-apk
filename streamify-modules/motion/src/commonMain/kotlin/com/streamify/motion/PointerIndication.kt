package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pointer-ergonomic [IndicationNodeFactory] for Desktop (`jvm`) and Web (`wasmJs`):
 * subtle instant hover fill (`5%` tint) plus a crisp `160 ms` press confirmation burst.
 */
class PointerIndication(
    private val hoverColor: Color,
    private val pressColor: Color,
    private val cornerRadius: Dp = 0.dp,
    private val pressDurationMs: Int = 160,
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PointerIndicationNode(interactionSource, hoverColor, pressColor, cornerRadius, pressDurationMs)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PointerIndication) return false
        return hoverColor == other.hoverColor &&
            pressColor == other.pressColor &&
            cornerRadius == other.cornerRadius &&
            pressDurationMs == other.pressDurationMs
    }

    override fun hashCode(): Int {
        var result = hoverColor.hashCode()
        result = 31 * result + pressColor.hashCode()
        result = 31 * result + cornerRadius.hashCode()
        result = 31 * result + pressDurationMs
        return result
    }
}

private class PointerIndicationNode(
    private val interactionSource: InteractionSource,
    private val hoverColor: Color,
    private val pressColor: Color,
    private val cornerRadius: Dp,
    private val pressDurationMs: Int,
) : Modifier.Node(), DrawModifierNode {

    private val hoverAlpha = Animatable(0f)
    private val pressAlpha = Animatable(0f)
    private var pressJob: Job? = null
    private val clipPath = Path()

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is HoverInteraction.Enter -> {
                        launch { hoverAlpha.animateTo(HOVER_MAX_ALPHA, tween(90)) }
                    }
                    is HoverInteraction.Exit -> {
                        launch { hoverAlpha.animateTo(0f, tween(120)) }
                    }
                    is PressInteraction.Press -> {
                        pressJob?.cancel()
                        pressJob = launch {
                            pressAlpha.animateTo(PRESS_MAX_ALPHA, tween(60))
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        pressJob?.cancel()
                        pressJob = launch {
                            pressAlpha.animateTo(0f, tween(pressDurationMs))
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val hAlpha = hoverAlpha.value
        val pAlpha = pressAlpha.value
        if (hAlpha <= 0f && pAlpha <= 0f) return

        val cornerPx = cornerRadius.toPx()
        clipPath.reset()
        if (cornerPx > 0f) {
            clipPath.addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                ),
            )
        } else {
            clipPath.addRect(Rect(0f, 0f, size.width, size.height))
        }

        clipPath(clipPath) {
            if (hAlpha > 0f) {
                drawRect(color = hoverColor.copy(alpha = hAlpha))
            }
            if (pAlpha > 0f) {
                drawRect(color = pressColor.copy(alpha = pAlpha))
            }
        }
    }

    companion object {
        private const val HOVER_MAX_ALPHA = 0.05f
        private const val PRESS_MAX_ALPHA = 0.14f
    }
}
