/**
 * Structural layout nodes: stacks, overlay box, grid, carousel and spacer. Pure arrangement —
 * all styling flows through design tokens and [SduiNodeMeta].
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Vertical stack: children arranged top-to-bottom.
 */
@Serializable
@SerialName("v_stack")
data class VStack(
    val children: List<SduiNode> = emptyList(),
    val spacing: Int? = null,
    val alignment: SduiAlignment? = null,
    val padding: SduiEdgeInsets? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode

/**
 * Horizontal stack: children arranged start-to-end.
 */
@Serializable
@SerialName("h_stack")
data class HStack(
    val children: List<SduiNode> = emptyList(),
    val spacing: Int? = null,
    val alignment: SduiAlignment? = null,
    val padding: SduiEdgeInsets? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode

/**
 * Overlay box: children stacked on the Z axis; the first child sizes the box.
 */
@Serializable
@SerialName("box_overlay")
data class BoxOverlay(
    val children: List<SduiNode> = emptyList(),
    val alignment: SduiAlignment? = null,
    val padding: SduiEdgeInsets? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode

/**
 * Responsive column counts per viewport/form-factor class for [Grid].
 */
@Serializable
data class ResponsiveColumns(
    val compact: Int = 2,
    val medium: Int = 3,
    val expanded: Int = 4,
    val tv: Int = 5,
)

/**
 * Fixed-column or responsive grid.
 *
 * @property columns fixed column count, 2..6 (validator rule).
 * @property responsiveColumns optional form-factor column overrides.
 */
@Serializable
@SerialName("grid")
data class Grid(
    val children: List<SduiNode> = emptyList(),
    val columns: Int = 2,
    val verticalSpacing: Int? = null,
    val horizontalSpacing: Int? = null,
    val padding: SduiEdgeInsets? = null,
    val responsiveColumns: ResponsiveColumns? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode

/**
 * Horizontally paged carousel with snap behavior.
 *
 * @property itemSpacing dp gap between items.
 * @property peekStartDp leading dp of the previous item kept visible.
 * @property peekEndDp trailing dp of the next item kept visible.
 * @property snap enable snapping to item boundaries.
 */
@Serializable
@SerialName("horizontal_carousel")
data class HorizontalCarousel(
    val children: List<SduiNode> = emptyList(),
    val itemSpacing: Int? = null,
    val peekStartDp: Int? = null,
    val peekEndDp: Int? = null,
    val snap: Boolean = true,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode

/**
 * Fixed-size spacer for rhythm; a null dimension collapses on that axis.
 */
@Serializable
@SerialName("spacer")
data class Spacer(
    val heightDp: Int? = null,
    val widthDp: Int? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiLayoutNode
