/**
 * Contract validation: full documents and patch documents checked against the identifier
 * grammars ([SduiIds]), wire limits ([SduiLimits]) and shell policy ([ShellConfig]) — the gate
 * every server payload passes before the renderer ever sees it.
 */
package com.streamify.sdui.core.validate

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
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiIds
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiPatch
import com.streamify.sdui.contract.SduiPatchDocument
import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiRouteTemplate
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.VStack
import com.streamify.sdui.contract.collectRefs
import com.streamify.sdui.contract.depth

/**
 * Every rule the validator can violate. Document rules address the document tree; patch rules
 * (the PATCH_* values) address the patch document and its ops.
 */
enum class SduiValidationIssue {
    /** Section count exceeds [SduiLimits.MAX_SECTIONS]. */
    TOO_MANY_SECTIONS,

    /** A section's node tree exceeds [SduiLimits.MAX_TREE_DEPTH]. */
    TREE_TOO_DEEP,

    /** Total node count exceeds [SduiLimits.MAX_TOTAL_NODES]. */
    TOO_MANY_NODES,

    /** Encoded payload exceeds [SduiLimits.MAX_PAYLOAD_BYTES]. */
    PAYLOAD_TOO_LARGE,

    /** An expression or predicate tree exceeds [SduiLimits.MAX_EXPR_DEPTH]. */
    EXPR_TOO_DEEP,

    /** [SduiScreenDocument.screenId] violates [SduiIds.SCREEN_ID]. */
    BAD_SCREEN_ID,

    /** A section id violates [SduiIds.SECTION_ID]. */
    BAD_SECTION_ID,

    /** A section id appears twice. */
    DUPLICATE_SECTION_ID,

    /** A node id appears twice in the document. */
    DUPLICATE_NODE_ID,

    /** A node id violates [SduiIds.NODE_ID]. */
    BAD_NODE_ID,

    /** A state ref violates [SduiIds.STATE_REF] (bindings, expressions, string refs, UpdateState) or a duplicate state binding. */
    BAD_STATE_REF,

    /** A [com.streamify.sdui.contract.LocalSlot] slotKey violates [SduiIds.SLOT_KEY]. */
    BAD_SLOT_KEY,

    /** A [LocalDataBoundList] sourceKey violates [SduiIds.SOURCE_KEY]. */
    BAD_SOURCE_KEY,

    /** A URL target is not https under an httpsOnly shell. */
    NON_HTTPS_URL,

    /** A [SduiAction.Navigate] route is not covered by the shell's deep-link allowlist. */
    ROUTE_NOT_ALLOWED,

    /** An interactive TokenIcon lacks meta.a11y.contentDescription. */
    ICON_WITHOUT_CONTENT_DESCRIPTION,

    /** A non-decorative ArtworkImage lacks contentDescription. */
    ARTWORK_WITHOUT_CONTENT_DESCRIPTION,

    /** A pagination spec violates its numeric ranges or the SOURCE_KEY grammar. */
    BAD_PAGINATION_SPEC,

    /** An experiment has no variants, a negative weight, or blank/duplicate variant names. */
    BAD_EXPERIMENT,

    /** A table value is neither [SduiText.LocalizedMap] nor [SduiText.Literal]. */
    BAD_TABLE_VALUE,

    /** A state ref is neither declared in document state nor exp./item.-prefixed. */
    UNDECLARED_STATE_REF,

    /** An "item." ref outside a LocalDataBoundList itemTemplate subtree, or an illegal item-scope write. */
    ITEM_REF_OUTSIDE_ITEM_SCOPE,

    /** A trigger id/event/timing field violates its rule. */
    BAD_TRIGGER,

    /** A patch op addresses a section that does not exist (or a foreign screen). */
    PATCH_TARGET_MISSING,

    /** A patch inserts more sections than [SduiLimits.MAX_SECTIONS_PER_PATCH]. */
    PATCH_TOO_MANY_SECTIONS,

    /** An inserted/replaced section id collides with a surviving id, or a replace changes the id. */
    PATCH_ID_CONFLICT,

    /** A patch document's baseRevision does not match the base document's revision. */
    PATCH_REVISION_MISMATCH,
}

/**
 * One violated rule at the document/patch path where it was detected — e.g.
 * "sections[2].children[0].meta.visibleWhen" or "patches[1].sections[0].sectionId".
 */
data class SduiValidationError(
    val issue: SduiValidationIssue,
    val path: String,
    val message: String,
)

/**
 * Result of one validation pass; [isValid] only when [errors] is empty.
 */
data class SduiValidationResult(val errors: List<SduiValidationError>) {
    /** True when no rule was violated. */
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Stateless validator for screen and patch documents; holds no state, safe to share.
 *
 * [validateDocument] collects ALL violations (never fails fast):
 * 1. [screenId][SduiScreenDocument.screenId] matches SCREEN_ID (BAD_SCREEN_ID).
 * 2. [sections][SduiScreenDocument.sections] count within MAX_SECTIONS (TOO_MANY_SECTIONS).
 * 3. Per section: sectionId grammar (BAD_SECTION_ID) and document-wide uniqueness
 *    (DUPLICATE_SECTION_ID).
 * 4. Node trees: per-section depth within MAX_TREE_DEPTH (TREE_TOO_DEEP, reported at the
 *    section's deepest path; a lone section child is depth 1) and total node count within
 *    MAX_TOTAL_NODES (TOO_MANY_NODES).
 * 5. Node meta.id grammar (BAD_NODE_ID) and document-wide uniqueness (DUPLICATE_NODE_ID).
 * 6. Every expression/predicate occurrence — visibleWhen, TokenButton.enabledWhen, formatter
 *    args of [SduiText.ResKey]/[SduiText.TableRef], [SduiAction.SetState].value and trigger
 *    conditions — obeys MAX_EXPR_DEPTH (EXPR_TOO_DEEP) and ref legality: STATE_REF grammar
 *    (BAD_STATE_REF), declared in document state or "exp."-prefixed
 *    (UNDECLARED_STATE_REF otherwise), and "item." refs readable only inside
 *    LocalDataBoundList itemTemplate subtrees (ITEM_REF_OUTSIDE_ITEM_SCOPE). Plain string
 *    refs — ProgressBar.progressRef, FilterChip.selectedRef, [SduiText.Plural].countRef and
 *    SetState.ref — follow the same declared/exp/item rule (item-scope writes are never
 *    legal: item scope is a read-only evaluation binding).
 * 7. State bindings: STATE_REF grammar and uniqueness (BAD_STATE_REF on the duplicate).
 * 8. Pagination specs (section-level and LocalDataBoundList): pageSize 1..100, maxPages
 *    1..50, initialPageCount 1..maxPages, prefetchDistance 0..50, non-blank sourceKey
 *    matching SOURCE_KEY (BAD_PAGINATION_SPEC; a blank sourceKey derives from the owning
 *    LocalDataBoundList).
 * 9. Experiments: non-empty variants, weights >= 0, unique non-blank names (BAD_EXPERIMENT).
 * 10. Triggers: triggerId grammar (SECTION_ID), non-blank event, non-negative
 *     cooldown/minSessionGap/maxPerDay (BAD_TRIGGER); condition refs follow rule 6 with
 *     "item." refs illegal (triggers never run in item scope).
 * 11. Tables: every value is [SduiText.LocalizedMap] or [SduiText.Literal] (BAD_TABLE_VALUE).
 * 12. httpsOnly shells: [SduiAction.OpenUrl].url, ArtworkImage.artworkUri and
 *     HeroCollapseHeader.artworkUri must start with "https://" (NON_HTTPS_URL).
 * 13. Navigate routes must match the shell allowlist: exact entry, or a trailing-star entry
 *     matching its bare prefix or any route under it ("playlist*" matches "playlist" and
 *     "playlist/42", not "playlistx"); an empty allowlist permits no route
 *     (ROUTE_NOT_ALLOWED).
 * 14. TokenIcon with an action requires meta.a11y.contentDescription
 *     (ICON_WITHOUT_CONTENT_DESCRIPTION); a non-decorative ArtworkImage requires
 *     contentDescription (ARTWORK_WITHOUT_CONTENT_DESCRIPTION).
 * 15. payloadBytes within MAX_PAYLOAD_BYTES (PAYLOAD_TOO_LARGE).
 *
 * The overlay section (when present) is validated with the same per-section rules under the
 * path prefix "overlay.section", participates in section/node id uniqueness and counts toward
 * MAX_TOTAL_NODES. Document-scoped texts (title, chrome.title, section titles, a11y
 * descriptions) walk the same expression rules as node texts.
 *
 * [validatePatch] first checks the patch document structurally (screen and revision match,
 * targets, per-op and total insert budgets, id collisions, UpdateState refs), then applies the
 * patch in memory (see [applyPatches]) and validates the POST-STATE document with
 * [validateDocument] — a patch is valid exactly when the document it produces is valid.
 * Section paths of post-state errors are remapped to the patch op that introduced the content
 * ("patches[i].sections[j]" / "patches[i].section"); nodes appended by AppendSectionItems keep
 * their post-state section path (mapping is section-granular). Targets are checked against the
 * section set as it evolves through the op sequence, so a section removed by an earlier op is
 * no longer a valid target.
 */
class SduiValidator {

    /**
     * Validates a full screen document; [payloadBytes] is the encoded size of the shipped
     * payload (0 skips the size rule).
     */
    fun validateDocument(
        doc: SduiScreenDocument,
        shell: ShellConfig,
        payloadBytes: Int = 0,
    ): SduiValidationResult {
        val ctx = contextFor(doc, shell)

        // 1. screen id
        if (!SduiIds.SCREEN_ID.matches(doc.screenId)) {
            ctx.error(SduiValidationIssue.BAD_SCREEN_ID, "screenId", "screen id '${doc.screenId}' does not match SCREEN_ID")
        }

        // 7. state bindings: grammar + duplicate refs (the declared set itself is
        // pre-populated by contextFor; duplicates are tracked separately)
        val seenBindingRefs = HashSet<String>(doc.state.size)
        for (index in doc.state.indices) {
            val binding = doc.state[index]
            val path = "state[$index].ref"
            if (!SduiIds.STATE_REF.matches(binding.ref)) {
                ctx.error(SduiValidationIssue.BAD_STATE_REF, path, "state ref '${binding.ref}' does not match STATE_REF")
            }
            if (!seenBindingRefs.add(binding.ref)) {
                ctx.error(SduiValidationIssue.BAD_STATE_REF, path, "duplicate state binding for ref '${binding.ref}'")
            }
        }

        // 9. experiments
        val seenExperimentNames = HashSet<String>(doc.experiments.size)
        for (index in doc.experiments.indices) {
            val experiment = doc.experiments[index]
            var invalid = experiment.variants.isEmpty() ||
                experiment.name.isBlank() ||
                !seenExperimentNames.add(experiment.name) ||
                !SduiIds.STATE_REF.matches("$EXPERIMENT_PREFIX${experiment.name}")
            val names = HashSet<String>(experiment.variants.size)
            for (variantIndex in experiment.variants.indices) {
                val variant = experiment.variants[variantIndex]
                if (variant.weight < 0) invalid = true
                if (variant.name.isBlank() || !names.add(variant.name)) invalid = true
            }
            if (invalid) {
                ctx.error(
                    SduiValidationIssue.BAD_EXPERIMENT,
                    "experiments[$index]",
                    "experiment '${experiment.name}' needs a unique STATE_REF-compatible name, " +
                        "non-empty variants with non-negative weights and unique non-blank names",
                )
            }
        }

        // 10. triggers (conditions refs follow rule 6; "item." is illegal in triggers)
        val seenTriggerIds = HashSet<String>(doc.triggers.size)
        for (index in doc.triggers.indices) {
            val trigger = doc.triggers[index]
            val path = "triggers[$index]"
            val duplicate = !seenTriggerIds.add(trigger.triggerId)
            val invalid = duplicate ||
                !SduiIds.SECTION_ID.matches(trigger.triggerId) ||
                trigger.event.isBlank() ||
                trigger.cooldownMs < 0L ||
                trigger.minSessionGapMs < 0L ||
                trigger.maxPerDay < 0
            if (invalid) {
                ctx.error(
                    SduiValidationIssue.BAD_TRIGGER,
                    path,
                    "trigger '${trigger.triggerId}' needs a unique SECTION_ID id, a non-blank event and " +
                        "non-negative cooldown/minSessionGap/maxPerDay",
                )
            }
            trigger.conditions?.let { conditions ->
                walkPredicate(conditions, "$path.conditions", inItemScope = false, ctx)
            }
            trigger.action?.let { action ->
                walkAction(action, "$path.action", inItemScope = false, ctx)
            }
        }

        // 11. tables: LocalizedMap or Literal values only
        for ((tableId, table) in doc.tables) {
            for ((key, value) in table) {
                if (value !is SduiText.LocalizedMap && value !is SduiText.Literal) {
                    ctx.error(
                        SduiValidationIssue.BAD_TABLE_VALUE,
                        "tables.$tableId.$key",
                        "table values must be LocalizedMap or Literal",
                    )
                }
            }
        }

        // document-scoped texts
        walkText(doc.title, "title", inItemScope = false, ctx)
        walkText(doc.chrome.title, "chrome.title", inItemScope = false, ctx)

        // 2. section budget
        if (doc.sections.size > SduiLimits.MAX_SECTIONS) {
            ctx.error(
                SduiValidationIssue.TOO_MANY_SECTIONS,
                "sections",
                "document has ${doc.sections.size} sections, limit ${SduiLimits.MAX_SECTIONS}",
            )
        }

        // 3/4/5/6/8/12/13/14 per section (+ the overlay section with the same rules)
        val seenSectionIds = HashSet<String>(doc.sections.size + 1)
        for (index in doc.sections.indices) {
            walkSection(doc.sections[index], "sections[$index]", seenSectionIds, ctx)
        }
        doc.overlay?.section?.let { overlay ->
            walkSection(overlay, "overlay.section", seenSectionIds, ctx)
        }

        if (ctx.totalNodes > SduiLimits.MAX_TOTAL_NODES) {
            ctx.error(
                SduiValidationIssue.TOO_MANY_NODES,
                "sections",
                "document has ${ctx.totalNodes} nodes across all sections, limit ${SduiLimits.MAX_TOTAL_NODES}",
            )
        }

        // 15. payload budget
        if (payloadBytes > SduiLimits.MAX_PAYLOAD_BYTES) {
            ctx.error(
                SduiValidationIssue.PAYLOAD_TOO_LARGE,
                "payload",
                "payload is $payloadBytes bytes, limit ${SduiLimits.MAX_PAYLOAD_BYTES}",
            )
        }

        return SduiValidationResult(ctx.errors)
    }

    /**
     * Validates a patch document against [base] under [shell]: screen and revision match, op
     * targets, insert budgets (per op AND per document), id collisions and UpdateState refs,
     * then the full post-state document (see the class KDoc for the path remapping).
     */
    fun validatePatch(
        patch: SduiPatchDocument,
        base: SduiScreenDocument,
        shell: ShellConfig,
    ): SduiValidationResult {
        val ctx = contextFor(base, shell)

        if (patch.screenId != base.screenId) {
            ctx.error(
                SduiValidationIssue.PATCH_TARGET_MISSING,
                "screenId",
                "patch targets screen '${patch.screenId}' but the base document is '${base.screenId}'",
            )
        }
        if (patch.baseRevision != base.revision) {
            ctx.error(
                SduiValidationIssue.PATCH_REVISION_MISMATCH,
                "baseRevision",
                "patch base revision ${patch.baseRevision} does not match document revision ${base.revision}",
            )
        }

        // Live section-id simulation: starts as the base ids and evolves op by op, so targets
        // and collisions are checked against the state the engine will actually apply.
        val liveIds = ArrayList<String>(base.sections.size)
        for (index in base.sections.indices) liveIds.add(base.sections[index].sectionId)
        var totalInserted = 0
        for (patchIndex in patch.patches.indices) {
            val op = patch.patches[patchIndex]
            val path = "patches[$patchIndex]"
            when (op) {
                is SduiPatch.InsertAfter -> {
                    if (op.afterSectionId.isNotEmpty() && !liveIds.contains(op.afterSectionId)) {
                        ctx.error(
                            SduiValidationIssue.PATCH_TARGET_MISSING,
                            "$path.afterSectionId",
                            "insert_after anchor '${op.afterSectionId}' not found",
                        )
                    }
                    if (op.sections.size > SduiLimits.MAX_SECTIONS_PER_PATCH) {
                        ctx.error(
                            SduiValidationIssue.PATCH_TOO_MANY_SECTIONS,
                            "$path.sections",
                            "op inserts ${op.sections.size} sections, limit ${SduiLimits.MAX_SECTIONS_PER_PATCH}",
                        )
                    }
                    totalInserted += op.sections.size
                    for (sectionIndex in op.sections.indices) {
                        val sectionId = op.sections[sectionIndex].sectionId
                        if (liveIds.contains(sectionId)) {
                            ctx.error(
                                SduiValidationIssue.PATCH_ID_CONFLICT,
                                "$path.sections[$sectionIndex].sectionId",
                                "inserted section id '$sectionId' collides with a surviving section",
                            )
                        }
                        liveIds.add(sectionId)
                    }
                }

                is SduiPatch.ReplaceSection -> {
                    val index = liveIds.indexOf(op.sectionId)
                    if (index < 0) {
                        ctx.error(
                            SduiValidationIssue.PATCH_TARGET_MISSING,
                            "$path.sectionId",
                            "replace_section target '${op.sectionId}' not found",
                        )
                    } else {
                        if (op.section.sectionId != op.sectionId) {
                            ctx.error(
                                SduiValidationIssue.PATCH_ID_CONFLICT,
                                "$path.section.sectionId",
                                "replace_section section id '${op.section.sectionId}' must match " +
                                    "target '${op.sectionId}'",
                            )
                        }
                        liveIds[index] = op.section.sectionId
                        if (liveIds.count { it == op.section.sectionId } > 1) {
                            ctx.error(
                                SduiValidationIssue.PATCH_ID_CONFLICT,
                                "$path.section.sectionId",
                                "replacement section id '${op.section.sectionId}' collides with a " +
                                    "surviving section",
                            )
                        }
                    }
                }

                is SduiPatch.RemoveSection -> {
                    if (!liveIds.remove(op.sectionId)) {
                        ctx.error(
                            SduiValidationIssue.PATCH_TARGET_MISSING,
                            "$path.sectionId",
                            "remove_section target '${op.sectionId}' not found",
                        )
                    }
                }

                is SduiPatch.AppendSectionItems -> {
                    if (!liveIds.contains(op.sectionId)) {
                        ctx.error(
                            SduiValidationIssue.PATCH_TARGET_MISSING,
                            "$path.sectionId",
                            "append_section_items target '${op.sectionId}' not found",
                        )
                    }
                }

                is SduiPatch.UpdateState -> {
                    for ((ref, _) in op.updates) {
                        if (!SduiIds.STATE_REF.matches(ref)) {
                            ctx.error(
                                SduiValidationIssue.BAD_STATE_REF,
                                "$path.updates.$ref",
                                "update_state ref '$ref' does not match STATE_REF",
                            )
                        } else {
                            val legal = ref in ctx.declaredRefs ||
                                ref.startsWith(EXPERIMENT_PREFIX) ||
                                ref.startsWith(ITEM_PREFIX)
                            if (!legal) {
                                ctx.error(
                                    SduiValidationIssue.BAD_STATE_REF,
                                    "$path.updates.$ref",
                                    "update_state ref '$ref' is neither declared in base state nor " +
                                        "exp./item.-prefixed",
                                )
                            }
                        }
                    }
                }
            }
        }
        if (totalInserted > SduiLimits.MAX_SECTIONS_PER_PATCH) {
            ctx.error(
                SduiValidationIssue.PATCH_TOO_MANY_SECTIONS,
                "patches",
                "patch document inserts $totalInserted sections in total, " +
                    "limit ${SduiLimits.MAX_SECTIONS_PER_PATCH}",
            )
        }

        // Post-state validation: the applied document must itself be valid ("validate ==
        // validate post-state"); section errors are remapped to the introducing patch op.
        val (postState, origins) = applyWithOrigins(base, patch)
        val postResult = validateDocument(postState, shell)
        return SduiValidationResult(ctx.errors + mapToPatchPaths(postResult.errors, origins))
    }

    /**
     * Single source of truth for patch application, shared by [validatePatch] (post-state
     * validation) and the patch engine. Structural semantics per [SduiPatch] variant:
     * InsertAfter inserts after the anchor section (empty anchor or a missing anchor appends
     * at the end — the validator rejects the latter first); ReplaceSection swaps in place;
     * RemoveSection removes; AppendSectionItems appends to the section's children; UpdateState
     * performs NO structural change (store-routed by the caller). Targets missing at apply
     * time are tolerated as no-ops for the same reason. The result keeps the base document's
     * revision and all document-scoped wiring; only [SduiScreenDocument.sections] changes.
     */
    internal fun applyPatches(
        base: SduiScreenDocument,
        patchDocument: SduiPatchDocument,
    ): SduiScreenDocument = applyWithOrigins(base, patchDocument).first

    // ------------------------------------------------------------------ private helpers

    /**
     * Fresh walk state for one validation pass over [doc]: the declared-ref set (grammar and
     * duplicates are checked separately by [validateDocument]), shell policy and the error
     * accumulator.
     */
    private fun contextFor(doc: SduiScreenDocument, shell: ShellConfig): ValidationContext {
        val declared = HashSet<String>(doc.state.size)
        for (index in doc.state.indices) declared.add(doc.state[index].ref)
        val triggerIds = HashSet<String>(doc.triggers.size)
        for (index in doc.triggers.indices) triggerIds.add(doc.triggers[index].triggerId)
        return ValidationContext(
            declaredRefs = declared,
            declaredTriggerIds = triggerIds,
            httpsOnly = shell.httpsOnly,
            deepLinkAllowlist = shell.deepLinkAllowlist,
            routeTemplates = shell.routeTemplates,
        )
    }

    /** Per-section rules: ids, texts, pagination, and the depth-bounded children walk. */
    private fun walkSection(
        section: SduiSection,
        path: String,
        seenSectionIds: HashSet<String>,
        ctx: ValidationContext,
    ) {
        if (!SduiIds.SECTION_ID.matches(section.sectionId)) {
            ctx.error(SduiValidationIssue.BAD_SECTION_ID, "$path.sectionId", "section id '${section.sectionId}' does not match SECTION_ID")
        }
        if (!seenSectionIds.add(section.sectionId)) {
            ctx.error(SduiValidationIssue.DUPLICATE_SECTION_ID, "$path.sectionId", "duplicate section id '${section.sectionId}'")
        }
        walkText(section.title, "$path.title", inItemScope = false, ctx)
        section.a11y?.let { a11y ->
            walkText(a11y.contentDescription, "$path.a11y.contentDescription", inItemScope = false, ctx)
            walkText(a11y.stateDescription, "$path.a11y.stateDescription", inItemScope = false, ctx)
        }
        section.pagination?.let { validatePaginationSpec(it, "$path.pagination", ctx) }
        section.triggerId?.let { triggerId ->
            if (!SduiIds.SECTION_ID.matches(triggerId) || triggerId !in ctx.declaredTriggerIds) {
                ctx.error(
                    SduiValidationIssue.BAD_TRIGGER,
                    "$path.triggerId",
                    "section triggerId '$triggerId' must match SECTION_ID and reference a declared trigger",
                )
            }
        }
        val deepest = walkChildren(section.children, "$path.children", parentDepth = 0, inItemScope = false, ctx)
        if (deepest.first > SduiLimits.MAX_TREE_DEPTH) {
            ctx.error(
                SduiValidationIssue.TREE_TOO_DEEP,
                deepest.second,
                "section '${section.sectionId}' node tree depth ${deepest.first} exceeds " +
                    "MAX_TREE_DEPTH ${SduiLimits.MAX_TREE_DEPTH}",
            )
        }
    }

    /**
     * Walks one node at [path]/[depth]: counts it, validates its id, meta predicate, a11y
     * texts and node-specific fields, recurses into child lists, and returns the deepest
     * `(depth, path)` reached in this subtree (the node itself for leaves).
     */
    private fun walkNode(
        node: SduiNode,
        path: String,
        depth: Int,
        inItemScope: Boolean,
        ctx: ValidationContext,
    ): Pair<Int, String> {
        ctx.totalNodes++
        val id = node.meta.id
        if (id != null) {
            if (!SduiIds.NODE_ID.matches(id)) {
                ctx.error(SduiValidationIssue.BAD_NODE_ID, "$path.meta.id", "node id '$id' does not match NODE_ID")
            }
            val firstPath = ctx.seenNodeIds[id]
            if (firstPath != null) {
                ctx.error(
                    SduiValidationIssue.DUPLICATE_NODE_ID,
                    "$path.meta.id",
                    "duplicate node id '$id' (first seen at '$firstPath')",
                )
            } else {
                ctx.seenNodeIds[id] = path
            }
        }
        node.meta.visibleWhen?.let { predicate ->
            walkPredicate(predicate, "$path.meta.visibleWhen", inItemScope, ctx)
        }
        node.meta.a11y?.let { a11y ->
            walkText(a11y.contentDescription, "$path.meta.a11y.contentDescription", inItemScope, ctx)
            walkText(a11y.stateDescription, "$path.meta.a11y.stateDescription", inItemScope, ctx)
        }
        var deepest = depth to path
        when (node) {
            is VStack ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is HStack ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is BoxOverlay ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is Grid ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is HorizontalCarousel ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is Spacer -> Unit

            is TokenText -> walkText(node.text, "$path.text", inItemScope, ctx)

            is TokenButton -> {
                walkText(node.label, "$path.label", inItemScope, ctx)
                node.enabledWhen?.let { predicate ->
                    walkPredicate(predicate, "$path.enabledWhen", inItemScope, ctx)
                }
                walkAction(node.action, "$path.action", inItemScope, ctx)
            }

            is FilterChip -> {
                walkText(node.label, "$path.label", inItemScope, ctx)
                node.selectedRef?.let { ref ->
                    checkRef(ref, "$path.selectedRef", inItemScope, isWrite = false, ctx)
                }
                node.action?.let { action -> walkAction(action, "$path.action", inItemScope, ctx) }
            }

            is BadgePill -> walkText(node.text, "$path.text", inItemScope, ctx)

            is ProgressBar -> node.progressRef?.let { ref ->
                checkRef(ref, "$path.progressRef", inItemScope, isWrite = false, ctx)
            }

            is TokenIcon -> {
                if (node.action != null && node.meta.a11y?.contentDescription == null) {
                    ctx.error(
                        SduiValidationIssue.ICON_WITHOUT_CONTENT_DESCRIPTION,
                        path,
                        "interactive TokenIcon requires meta.a11y.contentDescription",
                    )
                }
                node.action?.let { action -> walkAction(action, "$path.action", inItemScope, ctx) }
            }

            is ArtworkImage -> {
                if (!node.decorative && node.contentDescription == null) {
                    ctx.error(
                        SduiValidationIssue.ARTWORK_WITHOUT_CONTENT_DESCRIPTION,
                        path,
                        "non-decorative ArtworkImage requires contentDescription",
                    )
                }
                if (ctx.httpsOnly && !isStrictHttpsUrl(node.artworkUri)) {
                    ctx.error(
                        SduiValidationIssue.NON_HTTPS_URL,
                        "$path.artworkUri",
                        "artwork uri '${node.artworkUri}' is not https",
                    )
                }
                walkText(node.contentDescription, "$path.contentDescription", inItemScope, ctx)
            }

            is GlassCard -> {
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))
                node.action?.let { action -> walkAction(action, "$path.action", inItemScope, ctx) }
            }

            is GradientBanner -> {
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))
                node.action?.let { action -> walkAction(action, "$path.action", inItemScope, ctx) }
            }

            is HeroCollapseHeader -> {
                walkText(node.title, "$path.title", inItemScope, ctx)
                node.subtitle?.let { walkText(it, "$path.subtitle", inItemScope, ctx) }
                val artworkUri = node.artworkUri
                if (ctx.httpsOnly && artworkUri != null && !isStrictHttpsUrl(artworkUri)) {
                    ctx.error(
                        SduiValidationIssue.NON_HTTPS_URL,
                        "$path.artworkUri",
                        "artwork uri '$artworkUri' is not https",
                    )
                }
            }

            is ChipRow ->
                deepest = deeperDeepest(deepest, walkChildren(node.children, "$path.children", depth, inItemScope, ctx))

            is StickyActionBar -> {
                walkText(node.primaryLabel, "$path.primaryLabel", inItemScope, ctx)
                walkText(node.secondaryLabel, "$path.secondaryLabel", inItemScope, ctx)
                node.primaryAction?.let { walkAction(it, "$path.primaryAction", inItemScope, ctx) }
                node.secondaryAction?.let { walkAction(it, "$path.secondaryAction", inItemScope, ctx) }
                node.saveAction?.let { walkAction(it, "$path.saveAction", inItemScope, ctx) }
            }

            is TrackRow -> {
                node.onTap?.let { walkAction(it, "$path.onTap", inItemScope, ctx) }
                node.onSecondaryAction?.let { walkAction(it, "$path.onSecondaryAction", inItemScope, ctx) }
                node.bindNowPlayingId?.let { ref ->
                    checkRef(ref, "$path.bindNowPlayingId", inItemScope, isWrite = false, ctx)
                }
            }

            is MediaCard -> {
                node.onTap?.let { walkAction(it, "$path.onTap", inItemScope, ctx) }
                node.onSecondaryAction?.let { walkAction(it, "$path.onSecondaryAction", inItemScope, ctx) }
                node.bindNowPlayingId?.let { ref ->
                    checkRef(ref, "$path.bindNowPlayingId", inItemScope, isWrite = false, ctx)
                }
            }

            is LocalSlot -> {
                if (!SduiIds.SLOT_KEY.matches(node.slotKey)) {
                    ctx.error(
                        SduiValidationIssue.BAD_SLOT_KEY,
                        "$path.slotKey",
                        "slot key '${node.slotKey}' does not match SLOT_KEY",
                    )
                }
                deepest = deeperDeepest(deepest, walkChildren(node.fallback, "$path.fallback", depth, inItemScope, ctx))
                deepest = deeperDeepest(deepest, walkChildren(node.loadingContent, "$path.loadingContent", depth, inItemScope, ctx))
                deepest = deeperDeepest(deepest, walkChildren(node.emptyContent, "$path.emptyContent", depth, inItemScope, ctx))
            }

            is LocalDataBoundList -> {
                if (!SduiIds.SOURCE_KEY.matches(node.sourceKey)) {
                    ctx.error(
                        SduiValidationIssue.BAD_SOURCE_KEY,
                        "$path.sourceKey",
                        "source key '${node.sourceKey}' does not match SOURCE_KEY",
                    )
                }
                node.pagination?.let { validatePaginationSpec(it, "$path.pagination", ctx) }
                // itemTemplate is the ONLY subtree where "item." refs are readable; the
                // empty/loading trees render outside per-item scope and keep the incoming flag.
                deepest = deeperDeepest(
                    deepest,
                    walkChildren(node.itemTemplate, "$path.itemTemplate", depth, inItemScope = true, ctx),
                )
                deepest = deeperDeepest(deepest, walkChildren(node.emptyContent, "$path.emptyContent", depth, inItemScope, ctx))
                deepest = deeperDeepest(deepest, walkChildren(node.loadingContent, "$path.loadingContent", depth, inItemScope, ctx))
            }
        }
        return deepest
    }

    /**
     * Walks a node list ([listPath] + "[index]" per child) whose parent sits at [parentDepth];
     * children therefore live at parentDepth + 1 (section children pass parentDepth = 0, so a
     * lone section child is depth 1). Returns the deepest `(depth, path)` of the list,
     * `(0, "")` when empty.
     */
    private fun walkChildren(
        children: List<SduiNode>,
        listPath: String,
        parentDepth: Int,
        inItemScope: Boolean,
        ctx: ValidationContext,
    ): Pair<Int, String> {
        var deepest = 0 to ""
        for (index in children.indices) {
            deepest = deeperDeepest(
                deepest,
                walkNode(children[index], "$listPath[$index]", parentDepth + 1, inItemScope, ctx),
            )
        }
        return deepest
    }

    /** Max of two `(depth, path)` pairs by depth; ties keep [current]. */
    private fun deeperDeepest(current: Pair<Int, String>, candidate: Pair<Int, String>): Pair<Int, String> =
        if (candidate.first > current.first) candidate else current

    /** Rule 6 for one expression: depth budget, then ref legality of every collected ref. */
    private fun walkExpr(expr: SduiExpr, path: String, inItemScope: Boolean, ctx: ValidationContext) {
        val depth = expr.depth()
        if (depth > SduiLimits.MAX_EXPR_DEPTH) {
            ctx.error(
                SduiValidationIssue.EXPR_TOO_DEEP,
                path,
                "expression depth $depth exceeds MAX_EXPR_DEPTH ${SduiLimits.MAX_EXPR_DEPTH}",
            )
        }
        for (ref in expr.collectRefs()) {
            checkRef(ref, path, inItemScope, isWrite = false, ctx)
        }
    }

    /** Rule 6 for one predicate: depth budget, then ref legality of every collected ref. */
    private fun walkPredicate(predicate: SduiPredicate, path: String, inItemScope: Boolean, ctx: ValidationContext) {
        val depth = predicate.depth()
        if (depth > SduiLimits.MAX_EXPR_DEPTH) {
            ctx.error(
                SduiValidationIssue.EXPR_TOO_DEEP,
                path,
                "predicate depth $depth exceeds MAX_EXPR_DEPTH ${SduiLimits.MAX_EXPR_DEPTH}",
            )
        }
        for (ref in predicate.collectRefs()) {
            checkRef(ref, path, inItemScope, isWrite = false, ctx)
        }
    }

    /** Rule 6 for one text: formatter-arg expressions and the plural count ref. */
    private fun walkText(text: SduiText?, path: String, inItemScope: Boolean, ctx: ValidationContext) {
        if (text == null) return
        when (text) {
            is SduiText.ResKey -> walkArgs(text.args, path, inItemScope, ctx)
            is SduiText.TableRef -> walkArgs(text.args, path, inItemScope, ctx)
            is SduiText.Plural -> checkRef(text.countRef, "$path.countRef", inItemScope, isWrite = false, ctx)
            is SduiText.LocalizedMap, is SduiText.Literal -> Unit
        }
    }

    private fun walkArgs(args: List<SduiExpr>, path: String, inItemScope: Boolean, ctx: ValidationContext) {
        for (index in args.indices) {
            walkExpr(args[index], "$path.args[$index]", inItemScope, ctx)
        }
    }

    /** Route allowlist, https policy, SetState refs and CopyToClipboard texts for one action. */
    private fun walkAction(action: SduiAction, path: String, inItemScope: Boolean, ctx: ValidationContext) {
        when (action) {
            is SduiAction.Navigate ->
                if (!routeAllowed(ctx.deepLinkAllowlist, ctx.routeTemplates, action.route)) {
                    ctx.error(
                        SduiValidationIssue.ROUTE_NOT_ALLOWED,
                        "$path.route",
                        "route '${action.route}' is not covered by the deep-link allowlist",
                    )
                }

            is SduiAction.OpenUrl ->
                if (ctx.httpsOnly && !isStrictHttpsUrl(action.url)) {
                    ctx.error(SduiValidationIssue.NON_HTTPS_URL, "$path.url", "url '${action.url}' is not https")
                }

            is SduiAction.SetState -> {
                checkRef(action.ref, "$path.ref", inItemScope, isWrite = true, ctx)
                walkExpr(action.value, "$path.value", inItemScope, ctx)
            }

            is SduiAction.CopyToClipboard -> walkText(action.text, "$path.text", inItemScope, ctx)

            is SduiAction.Emit,
            is SduiAction.Custom,
            is SduiAction.PlayMedia,
            is SduiAction.PlayCollection,
            is SduiAction.EnqueueMedia,
            is SduiAction.OpenMediaMenu,
            is SduiAction.ToggleLibrarySave -> Unit
        }
    }

    /**
     * Ref legality shared by expression refs and plain string refs: STATE_REF grammar, then
     * item-scope legality ("item." refs are readable only inside itemTemplate subtrees and
     * never writable — [isWrite] marks store-write targets like SetState.ref), then
     * exp/declared legality.
     */
    private fun checkRef(
        ref: String,
        path: String,
        inItemScope: Boolean,
        isWrite: Boolean,
        ctx: ValidationContext,
    ) {
        if (!SduiIds.STATE_REF.matches(ref)) {
            ctx.error(SduiValidationIssue.BAD_STATE_REF, path, "state ref '$ref' does not match STATE_REF")
            return
        }
        if (ref.startsWith(ITEM_PREFIX)) {
            if (isWrite || !inItemScope) {
                ctx.error(
                    SduiValidationIssue.ITEM_REF_OUTSIDE_ITEM_SCOPE,
                    path,
                    "item ref '$ref' is only readable inside a LocalDataBoundList itemTemplate",
                )
            }
            return
        }
        if (ref.startsWith(EXPERIMENT_PREFIX)) return
        if (ref.startsWith(SYS_PREFIX) || ref.startsWith(PARAM_PREFIX)) {
            if (isWrite) {
                ctx.error(
                    SduiValidationIssue.UNDECLARED_STATE_REF,
                    path,
                    "read-only ref '$ref' cannot be written via SetState",
                )
            }
            return
        }
        if (ref in ctx.declaredRefs) return
        ctx.error(SduiValidationIssue.UNDECLARED_STATE_REF, path, "state ref '$ref' is not declared in document state")
    }

    /** Rule 8: numeric ranges and (for non-blank sourceKeys) the SOURCE_KEY grammar. */
    private fun validatePaginationSpec(spec: SduiPaginationSpec, path: String, ctx: ValidationContext) {
        val problems = ArrayList<String>()
        if (spec.pageSize < MIN_PAGE_SIZE || spec.pageSize > MAX_PAGE_SIZE) {
            problems.add("pageSize ${spec.pageSize} outside $MIN_PAGE_SIZE..$MAX_PAGE_SIZE")
        }
        if (spec.maxPages < MIN_MAX_PAGES || spec.maxPages > MAX_MAX_PAGES) {
            problems.add("maxPages ${spec.maxPages} outside $MIN_MAX_PAGES..$MAX_MAX_PAGES")
        }
        if (spec.initialPageCount < 1 || spec.initialPageCount > spec.maxPages) {
            problems.add("initialPageCount ${spec.initialPageCount} outside 1..${spec.maxPages}")
        }
        if (spec.prefetchDistance < MIN_PREFETCH_DISTANCE || spec.prefetchDistance > MAX_PREFETCH_DISTANCE) {
            problems.add("prefetchDistance ${spec.prefetchDistance} outside $MIN_PREFETCH_DISTANCE..$MAX_PREFETCH_DISTANCE")
        }
        if (spec.sourceKey.isNotBlank() && !SduiIds.SOURCE_KEY.matches(spec.sourceKey)) {
            problems.add("sourceKey '${spec.sourceKey}' does not match SOURCE_KEY")
        }
        if (problems.isNotEmpty()) {
            ctx.error(SduiValidationIssue.BAD_PAGINATION_SPEC, path, problems.joinToString("; "))
        }
    }

    /**
     * Allowlist match: exact entry, or a trailing-star entry matching its bare prefix or any
     * route under it ("playlist*" matches "playlist" and "playlist/42", not "playlistx").
     * An empty allowlist permits no route.
     */
    private fun routeAllowed(
        allowlist: List<String>,
        routeTemplates: List<SduiRouteTemplate>,
        route: String,
    ): Boolean {
        val normalized = route.trim()
        if (normalized.isEmpty() || normalized.contains("..") || normalized.contains('\\')) return false
        if (normalized == "admin" || normalized.startsWith("admin/") || normalized.contains("/admin")) return false
        if (normalized == "debug" || normalized.startsWith("debug/") || normalized.contains("/debug")) return false
        for (index in allowlist.indices) {
            val entry = allowlist[index]
            if (entry == normalized) return true
            if (entry.endsWith(STAR_SUFFIX)) {
                val prefix = entry.removeSuffix(STAR_SUFFIX)
                if (normalized == prefix || normalized.startsWith("$prefix/")) return true
            }
        }
        for (index in routeTemplates.indices) {
            if (matchesRouteTemplate(routeTemplates[index], normalized)) return true
        }
        return false
    }

    private fun matchesRouteTemplate(template: SduiRouteTemplate, route: String): Boolean {
        val patternSegments = template.pattern.split('/')
        val routeSegments = route.split('/')
        if (patternSegments.size != routeSegments.size) return false
        val paramRegex = Regex(template.paramPattern)
        for (i in patternSegments.indices) {
            val pat = patternSegments[i]
            val seg = routeSegments[i]
            if (pat.startsWith('{') && pat.endsWith('}') && pat.length > 2) {
                if (!paramRegex.matches(seg)) return false
            } else if (pat != seg) {
                return false
            }
        }
        return true
    }

    internal fun isStrictHttpsUrl(url: String): Boolean {
        if (!url.startsWith(HTTPS_PREFIX)) return false
        if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
        val afterScheme = url.removePrefix(HTTPS_PREFIX)
        val slashIdx = afterScheme.indexOf('/')
        val authority = if (slashIdx == -1) afterScheme else afterScheme.substring(0, slashIdx)
        if (authority.isEmpty() || authority.contains('@')) return false
        val host = authority.substringBefore(':').trim()
        if (host.isEmpty() || host == "." || host == "..") return false
        if (slashIdx != -1) {
            val path = afterScheme.substring(slashIdx)
            if (path.split('/').any { it == ".." }) return false
        }
        return true
    }

    /**
     * Provenance of one section in a post-patch document; used by [mapToPatchPaths] to remap
     * post-state section paths back to the patch op that introduced the content.
     */
    private sealed interface SectionOrigin {
        data class Base(val index: Int) : SectionOrigin
        data class Inserted(val patchIndex: Int, val sectionIndex: Int) : SectionOrigin
        data class Replaced(val patchIndex: Int) : SectionOrigin
    }

    /**
     * [applyPatches] with per-section provenance: applies every op to a copy of [base]'s
     * section list (UpdateState performs no structural change) and returns the new document
     * plus the [SectionOrigin] aligned with its section indices.
     */
    private fun applyWithOrigins(
        base: SduiScreenDocument,
        patchDocument: SduiPatchDocument,
    ): Pair<SduiScreenDocument, List<SectionOrigin>> {
        val sections = ArrayList<SduiSection>(base.sections)
        val origins = ArrayList<SectionOrigin>(base.sections.size)
        for (index in base.sections.indices) origins.add(SectionOrigin.Base(index))
        for (patchIndex in patchDocument.patches.indices) {
            when (val op = patchDocument.patches[patchIndex]) {
                is SduiPatch.InsertAfter -> {
                    val anchorIndex = if (op.afterSectionId.isEmpty()) {
                        -1
                    } else {
                        indexOfSectionId(sections, op.afterSectionId)
                    }
                    val insertAt = if (anchorIndex < 0) sections.size else anchorIndex + 1
                    for (sectionIndex in op.sections.indices) {
                        sections.add(insertAt + sectionIndex, op.sections[sectionIndex])
                        origins.add(insertAt + sectionIndex, SectionOrigin.Inserted(patchIndex, sectionIndex))
                    }
                }

                is SduiPatch.ReplaceSection -> {
                    val index = indexOfSectionId(sections, op.sectionId)
                    if (index >= 0) {
                        sections[index] = op.section
                        origins[index] = SectionOrigin.Replaced(patchIndex)
                    }
                }

                is SduiPatch.RemoveSection -> {
                    val index = indexOfSectionId(sections, op.sectionId)
                    if (index >= 0) {
                        sections.removeAt(index)
                        origins.removeAt(index)
                    }
                }

                is SduiPatch.UpdateState -> Unit // store-routed: no structural change

                is SduiPatch.AppendSectionItems -> {
                    val index = indexOfSectionId(sections, op.sectionId)
                    if (index >= 0) {
                        val section = sections[index]
                        sections[index] = section.copy(children = section.children + op.items)
                    }
                }
            }
        }
        return base.copy(sections = sections) to origins
    }

    private fun indexOfSectionId(sections: List<SduiSection>, sectionId: String): Int {
        for (index in sections.indices) {
            if (sections[index].sectionId == sectionId) return index
        }
        return -1
    }

    /** Remaps every "sections[k]..." path of a post-state error to its patch-op path. */
    private fun mapToPatchPaths(
        errors: List<SduiValidationError>,
        origins: List<SectionOrigin>,
    ): List<SduiValidationError> {
        val mapped = ArrayList<SduiValidationError>(errors.size)
        for (index in errors.indices) {
            mapped.add(mapOneToPatchPath(errors[index], origins))
        }
        return mapped
    }

    private fun mapOneToPatchPath(error: SduiValidationError, origins: List<SectionOrigin>): SduiValidationError {
        val path = error.path
        if (!path.startsWith(SECTION_PATH_PREFIX)) return error
        val indexStart = SECTION_PATH_PREFIX.length
        val indexEnd = path.indexOf(']', indexStart)
        if (indexEnd < 0) return error
        val index = path.substring(indexStart, indexEnd).toIntOrNull() ?: return error
        if (index < 0 || index >= origins.size) return error
        val originPath = when (val origin = origins[index]) {
            is SectionOrigin.Base -> "sections[${origin.index}]"
            is SectionOrigin.Inserted -> "patches[${origin.patchIndex}].sections[${origin.sectionIndex}]"
            is SectionOrigin.Replaced -> "patches[${origin.patchIndex}].section"
        }
        return error.copy(path = originPath + path.substring(indexEnd + 1))
    }

    /**
     * Mutable walk state of one validation pass: accumulated [errors], the declared-ref set,
     * shell policies, document-wide node-id bookkeeping and the running node total.
     */
    private class ValidationContext(
        val declaredRefs: Set<String>,
        val declaredTriggerIds: Set<String>,
        val httpsOnly: Boolean,
        val deepLinkAllowlist: List<String>,
        val routeTemplates: List<SduiRouteTemplate>,
    ) {
        val errors = mutableListOf<SduiValidationError>()
        val seenNodeIds = HashMap<String, String>()
        var totalNodes: Int = 0

        fun error(issue: SduiValidationIssue, path: String, message: String) {
            errors.add(SduiValidationError(issue, path, message))
        }
    }

    private companion object {
        const val HTTPS_PREFIX: String = "https://"
        const val ITEM_PREFIX: String = "item."
        const val EXPERIMENT_PREFIX: String = "exp."
        const val SYS_PREFIX: String = "sys."
        const val PARAM_PREFIX: String = "param."
        const val SECTION_PATH_PREFIX: String = "sections["
        const val STAR_SUFFIX: String = "*"
        const val MIN_PAGE_SIZE: Int = 1
        const val MAX_PAGE_SIZE: Int = 100
        const val MIN_MAX_PAGES: Int = 1
        const val MAX_MAX_PAGES: Int = 50
        const val MIN_PREFETCH_DISTANCE: Int = 0
        const val MAX_PREFETCH_DISTANCE: Int = 50
    }
}
