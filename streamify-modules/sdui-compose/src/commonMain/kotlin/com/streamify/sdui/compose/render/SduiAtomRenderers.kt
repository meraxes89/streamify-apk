/**
 * Tokenized atom renderers: TokenText, TokenButton, FilterChip, BadgePill, ProgressBar,
 * TokenIcon and ArtworkImage — leaf primitives whose entire visual style flows through design
 * tokens, with semantics/click handling funneled through [sduiInteractive].
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.hero.heroTestTag
import com.streamify.sdui.compose.tokens.color
import com.streamify.sdui.compose.tokens.onPair
import com.streamify.sdui.compose.tokens.textStyle
import com.streamify.sdui.compose.tokens.toTextOverflow
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.BadgePill
import com.streamify.sdui.contract.FilterChip
import com.streamify.sdui.contract.ProgressBar
import com.streamify.sdui.contract.SduiButtonStyle
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.expr.SduiValue

/**
 * Tokenized text: typography + color tokens, optional line cap and overflow strategy, meta
 * semantics (heading/live region/descriptions) without a touch-target inflation (static text).
 */
@Composable
internal fun SduiTokenText(node: TokenText, context: SduiRenderContext, modifier: Modifier) {
    Text(
        text = context.resolveText(node.text),
        style = node.typo.textStyle(),
        color = node.color?.color() ?: Color.Unspecified,
        maxLines = node.maxLines ?: Int.MAX_VALUE,
        overflow = node.overflow.toTextOverflow() ?: TextOverflow.Clip,
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context),
    )
}

/**
 * Tokenized button: style switch over [SduiButtonStyle] (FILLED/TONAL/OUTLINED/TEXT), optional
 * leading icon, `enabledWhen` predicate gating (fail-closed: an unresolvable predicate
 * disables), and the action dispatched through the ports. The Material component owns the click
 * semantics; [sduiInteractive] contributes only the a11y spec surface here.
 */
@Composable
internal fun SduiTokenButton(node: TokenButton, context: SduiRenderContext, modifier: Modifier) {
    if (node.enabledWhen != null) {
        context.observeStates() // reactive enabled state on writes
    }
    val enabled = node.enabledWhen?.let { context.evaluatePredicate(it) } ?: true
    val label = context.resolveText(node.label)
    val onClick = { context.ports.onAction(node.action, context) }
    val buttonModifier = Modifier
        .sduiNodeModifier(node.meta, modifier)
        .sduiInteractive(node.meta.a11y, context)

    when (node.style) {
        SduiButtonStyle.FILLED ->
            Button(onClick = onClick, enabled = enabled, modifier = buttonModifier) { SduiButtonContent(label, node.icon, context) }
        SduiButtonStyle.TONAL ->
            FilledTonalButton(onClick = onClick, enabled = enabled, modifier = buttonModifier) { SduiButtonContent(label, node.icon, context) }
        SduiButtonStyle.OUTLINED ->
            OutlinedButton(onClick = onClick, enabled = enabled, modifier = buttonModifier) { SduiButtonContent(label, node.icon, context) }
        SduiButtonStyle.TEXT ->
            TextButton(onClick = onClick, enabled = enabled, modifier = buttonModifier) { SduiButtonContent(label, node.icon, context) }
    }
}

/**
 * Button row content: optional leading icon glyph plus the single-line label.
 */
@Composable
private fun SduiButtonContent(label: String, iconName: String?, context: SduiRenderContext) {
    if (iconName != null) {
        context.ports.SduiIcon(iconName, tint = null, sizeDp = 18, context = context)
    }
    Text(
        text = label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Filter chip: selected visual state driven by the boolean state at [FilterChip.selectedRef]
 * (reactive through [stateOf]); tapping dispatches the (optional) action — typically SetState
 * on the same ref. Leading icon optional.
 */
@Composable
internal fun SduiFilterChip(node: FilterChip, context: SduiRenderContext, modifier: Modifier) {
    val selected = node.selectedRef
        ?.let { ref -> (context.stateOf(ref) as? SduiValue.Bool)?.b }
        ?: false
    val action = node.action
    FilterChip(
        selected = selected,
        onClick = {
            if (action != null) {
                context.ports.onAction(action, context)
            }
        },
        label = {
            Text(text = context.resolveText(node.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingIcon = node.leadingIcon?.let { iconName ->
            {
                context.ports.SduiIcon(iconName, tint = null, sizeDp = 18, context = context)
            }
        },
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context),
    )
}

/**
 * Badge pill: stadium Surface with the token's container color and its paired "on" content
 * color (token-pair mapped; no on-pair falls back to the secondary-container family).
 */
@Composable
internal fun SduiBadgePill(node: BadgePill, context: SduiRenderContext, modifier: Modifier) {
    val container = node.color?.color() ?: MaterialTheme.colorScheme.secondaryContainer
    val contentColor = node.color?.onPair()?.color() ?: MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context),
    ) {
        Text(
            text = context.resolveText(node.text),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * Linear progress: determinate when [ProgressBar.progressRef] resolves to a numeric state
 * (coerced to 0..1), indeterminate when the ref is null OR its value is not yet a number
 * (unknown progress honestly renders as "in progress"). Color/track tokens honored.
 */
@Composable
internal fun SduiProgressBar(node: ProgressBar, context: SduiRenderContext, modifier: Modifier) {
    val progress = node.progressRef?.let { ref ->
        when (val value = context.stateOf(ref)) {
            is SduiValue.IntNum -> value.v.toFloat()
            is SduiValue.DoubleNum -> value.v.toFloat()
            else -> null
        }?.coerceIn(0f, 1f)
    }
    val indicatorModifier = Modifier
        .sduiNodeModifier(node.meta, modifier)
        .sduiInteractive(node.meta.a11y, context)
    val color = node.color?.color()
    val trackColor = node.trackColor?.color()
    if (progress == null) {
        LinearProgressIndicator(
            modifier = indicatorModifier,
            color = color ?: ProgressIndicatorDefaults.linearColor,
            trackColor = trackColor ?: ProgressIndicatorDefaults.linearTrackColor,
        )
    } else {
        LinearProgressIndicator(
            progress = { progress },
            modifier = indicatorModifier,
            color = color ?: ProgressIndicatorDefaults.linearColor,
            trackColor = trackColor ?: ProgressIndicatorDefaults.linearTrackColor,
        )
    }
}

/**
 * Icon glyph through the ports, wrapped for interactivity: an icon with an action gets the full
 * [sduiInteractive] treatment (48dp minimum target, role, resolved content description — the
 * validator guarantees one for interactive icon-only nodes) and dispatches on tap; a decorative
 * icon renders bare at its token size.
 */
@Composable
internal fun SduiTokenIcon(node: TokenIcon, context: SduiRenderContext, modifier: Modifier) {
    val action = node.action
    val onClick = if (action != null) {
        { context.ports.onAction(action, context) }
    } else {
        null
    }
    Box(
        modifier = Modifier
            .sduiNodeModifier(node.meta, modifier)
            .sduiInteractive(node.meta.a11y, context, onClick),
    ) {
        context.ports.SduiIcon(node.icon, node.tint, node.sizeDp, context)
    }
}

/**
 * Artwork through the ports with hero wiring: the wrapper carries the hero test tag
 * (`sdui_hero_<key>` — the app's hero-transition and artwork-request pipeline keys off it via
 * [heroTestTag]/[com.streamify.sdui.compose.hero.heroArtworkRequestKey]) and the resolved
 * content description for non-decorative images (validator-guaranteed), plus a 32dp minimum so
 * bare artwork never collapses in unconstrained stacks.
 */
@Composable
internal fun SduiArtworkImage(node: ArtworkImage, context: SduiRenderContext, modifier: Modifier) {
    val heroTag = heroTestTag(node.heroKey)
    val contentDescription = if (!node.decorative) {
        context.resolveText(node.contentDescription).takeIf { it.isNotEmpty() }
    } else {
        null
    }
    var wrapper = Modifier
        .sduiNodeModifier(node.meta, modifier)
        .then(heroTag?.let { Modifier.testTag(it) } ?: Modifier)
        .sduiInteractive(node.meta.a11y, context)
    if (contentDescription != null) {
        wrapper = wrapper.semantics { this.contentDescription = contentDescription }
    }
    Box(
        modifier = wrapper.sizeIn(minWidth = 32.dp, minHeight = 32.dp),
    ) {
        context.ports.SduiArtwork(node, context)
    }
}
