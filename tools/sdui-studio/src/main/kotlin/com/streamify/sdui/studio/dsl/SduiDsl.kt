/**
 * The type-safe authoring DSL for SDUI screen documents: `sduiScreen("home") { ... }`.
 *
 * The DSL mirrors the wire contract one-to-one — every builder appends exactly the contract
 * object of the same name, with the contract's own default values as the builder defaults, so
 * a DSL-built document equals its hand-built counterpart field for field.
 *
 * Compiler rules enforced at build() time (see [SduiDslException]): screen/section/node/slot/
 * source ids must match their [SduiIds] grammars, section ids are unique across sections AND
 * the overlay, node meta ids are unique across the whole document, localDataBoundList
 * itemTemplates are non-empty, experiments declare at least one variant, and table entries are
 * LocalizedMap or Literal values.
 *
 * Document-level scope discipline is enforced by type: [SduiScreenBuilder] alone carries
 * section/table/experiment/state/trigger/overlay declarations; container blocks
 * ([SduiNodeContainerBuilder]) expose only node builders, so sections can never nest.
 */
package com.streamify.sdui.studio.dsl

import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiA11ySpec
import com.streamify.sdui.contract.SduiBinaryOp
import com.streamify.sdui.contract.SduiChromeSpec
import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiEnqueuePosition
import com.streamify.sdui.contract.SduiEntryMode
import com.streamify.sdui.contract.SduiExperimentSpec
import com.streamify.sdui.contract.SduiExperimentVariant
import com.streamify.sdui.contract.SduiIds
import com.streamify.sdui.contract.SduiLiveRegion
import com.streamify.sdui.contract.SduiMotionTier
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiNodeMeta
import com.streamify.sdui.contract.SduiOverlayDetent
import com.streamify.sdui.contract.SduiOverlayPresentation
import com.streamify.sdui.contract.SduiOverlaySpec
import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.contract.SduiPlayMode
import com.streamify.sdui.contract.SduiPluralForms
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiSemanticRole
import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.SduiTriggerSpec
import com.streamify.sdui.contract.SduiUnaryOp
import com.streamify.sdui.contract.SduiExpr
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Thrown when a DSL script violates a compiler rule; [message] names the rule and the exact
 * path where the violation was detected.
 */
class SduiDslException(message: String) : IllegalStateException(message)

/**
 * Builds a complete screen document. The block runs against [SduiScreenBuilder]; the returned
 * document has already passed the DSL compiler checks (id grammars, uniqueness, structure) —
 * anything the DSL produces is structurally sound, though full validation (shell policy, state
 * declarations, limits) still belongs to sdui-core's [com.streamify.sdui.core.validate.SduiValidator].
 */
fun sduiScreen(
    screenId: String,
    schemaVersion: Int = 1,
    revision: Int = 1,
    block: SduiScreenBuilder.() -> Unit,
): SduiScreenDocument {
    val builder = SduiScreenBuilder(screenId, schemaVersion, revision)
    builder.block()
    return builder.build()
}

// =================================================================================================
// document scope
// =================================================================================================

/** Authoring scope of one screen: document wiring plus the flat, ordered section list. */
class SduiScreenBuilder internal constructor(
    private val screenId: String,
    private val schemaVersion: Int,
    private val revision: Int,
) {
    private var titleValue: SduiText? = null
    private var entryModeValue: SduiEntryMode = SduiEntryMode.PUSH
    private var chromeSpec: SduiChromeSpec = SduiChromeSpec()
    private var overlaySpec: SduiOverlaySpec? = null
    private val stateBindings = ArrayList<SduiStateBinding>()
    private val experimentSpecs = ArrayList<SduiExperimentSpec>()
    private val triggerSpecs = ArrayList<SduiTriggerSpec>()
    private val tableSpecs = LinkedHashMap<String, Map<String, SduiText>>()
    private val sections = ArrayList<SduiSection>()

    /** Document title shown by the host chrome. */
    fun title(text: SduiText) {
        titleValue = text
    }

    /** How this screen enters the navigation stack. */
    fun entryMode(mode: SduiEntryMode) {
        entryModeValue = mode
    }

    /** Host chrome (app bar, background, motion tier) around the server-driven content. */
    fun chrome(block: SduiChromeBuilder.() -> Unit) {
        chromeSpec = SduiChromeBuilder().apply(block).build()
    }

    /**
     * Declares the screen's overlay (bottom sheet or dialog) carrying one section. The overlay
     * section is a full section: its id is checked against SECTION_ID and shares the section
     * id namespace with top-level sections, so `section("upsell")` plus `overlay("upsell")`
     * is a compile-time (build-time) error. May be declared at most once.
     */
    fun overlay(
        sectionId: String = DEFAULT_OVERLAY_SECTION_ID,
        presentation: SduiOverlayPresentation = SduiOverlayPresentation.BOTTOM_SHEET,
        initialDetent: SduiOverlayDetent = SduiOverlayDetent.HALF,
        dismissible: Boolean = true,
        block: SduiSectionBuilder.() -> Unit,
    ) {
        if (overlaySpec != null) {
            throw SduiDslException("overlay may be declared at most once per screen")
        }
        overlaySpec = SduiOverlaySpec(
            presentation = presentation,
            initialDetent = initialDetent,
            dismissible = dismissible,
            section = SduiSectionBuilder(sectionId).apply(block).build(),
        )
    }

    /** Declares one state slot; [initial] seeds the store until the first write. */
    fun state(ref: String, scope: SduiStateScope = SduiStateScope.EPHEMERAL_SCREEN, initial: JsonElement? = null) {
        stateBindings += SduiStateBinding(ref = ref, scope = scope, initial = initial)
    }

    /** Declares one experiment; must declare at least one variant (build-time rule). */
    fun experiment(name: String, salt: String? = null, block: SduiExperimentBuilder.() -> Unit) {
        experimentSpecs += SduiExperimentBuilder().apply(block).build(name, salt)
    }

    /** Declares one event-conditioned trigger, referenced from sections via [SduiSectionBuilder.triggerId]. */
    fun trigger(triggerId: String, event: String, block: SduiTriggerBuilder.() -> Unit) {
        triggerSpecs += SduiTriggerBuilder().apply(block).build(triggerId, event)
    }

    /** Declares one string table; entries must be LocalizedMap or Literal values (build-time rule). */
    fun table(tableId: String, block: SduiTableBuilder.() -> Unit) {
        if (tableSpecs.containsKey(tableId)) {
            throw SduiDslException("duplicate table id '$tableId'")
        }
        tableSpecs[tableId] = SduiTableBuilder(tableId).apply(block).build()
    }

    /** Appends one flat section; sections never nest — nesting happens through container nodes. */
    fun section(sectionId: String, block: SduiSectionBuilder.() -> Unit) {
        sections += SduiSectionBuilder(sectionId).apply(block).build()
    }

    /** Assembles the document and runs every DSL compiler rule against it. */
    internal fun build(): SduiScreenDocument {
        val document = SduiScreenDocument(
            schemaVersion = schemaVersion,
            screenId = screenId,
            revision = revision,
            title = titleValue,
            entryMode = entryModeValue,
            chrome = chromeSpec,
            overlay = overlaySpec,
            state = stateBindings.toList(),
            experiments = experimentSpecs.toList(),
            triggers = triggerSpecs.toList(),
            tables = tableSpecs.mapValues { entry -> LinkedHashMap(entry.value) },
            sections = sections.toList(),
        )
        checkDocument(document)
        return document
    }

    private companion object {
        const val DEFAULT_OVERLAY_SECTION_ID: String = "overlay"
    }
}

// =================================================================================================
// document-scoped sub-builders
// =================================================================================================

/** Authoring scope of the host chrome. */
class SduiChromeBuilder internal constructor() {
    private var titleValue: SduiText? = null
    private var topBarHiddenValue = false
    private var backgroundColorValue: ColorToken? = null
    private var immersiveValue = false
    private var motionTierValue: SduiMotionTier = SduiMotionTier.STANDARD

    /** Chrome title; usually an app-native [SduiText.ResKey]. */
    fun title(text: SduiText) {
        titleValue = text
    }

    /** Hides the top app bar. */
    fun topBarHidden() {
        topBarHiddenValue = true
    }

    /** Draws content under system bars. */
    fun immersive() {
        immersiveValue = true
    }

    /** Background color token. */
    fun backgroundColor(color: ColorToken) {
        backgroundColorValue = color
    }

    /** Motion budget tier. */
    fun motionTier(tier: SduiMotionTier) {
        motionTierValue = tier
    }

    internal fun build(): SduiChromeSpec = SduiChromeSpec(
        topBarHidden = topBarHiddenValue,
        title = titleValue,
        backgroundColor = backgroundColorValue,
        immersive = immersiveValue,
        motionTier = motionTierValue,
    )
}

/** Authoring scope of one experiment's weighted arms. */
class SduiExperimentBuilder internal constructor() {
    private val variants = ArrayList<SduiExperimentVariant>()

    /** Adds one arm with a relative [weight] (default 1). */
    fun variant(name: String, weight: Int = 1) {
        variants += SduiExperimentVariant(name = name, weight = weight)
    }

    internal fun build(name: String, salt: String?): SduiExperimentSpec =
        SduiExperimentSpec(name = name, variants = variants.toList(), salt = salt)
}

/** Authoring scope of one trigger's conditions and rate limits. */
class SduiTriggerBuilder internal constructor() {
    private var conditionsValue: SduiPredicate? = null
    private var cooldownMsValue: Long = 0L
    private var maxPerDayValue: Int = 0
    private var minSessionGapMsValue: Long = 0L

    /** Predicate that must hold for the trigger to fire. */
    fun conditions(predicate: SduiPredicate) {
        conditionsValue = predicate
    }

    /** Minimum gap between two firings; 0 = no cooldown. */
    fun cooldownMs(ms: Long) {
        cooldownMsValue = ms
    }

    /** Per-calendar-day cap; 0 = uncapped. */
    fun maxPerDay(n: Int) {
        maxPerDayValue = n
    }

    /** Minimum gap since the previous session's last firing; 0 = none. */
    fun minSessionGapMs(ms: Long) {
        minSessionGapMsValue = ms
    }

    internal fun build(triggerId: String, event: String): SduiTriggerSpec =
        SduiTriggerSpec(
            triggerId = triggerId,
            event = event,
            conditions = conditionsValue,
            cooldownMs = cooldownMsValue,
            maxPerDay = maxPerDayValue,
            minSessionGapMs = minSessionGapMsValue,
        )
}

/** Authoring scope of one string table; entries are LocalizedMap or Literal templates only. */
class SduiTableBuilder internal constructor(private val tableId: String) {
    private val entries = LinkedHashMap<String, SduiText>()

    /** Adds one table entry; throws [SduiDslException] for non-Localizable template values. */
    fun entry(key: String, value: SduiText) {
        if (value !is SduiText.LocalizedMap && value !is SduiText.Literal) {
            throw SduiDslException(
                "table '$tableId' entry '$key' must be a LocalizedMap or Literal value (got '${textKind(value)}')",
            )
        }
        entries[key] = value
    }

    internal fun build(): Map<String, SduiText> = LinkedHashMap(entries)
}

/** Authoring scope of accessibility semantics, shared by sections, nodes and meta. */
class SduiA11yBuilder internal constructor() {
    private var roleValue: SduiSemanticRole? = null
    private var contentDescriptionValue: SduiText? = null
    private var stateDescriptionValue: SduiText? = null
    private var headingValue = false
    private var liveRegionValue: SduiLiveRegion? = null
    private var mergeDescendantsValue = false

    /** Semantic role exposed to platform accessibility services. */
    fun role(r: SduiSemanticRole) {
        roleValue = r
    }

    /** Localized description for accessibility services. */
    fun contentDescription(text: SduiText) {
        contentDescriptionValue = text
    }

    /** Localized state description (e.g. "selected"). */
    fun stateDescription(text: SduiText) {
        stateDescriptionValue = text
    }

    /** Marks the node as a navigation heading. */
    fun heading() {
        headingValue = true
    }

    /** Announcement urgency for runtime content changes. */
    fun liveRegion(r: SduiLiveRegion) {
        liveRegionValue = r
    }

    /** Merges descendants into one accessibility node. */
    fun mergeDescendants() {
        mergeDescendantsValue = true
    }

    internal fun build(): SduiA11ySpec = SduiA11ySpec(
        role = roleValue,
        contentDescription = contentDescriptionValue,
        stateDescription = stateDescriptionValue,
        heading = headingValue,
        liveRegion = liveRegionValue,
        mergeDescendants = mergeDescendantsValue,
    )
}

/** Authoring scope of one node's [SduiNodeMeta]. */
class SduiMetaBuilder internal constructor() {
    private var idValue: String? = null
    private var a11ySpec: SduiA11ySpec? = null
    private var visibleWhenValue: SduiPredicate? = null
    private var testTagValue: String? = null

    /** Node id matching [SduiIds.NODE_ID]; must be unique across the whole document. */
    fun id(v: String) {
        idValue = v
    }

    /** Stable tag for UI tests. */
    fun testTag(v: String) {
        testTagValue = v
    }

    /** Predicate gating render visibility; null = always visible. */
    fun visibleWhen(p: SduiPredicate) {
        visibleWhenValue = p
    }

    /** Per-node accessibility semantics. */
    fun a11y(block: SduiA11yBuilder.() -> Unit) {
        a11ySpec = SduiA11yBuilder().apply(block).build()
    }

    internal fun build(): SduiNodeMeta =
        SduiNodeMeta(id = idValue, a11y = a11ySpec, visibleWhen = visibleWhenValue, testTag = testTagValue)
}

// =================================================================================================
// section scope
// =================================================================================================

/**
 * Authoring scope of one section: section-level wiring plus every node builder inherited from
 * [SduiNodeContainerBuilder]. Used by both top-level sections and the overlay section.
 */
class SduiSectionBuilder internal constructor(
    internal val sectionId: String,
) : SduiNodeContainerBuilder() {
    private var titleValue: SduiText? = null
    private var stickyHeaderValue = false
    private var stickyFooterValue = false
    private var paginationValue: SduiPaginationSpec? = null
    private var triggerIdValue: String? = null
    private var a11ySpec: SduiA11ySpec? = null

    /** Optional section heading rendered by the shell list. */
    fun title(text: SduiText) {
        titleValue = text
    }

    /** Pins the section's first row while the section is visible. */
    fun stickyHeader() {
        stickyHeaderValue = true
    }

    /** Pins the section's last row while the section is visible. */
    fun stickyFooter() {
        stickyFooterValue = true
    }

    /** Pagination wiring for this section's data source (numeric ranges are validator rules). */
    fun pagination(
        sourceKey: String = "",
        pageSize: Int = 20,
        maxPages: Int = 10,
        initialPageCount: Int = 1,
        prefetchDistance: Int = 4,
    ) {
        paginationValue = SduiPaginationSpec(
            sourceKey = sourceKey,
            pageSize = pageSize,
            maxPages = maxPages,
            initialPageCount = initialPageCount,
            prefetchDistance = prefetchDistance,
        )
    }

    /** Wires a document-level trigger (declared via [SduiScreenBuilder.trigger]) to this section. */
    fun triggerId(id: String) {
        triggerIdValue = id
    }

    /** Section-level accessibility semantics. */
    fun a11y(block: SduiA11yBuilder.() -> Unit) {
        a11ySpec = SduiA11yBuilder().apply(block).build()
    }

    internal fun build(): SduiSection = SduiSection(
        sectionId = sectionId,
        title = titleValue,
        stickyHeader = stickyHeaderValue,
        stickyFooter = stickyFooterValue,
        pagination = paginationValue,
        triggerId = triggerIdValue,
        a11y = a11ySpec,
        children = children.toList(),
    )
}

// =================================================================================================
// build-time compiler checks
// =================================================================================================

/**
 * Runs every DSL compiler rule over the assembled [document]; throws [SduiDslException] with
 * the rule and validator-shaped path of the first violation. Id grammars mirror [SduiIds];
 * uniqueness is enforced across the whole document (sections + overlay, all node subtrees).
 */
private fun checkDocument(document: SduiScreenDocument) {
    if (!SduiIds.SCREEN_ID.matches(document.screenId)) {
        throw SduiDslException("screen id '${document.screenId}' does not match SCREEN_ID")
    }
    val seenTriggerIds = HashSet<String>(document.triggers.size)
    for (trigger in document.triggers) {
        if (!SduiIds.SECTION_ID.matches(trigger.triggerId)) {
            throw SduiDslException("trigger id '${trigger.triggerId}' does not match SECTION_ID")
        }
        if (!seenTriggerIds.add(trigger.triggerId)) {
            throw SduiDslException("duplicate trigger id '${trigger.triggerId}'")
        }
        if (trigger.event.isBlank()) {
            throw SduiDslException("trigger '${trigger.triggerId}' event must not be blank")
        }
        if (trigger.cooldownMs < 0L || trigger.minSessionGapMs < 0L || trigger.maxPerDay < 0) {
            throw SduiDslException("trigger '${trigger.triggerId}' timing/cap values must be non-negative")
        }
    }
    val seenStateRefs = HashSet<String>(document.state.size)
    for (binding in document.state) {
        if (!SduiIds.STATE_REF.matches(binding.ref)) {
            throw SduiDslException("state ref '${binding.ref}' does not match STATE_REF")
        }
        if (!seenStateRefs.add(binding.ref)) {
            throw SduiDslException("duplicate state ref '${binding.ref}'")
        }
    }
    val seenExperimentNames = HashSet<String>(document.experiments.size)
    for (experiment in document.experiments) {
        if (experiment.name.isBlank() || !SduiIds.STATE_REF.matches("exp.${experiment.name}")) {
            throw SduiDslException("experiment name '${experiment.name}' is invalid for exp.<name> state ref")
        }
        if (!seenExperimentNames.add(experiment.name)) {
            throw SduiDslException("duplicate experiment name '${experiment.name}'")
        }
        if (experiment.variants.isEmpty()) {
            throw SduiDslException("experiment '${experiment.name}' must declare at least one variant")
        }
        val names = HashSet<String>(experiment.variants.size)
        for (variant in experiment.variants) {
            if (variant.name.isBlank()) {
                throw SduiDslException("experiment '${experiment.name}' declares a blank variant name")
            }
            if (variant.weight < 0) {
                throw SduiDslException(
                    "experiment '${experiment.name}' variant '${variant.name}' has negative weight ${variant.weight}",
                )
            }
            if (!names.add(variant.name)) {
                throw SduiDslException(
                    "experiment '${experiment.name}' declares variant '${variant.name}' more than once",
                )
            }
        }
    }
    for (tableId in document.tables.keys) {
        if (!SduiIds.SCREEN_ID.matches(tableId)) {
            throw SduiDslException("table id '$tableId' does not match SCREEN_ID")
        }
        for ((key, value) in document.tables.getValue(tableId)) {
            if (value !is SduiText.LocalizedMap && value !is SduiText.Literal) {
                throw SduiDslException(
                    "table '$tableId' entry '$key' must be a LocalizedMap or Literal value (got '${textKind(value)}')",
                )
            }
        }
    }

    val sectionIds = HashSet<String>()
    for (index in document.sections.indices) {
        val section = document.sections[index]
        checkSectionId(section.sectionId, "sections[$index]", sectionIds)
        section.pagination?.let { checkPaginationSpec(it, "sections[$index].pagination") }
    }
    document.overlay?.section?.let { overlaySection ->
        checkSectionId(overlaySection.sectionId, "overlay.section", sectionIds)
        overlaySection.pagination?.let { checkPaginationSpec(it, "overlay.section.pagination") }
    }

    val nodeIds = HashMap<String, String>()
    SduiNodeWalk.walkDocument(document) { node, path -> checkNode(node, path, nodeIds) }
}

/** SECTION_ID grammar plus document-wide uniqueness across sections and the overlay section. */
private fun checkSectionId(sectionId: String, path: String, seen: HashSet<String>) {
    if (!SduiIds.SECTION_ID.matches(sectionId)) {
        throw SduiDslException("section id '$sectionId' at '$path' does not match SECTION_ID")
    }
    if (!seen.add(sectionId)) {
        throw SduiDslException("duplicate section id '$sectionId' at '$path'")
    }
}

/** Non-blank pagination sourceKeys must match SOURCE_KEY (blank derives from the owner). */
private fun checkPaginationSpec(spec: SduiPaginationSpec, path: String) {
    if (spec.sourceKey.isNotBlank() && !SduiIds.SOURCE_KEY.matches(spec.sourceKey)) {
        throw SduiDslException("pagination sourceKey '${spec.sourceKey}' at '$path' does not match SOURCE_KEY")
    }
}

/** Node-level rules: NODE_ID grammar/uniqueness, SLOT_KEY, SOURCE_KEY and itemTemplate shape. */
private fun checkNode(node: SduiNode, path: String, nodeIds: HashMap<String, String>) {
    val id = node.meta.id
    if (id != null) {
        if (!SduiIds.NODE_ID.matches(id)) {
            throw SduiDslException("node id '$id' at '$path' does not match NODE_ID")
        }
        val firstPath = nodeIds[id]
        if (firstPath != null) {
            throw SduiDslException("duplicate node id '$id' at '$path' (first declared at '$firstPath')")
        }
        nodeIds[id] = path
    }
    when (node) {
        is LocalSlot -> if (!SduiIds.SLOT_KEY.matches(node.slotKey)) {
            throw SduiDslException("slot key '${node.slotKey}' at '$path' does not match SLOT_KEY")
        }

        is LocalDataBoundList -> {
            if (!SduiIds.SOURCE_KEY.matches(node.sourceKey)) {
                throw SduiDslException("source key '${node.sourceKey}' at '$path' does not match SOURCE_KEY")
            }
            if (node.itemTemplate.isEmpty()) {
                throw SduiDslException(
                    "localDataBoundList '${node.sourceKey}' at '$path' must declare a non-empty itemTemplate",
                )
            }
            node.pagination?.let { checkPaginationSpec(it, "$path.pagination") }
        }

        else -> Unit
    }
}

/** Wire discriminator of one [SduiText] variant, for precise error messages. */
private fun textKind(text: SduiText): String = when (text) {
    is SduiText.ResKey -> "res"
    is SduiText.LocalizedMap -> "map"
    is SduiText.TableRef -> "table"
    is SduiText.Plural -> "plural"
    is SduiText.Literal -> "literal"
}

// =================================================================================================
// text factories
// =================================================================================================

/** Non-localizable literal text. */
fun lit(s: String): SduiText.Literal = SduiText.Literal(s)

/** Native string-table key with positional formatter [args]. */
fun res(key: String, vararg args: SduiExpr): SduiText.ResKey = SduiText.ResKey(key = key, args = args.toList())

/** Inline BCP-47 tag to template map. */
fun localized(vararg pairs: Pair<String, String>): SduiText.LocalizedMap =
    SduiText.LocalizedMap(linkedMapOf(*pairs))

/** Document string-table lookup ([tableId]/[key]) with positional formatter [args]. */
fun tableText(tableId: String, key: String, vararg args: SduiExpr): SduiText.TableRef =
    SduiText.TableRef(tableId = tableId, key = key, args = args.toList())

/** CLDR plural selection driven by the numeric [countRef]; "other" is the mandatory fallback. */
fun plural(
    countRef: String,
    argName: String = "count",
    zero: String? = null,
    one: String? = null,
    two: String? = null,
    few: String? = null,
    many: String? = null,
    other: String,
): SduiText.Plural = SduiText.Plural(
    countRef = countRef,
    forms = SduiPluralForms(zero = zero, one = one, two = two, few = few, many = many, other = other),
    argName = argName,
)

// =================================================================================================
// expression factories + operator sugar
// =================================================================================================

/** State store lookup at a dotted [path]. */
fun ref(path: String): SduiExpr.StateRef = SduiExpr.StateRef(path)

/** Boolean literal. */
fun bool(b: Boolean): SduiExpr.BoolLit = SduiExpr.BoolLit(b)

/** 64-bit integer literal. */
fun int(v: Long): SduiExpr.IntLit = SduiExpr.IntLit(v)

/** Double-precision floating point literal. */
fun dbl(v: Double): SduiExpr.DoubleLit = SduiExpr.DoubleLit(v)

/** String literal. */
fun str(s: String): SduiExpr.StringLit = SduiExpr.StringLit(s)

/** The null literal. */
fun nullLit(): SduiExpr = SduiExpr.NullLit

/** Heterogeneous list literal. */
fun listLit(vararg items: SduiExpr): SduiExpr.ListLit = SduiExpr.ListLit(items.toList())

/** Unary application ([op] NOT or NEG). */
fun unary(op: SduiUnaryOp, operand: SduiExpr): SduiExpr.Unary = SduiExpr.Unary(op = op, operand = operand)

/** Binary application of any [op]. */
fun binary(op: SduiBinaryOp, left: SduiExpr, right: SduiExpr): SduiExpr.Binary =
    SduiExpr.Binary(op = op, left = left, right = right)

/** Numeric/string ADD (concat is ADD); the `+` operator sugar. */
operator fun SduiExpr.plus(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.ADD, this, other)

/** SUB; the `-` operator sugar. */
operator fun SduiExpr.minus(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.SUB, this, other)

/** MUL; the `*` operator sugar. */
operator fun SduiExpr.times(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.MUL, this, other)

/** DIV; the `/` operator sugar. */
operator fun SduiExpr.div(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.DIV, this, other)

/** MOD; the `%` operator sugar. */
operator fun SduiExpr.rem(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.MOD, this, other)

/** Logical AND of two boolean-valued expressions. */
infix fun SduiExpr.and(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.AND, this, other)

/** Logical OR of two boolean-valued expressions. */
infix fun SduiExpr.or(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.OR, this, other)

/** First non-null operand (right when left is null). */
infix fun SduiExpr.coalesce(other: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.COALESCE, this, other)

/** Predicate negation. */
fun not(p: SduiPredicate): SduiPredicate.Not = SduiPredicate.Not(p)

/** Boolean NOT of an expression. */
fun not(e: SduiExpr): SduiExpr.Unary = SduiExpr.Unary(SduiUnaryOp.NOT, e)

/** Numeric MIN of two expressions. */
fun min(a: SduiExpr, b: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.MIN, a, b)

/** Numeric MAX of two expressions. */
fun max(a: SduiExpr, b: SduiExpr): SduiExpr.Binary = SduiExpr.Binary(SduiBinaryOp.MAX, a, b)

// =================================================================================================
// predicate factories
// =================================================================================================

/** Conjunction; vacuously true when empty. */
fun allOf(vararg p: SduiPredicate): SduiPredicate.AllOf = SduiPredicate.AllOf(p.toList())

/** Disjunction; vacuously false when empty. */
fun anyOf(vararg p: SduiPredicate): SduiPredicate.AnyOf = SduiPredicate.AnyOf(p.toList())

/** Equality comparison. */
fun eq(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.EQ, r)

/** Inequality comparison. */
fun ne(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.NE, r)

/** Less-than comparison. */
fun lt(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.LT, r)

/** Less-or-equal comparison. */
fun le(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.LE, r)

/** Greater-than comparison. */
fun gt(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.GT, r)

/** Greater-or-equal comparison. */
fun ge(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.GE, r)

/** [item] ∈ [list] (the list operand must evaluate to a list). */
fun inList(item: SduiExpr, list: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(item, SduiCompareOp.IN, list)

/** [item] ∉ [list]. */
fun notIn(item: SduiExpr, list: SduiExpr): SduiPredicate.Compare =
    SduiPredicate.Compare(item, SduiCompareOp.NOT_IN, list)

/** String prefix test on [l]. */
fun startsWith(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.STARTS_WITH, r)

/** String suffix test on [l]. */
fun endsWith(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.ENDS_WITH, r)

/** String containment test on [l]. */
fun contains(l: SduiExpr, r: SduiExpr): SduiPredicate.Compare = SduiPredicate.Compare(l, SduiCompareOp.CONTAINS, r)

// =================================================================================================
// action factories
// =================================================================================================

/** In-app navigation to [route] (allowlisted by the shell, a validator rule). */
fun navigate(route: String, entryMode: SduiEntryMode? = null): SduiAction.Navigate =
    SduiAction.Navigate(route = route, entryMode = entryMode)

/** Opens [url]; https-only targets are enforced by the validator under an httpsOnly shell. */
fun openUrl(url: String, external: Boolean = true): SduiAction.OpenUrl =
    SduiAction.OpenUrl(url = url, external = external)

/** Emits a named event with free-form JSON [payload] to the host app. */
fun emitEvent(name: String, payload: JsonObject? = null): SduiAction.Emit =
    SduiAction.Emit(name = name, payload = payload)

/** Writes [value] into the state store at [ref]. */
fun setState(ref: String, value: SduiExpr): SduiAction.SetState = SduiAction.SetState(ref = ref, value = value)

/** Copies localized [text] to the system clipboard. */
fun copyText(text: SduiText): SduiAction.CopyToClipboard = SduiAction.CopyToClipboard(text)

/** App-registered custom action; [params] pass through verbatim to the host handler. */
fun customAction(actionId: String, params: JsonObject? = null): SduiAction.Custom =
    SduiAction.Custom(actionId = actionId, params = params)

/** Starts or queues playback for a single media item. */
fun playMedia(
    mediaId: String,
    listKey: String? = null,
    index: Int? = null,
    mode: SduiPlayMode = SduiPlayMode.REPLACE_QUEUE,
): SduiAction.PlayMedia = SduiAction.PlayMedia(mediaId = mediaId, listKey = listKey, index = index, mode = mode)

/** Starts playback for a collection (album, playlist, artist, mix). */
fun playCollection(
    collectionId: String,
    collectionType: String,
    shuffle: Boolean = false,
): SduiAction.PlayCollection =
    SduiAction.PlayCollection(collectionId = collectionId, collectionType = collectionType, shuffle = shuffle)

/** Enqueues a single media item. */
fun enqueueMedia(
    mediaId: String,
    position: SduiEnqueuePosition = SduiEnqueuePosition.NEXT,
): SduiAction.EnqueueMedia = SduiAction.EnqueueMedia(mediaId = mediaId, position = position)

/** Opens the native media context menu. */
fun openMediaMenu(mediaId: String, listKey: String? = null): SduiAction.OpenMediaMenu =
    SduiAction.OpenMediaMenu(mediaId = mediaId, listKey = listKey)

/** Toggles saved/liked library state for an entity. */
fun toggleLibrarySave(entityId: String, entityType: String): SduiAction.ToggleLibrarySave =
    SduiAction.ToggleLibrarySave(entityId = entityId, entityType = entityType)
