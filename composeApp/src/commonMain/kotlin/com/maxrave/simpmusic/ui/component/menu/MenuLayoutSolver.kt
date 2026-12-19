package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.ui.geometry.Rect
import kotlin.math.roundToInt

/**
 * Computed geometry for [HeldContextMenu] guaranteed to keep both the lifted item plate
 * and the scrollable menu card inside `[safeTopPx, safeBottomPx]`.
 */
data class HeldMenuLayout(
    val placeMenuBelow: Boolean,
    val fitScale: Float,
    val plateWidthPx: Int,
    val plateHeightPx: Int,
    val visualLeftPx: Float,
    val visualTopPx: Float,
    val visualWidthPx: Float,
    val visualHeightPx: Float,
    val cardXPx: Int,
    val cardYPx: Int,
    val menuWidthPx: Int,
    val menuMaxHeightPx: Int,
    val menuHeightPx: Int,
    val menuXPx: Int,
    val menuYPx: Int,
    val fromDxPx: Float,
    val fromDyPx: Float,
)

/**
 * Phase-1 constraints so the menu can be measured at most as tall as the chosen side allows.
 */
data class HeldMenuConstraints(
    val placeMenuBelow: Boolean,
    val fitScale: Float,
    val plateWidthPx: Int,
    val plateHeightPx: Int,
    val visualLeftPx: Float,
    val visualTopPx: Float,
    val visualWidthPx: Float,
    val visualHeightPx: Float,
    val menuWidthPx: Int,
    val menuMaxHeightPx: Int,
)

/**
 * Computes side selection, minimal-shift clamping, and the maximum scrollable menu height
 * for a held item without letting a tall menu flip above a top-of-screen row or shove the
 * lifted card onto the system navigation bar.
 */
fun computeHeldMenuConstraints(
    containerWidthPx: Int,
    anchorBoundsLocal: Rect,
    platePaddingPx: Int,
    edgeMarginPx: Int,
    cardMenuGapPx: Int,
    safeTopPx: Int,
    safeBottomPx: Int,
    desiredMenuWidthPx: Int,
    minMenuHeightPx: Int,
): HeldMenuConstraints {
    val safeBandHeight = (safeBottomPx - safeTopPx).coerceAtLeast(1)
    val plateW = (anchorBoundsLocal.width.roundToInt() + platePaddingPx * 2).coerceAtLeast(1)
    val plateH = (anchorBoundsLocal.height.roundToInt() + platePaddingPx * 2).coerceAtLeast(1)

    val widthFit = (containerWidthPx - edgeMarginPx * 2f) / plateW
    val heightFit = (safeBandHeight * 0.42f) / plateH
    val fitScale = minOf(widthFit, heightFit, 1f).coerceAtLeast(0.25f)
    val visualW = plateW * fitScale
    val visualH = plateH * fitScale

    val visualLeft =
        (anchorBoundsLocal.center.x - visualW / 2f)
            .coerceIn(
                edgeMarginPx.toFloat(),
                (containerWidthPx - edgeMarginPx - visualW).coerceAtLeast(edgeMarginPx.toFloat()),
            )
    var visualTop =
        (anchorBoundsLocal.center.y - visualH / 2f)
            .coerceIn(
                safeTopPx.toFloat(),
                (safeBottomPx - visualH).coerceAtLeast(safeTopPx.toFloat()),
            )

    val spaceBelow = (safeBottomPx - (visualTop + visualH) - cardMenuGapPx).coerceAtLeast(0f)
    val spaceAbove = (visualTop - safeTopPx - cardMenuGapPx).coerceAtLeast(0f)

    // Anchor-preserving side selection: prefer below whenever it fits minMenuHeight OR has at least as much room.
    val placeMenuBelow = spaceBelow >= minMenuHeightPx || spaceBelow >= spaceAbove

    // Minimal-shift clamping: only nudge the lifted card if the chosen side has < minMenuHeightPx.
    if (placeMenuBelow) {
        if (spaceBelow < minMenuHeightPx) {
            val neededShiftUp = minMenuHeightPx - spaceBelow
            visualTop = (visualTop - neededShiftUp).coerceAtLeast(safeTopPx.toFloat())
        }
    } else {
        if (spaceAbove < minMenuHeightPx) {
            val neededShiftDown = minMenuHeightPx - spaceAbove
            visualTop = (visualTop + neededShiftDown).coerceAtMost((safeBottomPx - visualH).coerceAtLeast(safeTopPx.toFloat()))
        }
    }

    val availableOnChosenSide =
        if (placeMenuBelow) {
            (safeBottomPx - (visualTop + visualH) - cardMenuGapPx).roundToInt()
        } else {
            (visualTop - safeTopPx - cardMenuGapPx).roundToInt()
        }.coerceAtLeast(1)

    val menuWidth = desiredMenuWidthPx.coerceAtMost((containerWidthPx - edgeMarginPx * 2).coerceAtLeast(0))
    val maxScrollCap = (safeBandHeight * 0.58f).roundToInt().coerceAtLeast(1)
    val menuMaxHeight = availableOnChosenSide.coerceAtMost(maxScrollCap).coerceAtLeast(1)

    return HeldMenuConstraints(
        placeMenuBelow = placeMenuBelow,
        fitScale = fitScale,
        plateWidthPx = plateW,
        plateHeightPx = plateH,
        visualLeftPx = visualLeft,
        visualTopPx = visualTop,
        visualWidthPx = visualW,
        visualHeightPx = visualH,
        menuWidthPx = menuWidth,
        menuMaxHeightPx = menuMaxHeight,
    )
}

/**
 * Pure end-to-end solver for [HeldContextMenu] placement. Clamps both the lifted plate and
 * menu card strictly inside `[safeTopPx, safeBottomPx]` across all screen sizes and anchor heights.
 */
fun computeHeldMenuLayout(
    containerWidthPx: Int,
    anchorBoundsLocal: Rect,
    platePaddingPx: Int,
    edgeMarginPx: Int,
    cardMenuGapPx: Int,
    safeTopPx: Int,
    safeBottomPx: Int,
    desiredMenuWidthPx: Int,
    desiredMenuHeightPx: Int,
    minMenuHeightPx: Int,
): HeldMenuLayout {
    val constraints =
        computeHeldMenuConstraints(
            containerWidthPx = containerWidthPx,
            anchorBoundsLocal = anchorBoundsLocal,
            platePaddingPx = platePaddingPx,
            edgeMarginPx = edgeMarginPx,
            cardMenuGapPx = cardMenuGapPx,
            safeTopPx = safeTopPx,
            safeBottomPx = safeBottomPx,
            desiredMenuWidthPx = desiredMenuWidthPx,
            minMenuHeightPx = minMenuHeightPx,
        )
    return finalizeHeldMenuLayout(
        containerWidthPx = containerWidthPx,
        anchorBoundsLocal = anchorBoundsLocal,
        constraints = constraints,
        measuredMenuHeightPx = desiredMenuHeightPx.coerceAtMost(constraints.menuMaxHeightPx).coerceAtLeast(0),
        edgeMarginPx = edgeMarginPx,
        cardMenuGapPx = cardMenuGapPx,
        safeTopPx = safeTopPx,
        safeBottomPx = safeBottomPx,
    )
}

/**
 * Phase-2 placement after Compose measures the scrollable menu against [HeldMenuConstraints.menuMaxHeightPx].
 */
fun finalizeHeldMenuLayout(
    containerWidthPx: Int,
    anchorBoundsLocal: Rect,
    constraints: HeldMenuConstraints,
    measuredMenuHeightPx: Int,
    edgeMarginPx: Int,
    cardMenuGapPx: Int,
    safeTopPx: Int,
    safeBottomPx: Int,
): HeldMenuLayout {
    val visualCenterX = constraints.visualLeftPx + constraints.visualWidthPx / 2f
    val visualCenterY = constraints.visualTopPx + constraints.visualHeightPx / 2f
    val clampedMenuHeight = measuredMenuHeightPx.coerceAtMost(constraints.menuMaxHeightPx).coerceAtLeast(0)

    val menuX =
        (visualCenterX - constraints.menuWidthPx / 2f)
            .roundToInt()
            .coerceIn(edgeMarginPx, (containerWidthPx - edgeMarginPx - constraints.menuWidthPx).coerceAtLeast(edgeMarginPx))

    val rawMenuY =
        if (constraints.placeMenuBelow) {
            (constraints.visualTopPx + constraints.visualHeightPx + cardMenuGapPx).roundToInt()
        } else {
            (constraints.visualTopPx - cardMenuGapPx - clampedMenuHeight).roundToInt()
        }
    val maxMenuY = (safeBottomPx - clampedMenuHeight).coerceAtLeast(safeTopPx)
    val menuY = rawMenuY.coerceIn(safeTopPx, maxMenuY)

    val cardX = (visualCenterX - constraints.plateWidthPx / 2f).roundToInt()
    val cardY = (visualCenterY - constraints.plateHeightPx / 2f).roundToInt()

    return HeldMenuLayout(
        placeMenuBelow = constraints.placeMenuBelow,
        fitScale = constraints.fitScale,
        plateWidthPx = constraints.plateWidthPx,
        plateHeightPx = constraints.plateHeightPx,
        visualLeftPx = constraints.visualLeftPx,
        visualTopPx = constraints.visualTopPx,
        visualWidthPx = constraints.visualWidthPx,
        visualHeightPx = constraints.visualHeightPx,
        cardXPx = cardX,
        cardYPx = cardY,
        menuWidthPx = constraints.menuWidthPx,
        menuMaxHeightPx = constraints.menuMaxHeightPx,
        menuHeightPx = clampedMenuHeight,
        menuXPx = menuX,
        menuYPx = menuY,
        fromDxPx = anchorBoundsLocal.center.x - visualCenterX,
        fromDyPx = anchorBoundsLocal.center.y - visualCenterY,
    )
}
