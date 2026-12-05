/**
 * The polymorphic node root and its five sealed families (layouts, atoms, composites, domain
 * widgets, hybrid data nodes) — the wire shape every renderer walks.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.Serializable

/**
 * Optional per-node metadata applied identically across all node families.
 *
 * @property id optional node id matching [SduiIds.NODE_ID]; required for nodes targeted by
 * hero transitions or diagnostics.
 * @property a11y accessibility semantics; interactive icon-only nodes must carry a
 * content description (validator rule).
 * @property visibleWhen predicate gating render visibility; null = always visible.
 * @property testTag stable tag for UI tests.
 */
@Serializable
data class SduiNodeMeta(
    val id: String? = null,
    val a11y: SduiA11ySpec? = null,
    val visibleWhen: SduiPredicate? = null,
    val testTag: String? = null,
)

/**
 * Polymorphic wire root for all rendered nodes. Serialized with the single "type" class
 * discriminator configured in [SduiContractJson]; concrete leaves live in the `nodes/` files.
 */
@Serializable
sealed interface SduiNode {
    /** Node metadata; defaults to an all-null [SduiNodeMeta] in every leaf. */
    val meta: SduiNodeMeta
}

/**
 * Structural layout family (VStack, HStack, BoxOverlay, Grid, HorizontalCarousel, Spacer):
 * containers that arrange other nodes without domain semantics of their own.
 */
@Serializable
sealed interface SduiLayoutNode : SduiNode

/**
 * Tokenized atom family (TokenText, TokenButton, FilterChip, BadgePill, ProgressBar, TokenIcon,
 * ArtworkImage): leaf primitives styled entirely through design tokens.
 */
@Serializable
sealed interface SduiAtomNode : SduiNode

/**
 * Composite family (GlassCard, GradientBanner, HeroCollapseHeader): branded containers that
 * mix layout, tokens and app chrome behavior.
 */
@Serializable
sealed interface SduiCompositeNode : SduiNode

/**
 * Domain widget family (TrackRow, MediaCard): Streamify catalog widgets rendered natively by
 * the app through renderer ports; the contract only carries their references and options.
 */
@Serializable
sealed interface SduiDomainNode : SduiNode

/**
 * Hybrid data family (LocalSlot, LocalDataBoundList): server-driven placement of app-provided
 * data and native slot content, with server-authored fallback/loading/empty trees.
 */
@Serializable
sealed interface SduiDataNode : SduiNode
