/**
 * The shared child-accumulating scope of every container position in the DSL: screen sections
 * AND container nodes (VStack, GlassCard, LocalSlot fallback/loading/empty trees,
 * LocalDataBoundList item templates, ...).
 *
 * Scope discipline is enforced by TYPE, not by convention: this class exposes exactly the 20
 * node builders and nothing else. Document-level declarations (`section`, `table`,
 * `experiment`, `state`, `trigger`, `overlay`, `chrome`) exist only on [SduiScreenBuilder], so
 * nesting a section inside a container block is a compile error rather than a runtime surprise.
 *
 * Lambda conventions: every builder takes an optional `meta` lambda ([SduiMetaBuilder]) and —
 * for containers — a children lambda whose trailing form binds the PRIMARY content list:
 * `vStack { tokenText(...) }` fills children, `localSlot("k") { ... }` fills the fallback and
 * `localDataBoundList("src") { ... }` fills the itemTemplate.
 */
package com.streamify.sdui.studio.dsl

import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ArtworkShapeToken
import com.streamify.sdui.contract.BadgePill
import com.streamify.sdui.contract.BoxOverlay
import com.streamify.sdui.contract.ChipRow
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.ElevationToken
import com.streamify.sdui.contract.FilterChip
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.GradientBanner
import com.streamify.sdui.contract.Grid
import com.streamify.sdui.contract.HStack
import com.streamify.sdui.contract.HeroCollapseHeader
import com.streamify.sdui.contract.HorizontalCarousel
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.ProgressBar
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiAlignment
import com.streamify.sdui.contract.SduiButtonStyle
import com.streamify.sdui.contract.SduiContentScale
import com.streamify.sdui.contract.SduiEdgeInsets
import com.streamify.sdui.contract.SduiGradientDirection
import com.streamify.sdui.contract.SduiMediaCardVariant
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiNodeMeta
import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.SduiTextOverflow
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.TypoToken
import com.streamify.sdui.contract.VStack

/** Builds the [SduiNodeMeta] for one node from an optional `meta` lambda (all-null when empty). */
private fun buildNodeMeta(meta: SduiMetaBuilder.() -> Unit): SduiNodeMeta =
    SduiMetaBuilder().apply(meta).build()

/** Runs one container block in a fresh scope and freezes its accumulated children. */
private fun buildChildNodes(block: SduiNodeContainerBuilder.() -> Unit): List<SduiNode> =
    SduiNodeContainerBuilder().apply(block).children.toList()

open class SduiNodeContainerBuilder internal constructor() {

    /** Nodes appended by the builders below, in declaration order. */
    internal val children = mutableListOf<SduiNode>()

    // ------------------------------------------------------------------ layout containers

    /** Vertical stack: children arranged top-to-bottom. */
    fun vStack(
        spacing: Int? = null,
        alignment: SduiAlignment? = null,
        padding: SduiEdgeInsets? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += VStack(
            children = buildChildNodes(block),
            spacing = spacing,
            alignment = alignment,
            padding = padding,
            meta = buildNodeMeta(meta),
        )
    }

    /** Horizontal stack: children arranged start-to-end. */
    fun hStack(
        spacing: Int? = null,
        alignment: SduiAlignment? = null,
        padding: SduiEdgeInsets? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += HStack(
            children = buildChildNodes(block),
            spacing = spacing,
            alignment = alignment,
            padding = padding,
            meta = buildNodeMeta(meta),
        )
    }

    /** Overlay box: children stacked on the Z axis; the first child sizes the box. */
    fun boxOverlay(
        alignment: SduiAlignment? = null,
        padding: SduiEdgeInsets? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += BoxOverlay(
            children = buildChildNodes(block),
            alignment = alignment,
            padding = padding,
            meta = buildNodeMeta(meta),
        )
    }

    /** Fixed-column grid ([columns] 2..6 is a validator rule, not a DSL rule). */
    fun grid(
        columns: Int = 2,
        verticalSpacing: Int? = null,
        horizontalSpacing: Int? = null,
        padding: SduiEdgeInsets? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += Grid(
            children = buildChildNodes(block),
            columns = columns,
            verticalSpacing = verticalSpacing,
            horizontalSpacing = horizontalSpacing,
            padding = padding,
            meta = buildNodeMeta(meta),
        )
    }

    /** Horizontally paged carousel with snap behavior. */
    fun horizontalCarousel(
        itemSpacing: Int? = null,
        peekStartDp: Int? = null,
        peekEndDp: Int? = null,
        snap: Boolean = true,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += HorizontalCarousel(
            children = buildChildNodes(block),
            itemSpacing = itemSpacing,
            peekStartDp = peekStartDp,
            peekEndDp = peekEndDp,
            snap = snap,
            meta = buildNodeMeta(meta),
        )
    }

    /** Fixed-size spacer; a null dimension collapses on that axis. */
    fun spacer(heightDp: Int? = null, widthDp: Int? = null, meta: SduiMetaBuilder.() -> Unit = {}) {
        children += Spacer(heightDp = heightDp, widthDp = widthDp, meta = buildNodeMeta(meta))
    }

    // ------------------------------------------------------------------ atoms

    /** Tokenized text ([maxLines] interacts with [overflow] once exceeded). */
    fun tokenText(
        text: SduiText,
        typo: TypoToken = TypoToken.BODY_MEDIUM,
        color: ColorToken? = null,
        maxLines: Int? = null,
        overflow: SduiTextOverflow? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += TokenText(
            text = text,
            typo = typo,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
            meta = buildNodeMeta(meta),
        )
    }

    /** Primary interactive control; [enabledWhen] null = always enabled. */
    fun tokenButton(
        label: SduiText,
        action: SduiAction,
        style: SduiButtonStyle = SduiButtonStyle.FILLED,
        icon: String? = null,
        enabledWhen: SduiPredicate? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += TokenButton(
            label = label,
            action = action,
            style = style,
            icon = icon,
            enabledWhen = enabledWhen,
            meta = buildNodeMeta(meta),
        )
    }

    /** Selectable filter chip driven by a boolean [selectedRef]. */
    fun filterChip(
        label: SduiText,
        selectedRef: String? = null,
        action: SduiAction? = null,
        leadingIcon: String? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += FilterChip(
            label = label,
            selectedRef = selectedRef,
            action = action,
            leadingIcon = leadingIcon,
            meta = buildNodeMeta(meta),
        )
    }

    /** Compact status pill (e.g. "NEW", "EXPLICIT"). */
    fun badgePill(text: SduiText, color: ColorToken? = null, meta: SduiMetaBuilder.() -> Unit = {}) {
        children += BadgePill(text = text, color = color, meta = buildNodeMeta(meta))
    }

    /** Linear progress indicator; a null [progressRef] renders indeterminate. */
    fun progressBar(
        progressRef: String? = null,
        color: ColorToken? = null,
        trackColor: ColorToken? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += ProgressBar(
            progressRef = progressRef,
            color = color,
            trackColor = trackColor,
            meta = buildNodeMeta(meta),
        )
    }

    /** Icon glyph; interactive icons require a meta a11y content description (validator rule). */
    fun tokenIcon(
        icon: String,
        sizeDp: Int = 24,
        tint: ColorToken? = null,
        action: SduiAction? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += TokenIcon(
            icon = icon,
            sizeDp = sizeDp,
            tint = tint,
            action = action,
            meta = buildNodeMeta(meta),
        )
    }

    /** Artwork image; non-decorative images require [contentDescription] (validator rule). */
    fun artworkImage(
        artworkUri: String,
        shape: ArtworkShapeToken = ArtworkShapeToken.ROUNDED_MEDIUM,
        contentDescription: SduiText? = null,
        decorative: Boolean = false,
        heroKey: String? = null,
        contentScale: SduiContentScale = SduiContentScale.FIT,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += ArtworkImage(
            artworkUri = artworkUri,
            shape = shape,
            contentDescription = contentDescription,
            decorative = decorative,
            heroKey = heroKey,
            contentScale = contentScale,
            meta = buildNodeMeta(meta),
        )
    }

    // ------------------------------------------------------------------ composites

    /** Frosted-glass elevated card container. */
    fun glassCard(
        elevation: ElevationToken = ElevationToken.LEVEL_2,
        padding: SduiEdgeInsets? = null,
        cornerRadiusDp: Int? = null,
        action: SduiAction? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += GlassCard(
            children = buildChildNodes(block),
            elevation = elevation,
            padding = padding,
            cornerRadiusDp = cornerRadiusDp,
            action = action,
            meta = buildNodeMeta(meta),
        )
    }

    /** Full-bleed gradient banner for editorial content. */
    fun gradientBanner(
        colors: List<ColorToken> = listOf(ColorToken.PRIMARY, ColorToken.TERTIARY),
        direction: SduiGradientDirection = SduiGradientDirection.HORIZONTAL,
        padding: SduiEdgeInsets? = null,
        action: SduiAction? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += GradientBanner(
            children = buildChildNodes(block),
            colors = colors,
            direction = direction,
            padding = padding,
            action = action,
            meta = buildNodeMeta(meta),
        )
    }

    /** Collapsing toolbar header: oversized on scroll-in, pinned and compact once collapsed. */
    fun heroCollapseHeader(
        title: SduiText,
        subtitle: SduiText? = null,
        artworkUri: String? = null,
        heroKey: String? = null,
        collapsedHeightDp: Int = 96,
        expandedHeightDp: Int = 280,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += HeroCollapseHeader(
            title = title,
            subtitle = subtitle,
            artworkUri = artworkUri,
            heroKey = heroKey,
            collapsedHeightDp = collapsedHeightDp,
            expandedHeightDp = expandedHeightDp,
            meta = buildNodeMeta(meta),
        )
    }

    /** Horizontal scrolling row of filter/mood chips. */
    fun chipRow(
        spacing: Int? = null,
        padding: SduiEdgeInsets? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        block: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += ChipRow(
            children = buildChildNodes(block),
            spacing = spacing,
            padding = padding,
            meta = buildNodeMeta(meta),
        )
    }

    /** Sticky action bar for detail/entity headers (Play / Shuffle / Save). */
    fun stickyActionBar(
        primaryAction: SduiAction? = null,
        primaryLabel: SduiText? = null,
        secondaryAction: SduiAction? = null,
        secondaryLabel: SduiText? = null,
        saveAction: SduiAction? = null,
        elevation: ElevationToken = ElevationToken.LEVEL_2,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += StickyActionBar(
            primaryAction = primaryAction,
            primaryLabel = primaryLabel,
            secondaryAction = secondaryAction,
            secondaryLabel = secondaryLabel,
            saveAction = saveAction,
            elevation = elevation,
            meta = buildNodeMeta(meta),
        )
    }

    // ------------------------------------------------------------------ domain widgets

    /** Native track row widget; [trackRef] is resolved by the app's renderer ports. */
    fun trackRow(
        trackRef: String,
        showArtwork: Boolean = true,
        showIndex: Boolean = false,
        heroKey: String? = null,
        onTap: SduiAction? = null,
        onSecondaryAction: SduiAction? = null,
        bindNowPlayingId: String? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += TrackRow(
            trackRef = trackRef,
            showArtwork = showArtwork,
            showIndex = showIndex,
            heroKey = heroKey,
            onTap = onTap,
            onSecondaryAction = onSecondaryAction,
            bindNowPlayingId = bindNowPlayingId,
            meta = buildNodeMeta(meta),
        )
    }

    /** Native media (album/playlist/artist) card widget. */
    fun mediaCard(
        mediaRef: String,
        variant: SduiMediaCardVariant = SduiMediaCardVariant.COMPACT,
        heroKey: String? = null,
        onTap: SduiAction? = null,
        onSecondaryAction: SduiAction? = null,
        bindNowPlayingId: String? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
    ) {
        children += MediaCard(
            mediaRef = mediaRef,
            variant = variant,
            heroKey = heroKey,
            onTap = onTap,
            onSecondaryAction = onSecondaryAction,
            bindNowPlayingId = bindNowPlayingId,
            meta = buildNodeMeta(meta),
        )
    }

    // ------------------------------------------------------------------ hybrid data nodes

    /**
     * Hybrid native slot: the app provides content for [slotKey]; the trailing lambda builds the
     * server-authored [LocalSlot.fallback] rendered when no adapter is registered. The
     * [loading] and [empty] trees are named arguments.
     */
    fun localSlot(
        slotKey: String,
        meta: SduiMetaBuilder.() -> Unit = {},
        loading: SduiNodeContainerBuilder.() -> Unit = {},
        empty: SduiNodeContainerBuilder.() -> Unit = {},
        fallback: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += LocalSlot(
            slotKey = slotKey,
            fallback = buildChildNodes(fallback),
            loadingContent = buildChildNodes(loading),
            emptyContent = buildChildNodes(empty),
            meta = buildNodeMeta(meta),
        )
    }

    /**
     * Data-bound list over a local data source: the trailing lambda builds the per-item
     * [LocalDataBoundList.itemTemplate] (the only subtree where "item.*" state refs are
     * readable); [empty] and [loading] are named arguments.
     */
    fun localDataBoundList(
        sourceKey: String,
        pagination: SduiPaginationSpec? = null,
        meta: SduiMetaBuilder.() -> Unit = {},
        empty: SduiNodeContainerBuilder.() -> Unit = {},
        loading: SduiNodeContainerBuilder.() -> Unit = {},
        itemTemplate: SduiNodeContainerBuilder.() -> Unit = {},
    ) {
        children += LocalDataBoundList(
            sourceKey = sourceKey,
            itemTemplate = buildChildNodes(itemTemplate),
            emptyContent = buildChildNodes(empty),
            loadingContent = buildChildNodes(loading),
            pagination = pagination,
            meta = buildNodeMeta(meta),
        )
    }
}
