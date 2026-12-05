/**
 * Tokenized atom nodes: text, button, chip, badge, progress, icon and artwork primitives whose
 * entire visual style is expressed through design tokens.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Single-line or multi-line text styled by typography and color tokens.
 */
@Serializable
@SerialName("token_text")
data class TokenText(
    val text: SduiText,
    val typo: TypoToken = TypoToken.BODY_MEDIUM,
    val color: ColorToken? = null,
    val maxLines: Int? = null,
    val overflow: SduiTextOverflow? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Visual style of a [TokenButton].
 */
@Serializable
enum class SduiButtonStyle {
    @SerialName("filled") FILLED,
    @SerialName("tonal") TONAL,
    @SerialName("outlined") OUTLINED,
    @SerialName("text") TEXT,
}

/**
 * Primary interactive control.
 *
 * @property label localized button label.
 * @property action dispatched on activation.
 * @property style visual variant.
 * @property icon optional icon glyph name placed before the label.
 * @property enabledWhen predicate gating the enabled state; null = always enabled.
 */
@Serializable
@SerialName("token_button")
data class TokenButton(
    val label: SduiText,
    val action: SduiAction,
    val style: SduiButtonStyle = SduiButtonStyle.FILLED,
    val icon: String? = null,
    val enabledWhen: SduiPredicate? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Selectable filter chip.
 *
 * @property label localized chip label.
 * @property selectedRef boolean state ref driving the selected visual state.
 * @property action dispatched on tap (typically SetState on [selectedRef]).
 * @property leadingIcon optional icon glyph name before the label.
 */
@Serializable
@SerialName("filter_chip")
data class FilterChip(
    val label: SduiText,
    val selectedRef: String? = null,
    val action: SduiAction? = null,
    val leadingIcon: String? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Compact status pill (e.g. "NEW", "EXPLICIT").
 */
@Serializable
@SerialName("badge_pill")
data class BadgePill(
    val text: SduiText,
    val color: ColorToken? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Linear progress indicator.
 *
 * @property progressRef float (0..1) state ref; null = indeterminate.
 * @property color fill color token.
 * @property trackColor track color token.
 */
@Serializable
@SerialName("progress_bar")
data class ProgressBar(
    val progressRef: String? = null,
    val color: ColorToken? = null,
    val trackColor: ColorToken? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Icon glyph. Interactive (action != null) icons REQUIRE
 * [SduiNodeMeta.a11y] with a content description — validator rule, since a bare icon exposes
 * nothing to accessibility services.
 *
 * @property icon icon glyph name from the app's icon registry.
 * @property sizeDp rendered size in dp.
 * @property tint color token; null = theme default.
 * @property action optional tap action.
 */
@Serializable
@SerialName("token_icon")
data class TokenIcon(
    val icon: String,
    val sizeDp: Int = 24,
    val tint: ColorToken? = null,
    val action: SduiAction? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode

/**
 * Artwork image loaded through the app's artwork pipeline.
 *
 * Non-decorative images (decorative = false) REQUIRE [contentDescription] — validator rule.
 *
 * @property artworkUri artwork source uri.
 * @property shape clipping shape token.
 * @property contentDescription localized description for accessibility.
 * @property decorative true when the image carries no semantic information.
 * @property heroKey shared-element hero transition key; also the artwork cache key used by
 * the renderer's artwork request pipeline.
 * @property contentScale fill strategy inside the layout bounds.
 */
@Serializable
@SerialName("artwork_image")
data class ArtworkImage(
    val artworkUri: String,
    val shape: ArtworkShapeToken = ArtworkShapeToken.ROUNDED_MEDIUM,
    val contentDescription: SduiText? = null,
    val decorative: Boolean = false,
    val heroKey: String? = null,
    val contentScale: SduiContentScale = SduiContentScale.FIT,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiAtomNode
