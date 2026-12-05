/**
 * Path-aware structural walk over the node trees of a screen document — the one place in the
 * studio that knows which child lists every node family owns.
 *
 * Shared by the DSL compiler checks (document-wide node id uniqueness, slot/source key grammars,
 * itemTemplate rules) and the schema diff (discriminator inventory, node counts). Paths follow
 * the same shape as the sdui-core validator's error paths, e.g.
 * "sections[2].children[0].children[1].fallback[0]" or "overlay.section.children[0]".
 */
package com.streamify.sdui.studio.dsl

import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.BadgePill
import com.streamify.sdui.contract.BoxOverlay
import com.streamify.sdui.contract.ChipRow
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
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.VStack

object SduiNodeWalk {

    /**
     * Every named child list owned by [node], in structural order: containers expose their
     * "children", LocalSlot its fallback/loading/empty trees, LocalDataBoundList its item
     * template and empty/loading trees. Exhaustive over all 20 node types — a new container
     * type in the contract breaks compilation here instead of being silently skipped.
     */
    fun childListsOf(node: SduiNode): List<Pair<String, List<SduiNode>>> = when (node) {
        is VStack -> listOf("children" to node.children)
        is HStack -> listOf("children" to node.children)
        is BoxOverlay -> listOf("children" to node.children)
        is Grid -> listOf("children" to node.children)
        is HorizontalCarousel -> listOf("children" to node.children)
        is Spacer -> emptyList()
        is TokenText -> emptyList()
        is TokenButton -> emptyList()
        is FilterChip -> emptyList()
        is BadgePill -> emptyList()
        is ProgressBar -> emptyList()
        is TokenIcon -> emptyList()
        is ArtworkImage -> emptyList()
        is GlassCard -> listOf("children" to node.children)
        is GradientBanner -> listOf("children" to node.children)
        is HeroCollapseHeader -> emptyList()
        is ChipRow -> listOf("children" to node.children)
        is StickyActionBar -> emptyList()
        is TrackRow -> emptyList()
        is MediaCard -> emptyList()
        is LocalSlot -> listOf(
            "fallback" to node.fallback,
            "loadingContent" to node.loadingContent,
            "emptyContent" to node.emptyContent,
        )
        is LocalDataBoundList -> listOf(
            "itemTemplate" to node.itemTemplate,
            "emptyContent" to node.emptyContent,
            "loadingContent" to node.loadingContent,
        )
    }

    /**
     * Depth-first pre-order walk of [roots]; [visitor] receives each node and its path, where
     * the node at `roots[i]` is `rootPath[i]` and nested lists append `.<listName>[i]`.
     */
    fun walk(roots: List<SduiNode>, rootPath: String, visitor: (node: SduiNode, path: String) -> Unit) {
        for (index in roots.indices) {
            val node = roots[index]
            val nodePath = "$rootPath[$index]"
            visitor(node, nodePath)
            for ((name, list) in childListsOf(node)) {
                walk(list, "$nodePath.$name", visitor)
            }
        }
    }

    /**
     * Walks every node tree of [document]: all [SduiScreenDocument.sections] children plus the
     * overlay section's children, under validator-shaped path prefixes.
     */
    fun walkDocument(document: SduiScreenDocument, visitor: (node: SduiNode, path: String) -> Unit) {
        for (index in document.sections.indices) {
            walk(document.sections[index].children, "sections[$index].children", visitor)
        }
        document.overlay?.section?.let { overlay ->
            walk(overlay.children, "overlay.section.children", visitor)
        }
    }

    /** Every node of [document] in depth-first document order (sections, then the overlay). */
    fun allNodes(document: SduiScreenDocument): List<SduiNode> {
        val nodes = ArrayList<SduiNode>()
        walkDocument(document) { node, _ -> nodes.add(node) }
        return nodes
    }

    /** Total node count of [document] across all sections and the overlay section. */
    fun countNodes(document: SduiScreenDocument): Int = allNodes(document).size
}
