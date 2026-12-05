/**
 * Backwards-compatibility diff of two screen bundles — the gate that answers "can I ship the
 * new document over clients pinned to the previous schemaVersion?" — plus the studio's
 * hard-coded wire catalog (every discriminator and token value, no reflection).
 */
package com.streamify.sdui.studio.diff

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
import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.VStack
import com.streamify.sdui.studio.dsl.SduiNodeWalk
import kotlinx.serialization.SerializationException

/** Review severity of one diff finding. */
enum class SduiDiffSeverity { BREAKING, WARNING, INFO }

/** One diff finding: [severity], a stable machine-readable [code] and a human [message]. */
data class SduiDiffFinding(val severity: SduiDiffSeverity, val code: String, val message: String)

/**
 * Result of one schema diff.
 *
 * @property findings every finding, ordered: version discipline first, then structural rules.
 * @property oldVersion the old document's schemaVersion (-1 when the old payload was undecodable).
 * @property newVersion the new document's schemaVersion (-1 when the new payload was undecodable).
 */
data class SduiSchemaDiffReport(
    val findings: List<SduiDiffFinding>,
    val oldVersion: Int,
    val newVersion: Int,
) {
    /** True when any finding is [SduiDiffSeverity.BREAKING] — the shipment gate. */
    val hasBreaking: Boolean get() = findings.any { it.severity == SduiDiffSeverity.BREAKING }

    /** One-line summary, e.g. "v3 -> v4: 1 breaking, 2 warning(s), 1 info". */
    fun summary(): String {
        if (findings.isEmpty()) return "v$oldVersion -> v$newVersion: compatible (no findings)"
        val breaking = findings.count { it.severity == SduiDiffSeverity.BREAKING }
        val warnings = findings.count { it.severity == SduiDiffSeverity.WARNING }
        val info = findings.count { it.severity == SduiDiffSeverity.INFO }
        return "v$oldVersion -> v$newVersion: $breaking breaking, $warnings warning(s), $info info"
    }
}

/**
 * Backwards-compatibility rules (old = schemaVersion N-1, new = N):
 * 1. schemaVersion downgrade = BREAKING "version-downgrade".
 * 2. version jump greater than +1 = WARNING "version-jump".
 * 3. Removed sections = WARNING "section-removed" (patches targeting them may dangle);
 *    added sections = INFO "section-added".
 * 4. Removed state refs = WARNING "state-ref-removed" (persisted state is orphaned).
 * 5. Removed experiment variants = WARNING "experiment-variant-removed"; weights reduced to 0 =
 *    WARNING "experiment-variant-zeroed" (bucketed clients keep stale assignments either way).
 * 6. Removed trigger ids = INFO "trigger-removed".
 * 7. Removed table keys = WARNING "table-key-removed".
 * 8. Node discriminators present in new but absent anywhere in old =
 *    INFO "discriminator-introduced" (old renderers cannot decode them).
 * 9. Total node growth above 50% = INFO "node-growth" (payload/latency review threshold).
 *
 * An undecodable OLD payload is BREAKING "old-payload-undecodable"; an undecodable NEW payload
 * is BREAKING "new-payload-undecodable" (there is nothing safe to say about an unparseable side).
 */
object SchemaDiff {

    /** Diffs two canonical payload texts; decode failures become BREAKING findings. */
    fun diff(oldJson: String, newJson: String): SduiSchemaDiffReport {
        val old = decode(oldJson)
        val new = decode(newJson)
        if (old.document == null || new.document == null) {
            val findings = ArrayList<SduiDiffFinding>()
            if (old.document == null) {
                findings.add(
                    SduiDiffFinding(
                        SduiDiffSeverity.BREAKING,
                        "old-payload-undecodable",
                        "old payload does not decode as a screen document: ${old.error}",
                    ),
                )
            }
            if (new.document == null) {
                findings.add(
                    SduiDiffFinding(
                        SduiDiffSeverity.BREAKING,
                        "new-payload-undecodable",
                        "new payload does not decode as a screen document: ${new.error}",
                    ),
                )
            }
            return SduiSchemaDiffReport(findings, old.document?.schemaVersion ?: -1, new.document?.schemaVersion ?: -1)
        }
        return diffDocuments(old.document, new.document)
    }

    /** The same rules over already-decoded documents. */
    fun diffDocuments(old: SduiScreenDocument, new: SduiScreenDocument): SduiSchemaDiffReport {
        val findings = ArrayList<SduiDiffFinding>()

        if (old.screenId != new.screenId) {
            findings.add(
                SduiDiffFinding(
                    SduiDiffSeverity.WARNING,
                    "screen-id-changed",
                    "screenId changed from '${old.screenId}' to '${new.screenId}'",
                ),
            )
        }

        // 1/2. version discipline
        if (new.schemaVersion < old.schemaVersion) {
            findings.add(
                SduiDiffFinding(
                    SduiDiffSeverity.BREAKING,
                    "version-downgrade",
                    "schemaVersion went backwards: v${old.schemaVersion} -> v${new.schemaVersion}",
                ),
            )
        } else if (new.schemaVersion - old.schemaVersion > 1) {
            findings.add(
                SduiDiffFinding(
                    SduiDiffSeverity.WARNING,
                    "version-jump",
                    "schemaVersion jumped from v${old.schemaVersion} to v${new.schemaVersion}; " +
                        "clients pinned to intermediate versions must refetch instead of patching",
                ),
            )
        }

        // 3. sections by id (including overlay.section, which shares the sectionId namespace)
        val oldSectionIds = LinkedHashSet<String>()
        for (section in old.sections) oldSectionIds.add(section.sectionId)
        old.overlay?.section?.let { oldSectionIds.add(it.sectionId) }

        val newSections = ArrayList<SduiSection>(new.sections.size + 1).apply {
            addAll(new.sections)
            new.overlay?.section?.let { add(it) }
        }
        val newSectionIds = HashSet<String>(newSections.size)
        for (section in newSections) newSectionIds.add(section.sectionId)
        for (sectionId in oldSectionIds) {
            if (sectionId !in newSectionIds) {
                findings.add(
                    SduiDiffFinding(
                        SduiDiffSeverity.WARNING,
                        "section-removed",
                        "section '$sectionId' was removed; patches and analytics targeting it may dangle",
                    ),
                )
            }
        }
        for (section in newSections) {
            if (section.sectionId !in oldSectionIds) {
                findings.add(
                    SduiDiffFinding(SduiDiffSeverity.INFO, "section-added", "section '${section.sectionId}' was added"),
                )
            }
        }

        // 4. declared state refs
        val newRefs = HashSet<String>()
        for (binding in new.state) newRefs.add(binding.ref)
        for (binding in old.state) {
            if (binding.ref !in newRefs) {
                findings.add(
                    SduiDiffFinding(
                        SduiDiffSeverity.WARNING,
                        "state-ref-removed",
                        "state ref '${binding.ref}' was removed; persisted state for it is orphaned",
                    ),
                )
            }
        }

        // 5. experiment variants (removed arms and zeroed weights)
        val newExperiments = HashMap<String, Map<String, Int>>()
        for (experiment in new.experiments) {
            newExperiments[experiment.name] = HashMap<String, Int>(experiment.variants.size).also { weights ->
                for (variant in experiment.variants) weights[variant.name] = variant.weight
            }
        }
        for (experiment in old.experiments) {
            val successorWeights = newExperiments[experiment.name]
            for (variant in experiment.variants) {
                if (successorWeights == null) {
                    findings.add(
                        SduiDiffFinding(
                            SduiDiffSeverity.WARNING,
                            "experiment-variant-removed",
                            "experiment '${experiment.name}' variant '${variant.name}' was removed; " +
                                "already-bucketed clients keep a stale assignment",
                        ),
                    )
                } else {
                    val newWeight = successorWeights[variant.name]
                    if (newWeight == null) {
                        findings.add(
                            SduiDiffFinding(
                                SduiDiffSeverity.WARNING,
                                "experiment-variant-removed",
                                "experiment '${experiment.name}' variant '${variant.name}' was removed; " +
                                    "already-bucketed clients keep a stale assignment",
                            ),
                        )
                    } else if (variant.weight > 0 && newWeight == 0) {
                        findings.add(
                            SduiDiffFinding(
                                SduiDiffSeverity.WARNING,
                                "experiment-variant-zeroed",
                                "experiment '${experiment.name}' variant '${variant.name}' weight was reduced " +
                                    "to 0; already-bucketed clients keep a stale assignment",
                            ),
                        )
                    }
                }
            }
        }

        // 6. triggers
        val newTriggerIds = HashSet<String>()
        for (trigger in new.triggers) newTriggerIds.add(trigger.triggerId)
        for (trigger in old.triggers) {
            if (trigger.triggerId !in newTriggerIds) {
                findings.add(
                    SduiDiffFinding(SduiDiffSeverity.INFO, "trigger-removed", "trigger '${trigger.triggerId}' was removed"),
                )
            }
        }

        // 7. table keys
        for ((tableId, oldTable) in old.tables) {
            val newTable = new.tables[tableId]
            for (key in oldTable.keys) {
                if (newTable?.containsKey(key) != true) {
                    findings.add(
                        SduiDiffFinding(
                            SduiDiffSeverity.WARNING,
                            "table-key-removed",
                            "table '$tableId' key '$key' was removed",
                        ),
                    )
                }
            }
        }

        // 8. newly introduced node discriminators
        val oldDiscriminators = SduiSchemaCatalog.discriminatorsUsed(old)
        for (discriminator in SduiSchemaCatalog.discriminatorsUsed(new)) {
            if (discriminator !in oldDiscriminators) {
                findings.add(
                    SduiDiffFinding(
                        SduiDiffSeverity.INFO,
                        "discriminator-introduced",
                        "node discriminator '$discriminator' is new (absent from the old document)",
                    ),
                )
            }
        }

        // 9. total node growth above 50%
        val oldCount = SduiNodeWalk.countNodes(old)
        val newCount = SduiNodeWalk.countNodes(new)
        if (oldCount > 0 && newCount > oldCount + oldCount / 2) {
            val growthPercent = ((newCount - oldCount) * 100) / oldCount
            findings.add(
                SduiDiffFinding(
                    SduiDiffSeverity.INFO,
                    "node-growth",
                    "total nodes grew from $oldCount to $newCount (+$growthPercent%), above the 50% review threshold",
                ),
            )
        }

        return SduiSchemaDiffReport(findings, old.schemaVersion, new.schemaVersion)
    }

    // ------------------------------------------------------------------ private helpers

    private class Decoded(val document: SduiScreenDocument?, val error: String?)

    private fun decode(json: String): Decoded = try {
        Decoded(SduiContractJson.decodeScreen(json), null)
    } catch (e: SerializationException) {
        Decoded(null, e.message ?: "malformed payload")
    } catch (e: IllegalArgumentException) {
        Decoded(null, e.message ?: "malformed payload")
    }
}

/**
 * The studio's hard-coded wire catalog: every class discriminator (nodes, texts, actions,
 * expressions, predicates, patches) and every token/operator enum value as it appears on the
 * wire. Kept as plain string lists — the wire format is frozen, and reflection-free inventory
 * is a hard requirement for this tool.
 */
object SduiSchemaCatalog {

    /** All 20 node "type" discriminators. */
    val NODE_DISCRIMINATORS: List<String> = listOf(
        "v_stack",
        "h_stack",
        "box_overlay",
        "grid",
        "horizontal_carousel",
        "spacer",
        "token_text",
        "token_button",
        "filter_chip",
        "badge_pill",
        "progress_bar",
        "token_icon",
        "artwork_image",
        "glass_card",
        "gradient_banner",
        "hero_collapse_header",
        "chip_row",
        "sticky_action_bar",
        "track_row",
        "media_card",
        "local_slot",
        "local_data_bound_list",
    )

    /** All 5 [com.streamify.sdui.contract.SduiText] discriminators. */
    val TEXT_DISCRIMINATORS: List<String> = listOf("res", "map", "table", "plural", "literal")

    /** All [com.streamify.sdui.contract.SduiAction] discriminators. */
    val ACTION_DISCRIMINATORS: List<String> = listOf(
        "navigate", "open_url", "emit", "set_state", "copy", "custom",
        "play_media", "play_collection", "enqueue_media", "open_media_menu", "toggle_library_save",
    )

    /** All 10 [com.streamify.sdui.contract.SduiExpr] discriminators. */
    val EXPR_DISCRIMINATORS: List<String> =
        listOf("bool", "int", "double", "string", "null", "ref", "list", "unary", "binary", "cond")

    /** All 4 [com.streamify.sdui.contract.SduiPredicate] discriminators. */
    val PREDICATE_DISCRIMINATORS: List<String> = listOf("not", "all", "any", "cmp")

    /** All 5 [com.streamify.sdui.contract.SduiPatch] discriminators. */
    val PATCH_DISCRIMINATORS: List<String> =
        listOf("insert_after", "replace_section", "remove_section", "update_state", "append_section_items")

    /** Operator enum inventories: enum name to wire values. */
    val OPERATOR_ENUMS: List<Pair<String, List<String>>> = listOf(
        "unaryOp" to listOf("not", "neg"),
        "binaryOp" to listOf(
            "and", "or", "add", "sub", "mul", "div", "mod", "min", "max",
            "eq", "ne", "lt", "le", "gt", "ge", "coalesce",
        ),
        "compareOp" to listOf("eq", "ne", "lt", "le", "gt", "ge", "in", "not_in", "starts_with", "ends_with", "contains"),
    )

    /** Token enum inventories: token name to wire values. */
    val TOKEN_ENUMS: List<Pair<String, List<String>>> = listOf(
        "typo" to listOf(
            "display_large", "display_medium", "display_small",
            "headline_large", "headline_medium", "headline_small",
            "title_large", "title_medium", "title_small",
            "body_large", "body_medium", "body_small",
            "label_large", "label_medium", "label_small",
        ),
        "color" to listOf(
            "primary", "on_primary", "primary_container", "on_primary_container",
            "secondary", "on_secondary", "secondary_container", "on_secondary_container",
            "tertiary", "on_tertiary", "tertiary_container", "on_tertiary_container",
            "error", "on_error", "error_container", "on_error_container",
            "background", "on_background", "surface", "on_surface", "surface_variant", "on_surface_variant",
            "outline", "outline_variant", "inverse_surface", "inverse_on_surface",
            "success", "on_success", "warning", "on_warning", "scrim",
        ),
        "elevation" to listOf("none", "level_1", "level_2", "level_3", "level_4", "level_5"),
        "artworkShape" to listOf("square", "rounded_small", "rounded_medium", "rounded_large", "circle", "stadium"),
        "textOverflow" to listOf("clip", "ellipsis", "fade"),
        "alignment" to listOf("start", "center", "end", "stretch"),
        "contentScale" to listOf("fit", "crop", "fill_bounds"),
        "gradientDirection" to listOf("horizontal", "vertical", "diagonal"),
        "buttonStyle" to listOf("filled", "tonal", "outlined", "text"),
        "mediaCardVariant" to listOf("compact", "wide", "hero"),
        "entryMode" to listOf("push", "replace", "modal"),
        "motionTier" to listOf("reduced", "standard", "enhanced"),
        "overlayPresentation" to listOf("bottom_sheet", "dialog"),
        "overlayDetent" to listOf("hidden", "peek", "half", "full"),
        "stateScope" to listOf("ephemeral_screen", "device_persisted", "profile_persisted"),
        "semanticRole" to listOf("button", "checkbox", "switch", "tab", "image", "link", "header", "list", "list_item"),
        "liveRegion" to listOf("polite", "assertive"),
    )

    /**
     * The wire "type" discriminator of one node — an exhaustive when over all 20 node types
     * (no reflection); a new node type in the contract breaks compilation here.
     */
    fun discriminatorOf(node: SduiNode): String = when (node) {
        is VStack -> "v_stack"
        is HStack -> "h_stack"
        is BoxOverlay -> "box_overlay"
        is Grid -> "grid"
        is HorizontalCarousel -> "horizontal_carousel"
        is Spacer -> "spacer"
        is TokenText -> "token_text"
        is TokenButton -> "token_button"
        is FilterChip -> "filter_chip"
        is BadgePill -> "badge_pill"
        is ProgressBar -> "progress_bar"
        is TokenIcon -> "token_icon"
        is ArtworkImage -> "artwork_image"
        is GlassCard -> "glass_card"
        is GradientBanner -> "gradient_banner"
        is HeroCollapseHeader -> "hero_collapse_header"
        is ChipRow -> "chip_row"
        is StickyActionBar -> "sticky_action_bar"
        is TrackRow -> "track_row"
        is MediaCard -> "media_card"
        is LocalSlot -> "local_slot"
        is LocalDataBoundList -> "local_data_bound_list"
    }

    /** Every node "type" discriminator used anywhere in [document] (sections + overlay). */
    fun discriminatorsUsed(document: SduiScreenDocument): Set<String> {
        val used = LinkedHashSet<String>()
        SduiNodeWalk.walkDocument(document) { node, _ -> used.add(discriminatorOf(node)) }
        return used
    }

    /** The full inventory as printable sections: (title, values) in catalog order. */
    fun sections(): List<Pair<String, List<String>>> = listOf(
        "nodes" to NODE_DISCRIMINATORS,
        "text" to TEXT_DISCRIMINATORS,
        "actions" to ACTION_DISCRIMINATORS,
        "exprs" to EXPR_DISCRIMINATORS,
        "predicates" to PREDICATE_DISCRIMINATORS,
        "patches" to PATCH_DISCRIMINATORS,
    ) + OPERATOR_ENUMS + TOKEN_ENUMS
}
