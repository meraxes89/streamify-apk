/**
 * Composite nodes: branded containers (GlassCard, GradientBanner) and the collapsing toolbar
 * header (HeroCollapseHeader) that combine layout, tokens and app chrome behavior.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Frosted-glass elevated card container.
 *
 * @property elevation elevation token mapped to the glass tint/shadow treatment.
 * @property cornerRadiusDp optional corner radius override in dp.
 * @property action optional action making the whole card tappable.
 */
@Serializable
@SerialName("glass_card")
data class GlassCard(
    val children: List<SduiNode> = emptyList(),
    val elevation: ElevationToken = ElevationToken.LEVEL_2,
    val padding: SduiEdgeInsets? = null,
    val cornerRadiusDp: Int? = null,
    val action: SduiAction? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiCompositeNode

/**
 * Full-bleed gradient banner for editorial content.
 *
 * @property colors ordered gradient stop color tokens.
 * @property direction gradient sweep direction.
 * @property action optional action making the whole banner tappable.
 */
@Serializable
@SerialName("gradient_banner")
data class GradientBanner(
    val children: List<SduiNode> = emptyList(),
    val colors: List<ColorToken> = listOf(ColorToken.PRIMARY, ColorToken.TERTIARY),
    val direction: SduiGradientDirection = SduiGradientDirection.HORIZONTAL,
    val padding: SduiEdgeInsets? = null,
    val action: SduiAction? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiCompositeNode

/**
 * Collapsing toolbar header: oversized on scroll-in, pinned and compact once collapsed.
 *
 * @property title localized header title.
 * @property subtitle optional secondary line.
 * @property artworkUri optional backdrop artwork.
 * @property heroKey shared-element hero transition key for the artwork.
 * @property collapsedHeightDp pinned height once collapsed.
 * @property expandedHeightDp height in the expanded (hero) state.
 */
@Serializable
@SerialName("hero_collapse_header")
data class HeroCollapseHeader(
    val title: SduiText,
    val subtitle: SduiText? = null,
    val artworkUri: String? = null,
    val heroKey: String? = null,
    val collapsedHeightDp: Int = 96,
    val expandedHeightDp: Int = 280,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiCompositeNode

/**
 * Horizontal scrolling row of filter/mood chips.
 */
@Serializable
@SerialName("chip_row")
data class ChipRow(
    val children: List<SduiNode> = emptyList(),
    val spacing: Int? = null,
    val padding: SduiEdgeInsets? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiCompositeNode

/**
 * Sticky action bar for detail/entity headers (Play / Shuffle / Save).
 */
@Serializable
@SerialName("sticky_action_bar")
data class StickyActionBar(
    val primaryAction: SduiAction? = null,
    val primaryLabel: SduiText? = null,
    val secondaryAction: SduiAction? = null,
    val secondaryLabel: SduiText? = null,
    val saveAction: SduiAction? = null,
    val elevation: ElevationToken = ElevationToken.LEVEL_2,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiCompositeNode
