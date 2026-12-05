/**
 * The central interactive/a11y modifier: minimum touch target + SduiA11ySpec semantics (roles,
 * descriptions, heading, live region, merge) + a11y-friendly click handling; plus RTL
 * auto-mirroring. Pure decision helpers are split out so the mapping is unit-testable without
 * composition.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import com.streamify.sdui.contract.SduiA11ySpec
import com.streamify.sdui.contract.SduiLiveRegion
import com.streamify.sdui.contract.SduiSemanticRole

/**
 * Central interactive wrapper for every interactive (or semantics-bearing) SDUI node:
 *
 * 1. When [onClick] != null (interactive node): [minimumInteractiveComponentSize] — the >= 48dp
 *    Material touch-target guarantee. Static semantics-bearing nodes (headings, badges,
 *    decorative artwork) keep their intrinsic size.
 * 2. When [onClick] != null, a [clickable] with the mapped [Role] and an optional
 *    [onClickLabel] (resolved by the caller) — the a11y-friendly click (ripple + semantics
 *    onClick action + merge).
 * 3. [semantics] for the remaining [SduiA11ySpec] surface: heading flag, live region
 *    (POLITE/ASSERTIVE), resolved content/state descriptions, role when not already provided
 *    by the clickable, and `mergeDescendants` when the spec asks for it or the node is
 *    interactive.
 *
 * Descriptions are resolved HERE (against [context]) so the semantics block carries final
 * strings — resolution happens once per composition, never per semantics query.
 */
@Composable
fun Modifier.sduiInteractive(
    a11y: SduiA11ySpec?,
    context: SduiRenderContext,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
): Modifier {
    val plan = semanticsPlan(a11y)
    val role = plan.role?.toSemanticRole()
    val contentDescription = if (plan.hasContentDescription) {
        context.resolveText(a11y?.contentDescription).takeIf { it.isNotEmpty() }
    } else {
        null
    }
    val stateDescription = if (plan.hasStateDescription) {
        context.resolveText(a11y?.stateDescription).takeIf { it.isNotEmpty() }
    } else {
        null
    }

    var modifier = this
    if (onClick != null) {
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(
                onClickLabel = onClickLabel?.takeIf { it.isNotEmpty() },
                role = role,
            ) { onClick() }
    }
    val merge = plan.mergeDescendants || onClick != null
    return modifier.semantics(mergeDescendants = merge) {
        if (plan.heading) heading()
        if (plan.liveRegion != null) {
            liveRegion = when (plan.liveRegion) {
                SduiLiveRegion.POLITE -> LiveRegionMode.Polite
                SduiLiveRegion.ASSERTIVE -> LiveRegionMode.Assertive
            }
        }
        if (contentDescription != null) this.contentDescription = contentDescription
        if (stateDescription != null) this.stateDescription = stateDescription
        if (onClick == null && role != null) this.role = role
    }
}

/**
 * RTL auto-mirroring for directional artwork/icons: no-op when [autoMirror] is false; otherwise
 * the node flips horizontally while the layout direction is RTL (continuous, cheap — one
 * graphicsLayer with scaleX -1, no recomposition on direction change beyond the layout read).
 */
@Composable
fun Modifier.sduiAutoMirror(autoMirror: Boolean): Modifier {
    if (!autoMirror) return this
    val direction = LocalLayoutDirection.current
    return graphicsLayer {
        scaleX = if (shouldAutoMirror(direction == LayoutDirection.Rtl, autoMirror)) -1f else 1f
    }
}

/**
 * Pure mirror decision: mirror exactly when the layout is RTL AND the node opted in.
 */
fun shouldAutoMirror(directionIsRtl: Boolean, autoMirror: Boolean): Boolean = directionIsRtl && autoMirror

/**
 * Pure (pre-resolution) semantics plan for one [SduiA11ySpec] — what the modifier WILL apply,
 * without any Compose dependency. Tests pin the spec-to-semantics mapping here; composition
 * only adds string resolution and the Role translation.
 *
 * @property role the declared semantic role (null = none declared).
 * @property hasContentDescription true when a contentDescription text is declared (the
 *  resolved string may still be empty at runtime).
 * @property hasStateDescription true when a stateDescription text is declared.
 * @property heading true when the node announces itself as a heading.
 * @property liveRegion declared live-region urgency, null when absent.
 * @property mergeDescendants true when descendant semantics should merge into this node.
 */
data class SduiSemanticsPlan(
    val role: SduiSemanticRole?,
    val hasContentDescription: Boolean,
    val hasStateDescription: Boolean,
    val heading: Boolean,
    val liveRegion: SduiLiveRegion?,
    val mergeDescendants: Boolean,
)

/**
 * Builds the [SduiSemanticsPlan] for [a11y] (null spec = an all-off plan).
 */
fun semanticsPlan(a11y: SduiA11ySpec?): SduiSemanticsPlan = SduiSemanticsPlan(
    role = a11y?.role,
    hasContentDescription = a11y?.contentDescription != null,
    hasStateDescription = a11y?.stateDescription != null,
    heading = a11y?.heading == true,
    liveRegion = a11y?.liveRegion,
    mergeDescendants = a11y?.mergeDescendants == true,
)

/**
 * Maps a wire role to the platform [Role]. This Compose build's [Role] carries only
 * Button/Checkbox/Switch/RadioButton/Image/DropdownList/ValuePicker/Picker/Carousel — TAB,
 * LINK, HEADER, LIST and LIST_ITEM have no platform equivalent and map to null (the node keeps
 * its click semantics without a role claim, which is the accessible degradation).
 */
fun SduiSemanticRole.toSemanticRole(): Role? = when (this) {
    SduiSemanticRole.BUTTON -> Role.Button
    SduiSemanticRole.CHECKBOX -> Role.Checkbox
    SduiSemanticRole.SWITCH -> Role.Switch
    SduiSemanticRole.TAB -> null
    SduiSemanticRole.IMAGE -> Role.Image
    SduiSemanticRole.LINK -> null
    SduiSemanticRole.HEADER -> null
    SduiSemanticRole.LIST -> null
    SduiSemanticRole.LIST_ITEM -> null
}
