/**
 * The screen document model: chrome, overlays, state bindings, experiments, triggers, string
 * tables and the flat section list that makes patching addressable by section id.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * How a screen enters the navigation stack.
 */
@Serializable
enum class SduiEntryMode {
    @SerialName("push") PUSH,
    @SerialName("replace") REPLACE,
    @SerialName("modal") MODAL,
}

/**
 * Motion budget for screen choreography. REDUCED is the motionless fallback tier for low-end
 * devices and battery saver; ENHANCED enables 120fps spring choreography where supported.
 */
@Serializable
enum class SduiMotionTier {
    @SerialName("reduced") REDUCED,
    @SerialName("standard") STANDARD,
    @SerialName("enhanced") ENHANCED,
}

/**
 * Host chrome (app bar, status bar, background) around server-driven content.
 */
@Serializable
data class SduiChromeSpec(
    val topBarHidden: Boolean = false,
    val title: SduiText? = null,
    val backgroundColor: ColorToken? = null,
    val immersive: Boolean = false,
    val motionTier: SduiMotionTier = SduiMotionTier.STANDARD,
)

/**
 * Container style for overlay screens.
 */
@Serializable
enum class SduiOverlayPresentation {
    @SerialName("bottom_sheet") BOTTOM_SHEET,
    @SerialName("dialog") DIALOG,
}

/**
 * Detent (snap point) of a bottom-sheet overlay.
 */
@Serializable
enum class SduiOverlayDetent {
    @SerialName("hidden") HIDDEN,
    @SerialName("peek") PEEK,
    @SerialName("half") HALF,
    @SerialName("full") FULL,
}

/**
 * Overlay presentation: renders [section] in a bottom sheet or dialog instead of taking over
 * the screen. Content is a single section (not a full document) by design.
 */
@Serializable
data class SduiOverlaySpec(
    val presentation: SduiOverlayPresentation = SduiOverlayPresentation.BOTTOM_SHEET,
    val initialDetent: SduiOverlayDetent = SduiOverlayDetent.HALF,
    val dismissible: Boolean = true,
    val section: SduiSection? = null,
)

/**
 * Declares one state slot for the screen.
 *
 * @property ref state path matching [SduiIds.STATE_REF].
 * @property scope persistence tier; see [SduiStateScope].
 * @property initial raw JSON seed; null leaves the slot unset until first write.
 */
@Serializable
data class SduiStateBinding(
    val ref: String,
    val scope: SduiStateScope = SduiStateScope.EPHEMERAL_SCREEN,
    val initial: JsonElement? = null,
)

/**
 * One arm of an experiment.
 *
 * @property name variant name.
 * @property weight relative weight, normalized by the experiment bucketer at runtime.
 */
@Serializable
data class SduiExperimentVariant(
    val name: String,
    val weight: Int = 1,
)

/**
 * Server-declared experiment. At runtime the bucketer assigns exactly one variant and
 * materializes it as the state ref "exp.<name>" holding the chosen variant name.
 *
 * @property name experiment name (becomes the "exp.<name>" state ref).
 * @property variants weighted arms; must be non-empty for assignment.
 * @property salt optional bucketing salt; defaults to the experiment name when null.
 */
@Serializable
data class SduiExperimentSpec(
    val name: String,
    val variants: List<SduiExperimentVariant> = emptyList(),
    val salt: String? = null,
)

/**
 * Event-conditioned trigger attached to a section.
 *
 * @property triggerId unique trigger id within the document.
 * @property event app-emitted event name to react to, e.g. "screen_view:home".
 * @property conditions optional predicate all of which must hold for the trigger to fire.
 * @property cooldownMs minimum gap between two firings; 0 = no cooldown.
 * @property maxPerDay per-calendar-day cap; 0 = uncapped.
 * @property minSessionGapMs minimum gap since the previous session's last firing; 0 = none.
 * @property action optional action dispatched when the trigger fires.
 */
@Serializable
data class SduiTriggerSpec(
    val triggerId: String,
    val event: String,
    val conditions: SduiPredicate? = null,
    val cooldownMs: Long = 0L,
    val maxPerDay: Int = 0,
    val minSessionGapMs: Long = 0L,
    val action: SduiAction? = null,
)

/**
 * Wire spec for sourceKey-scoped, generation-guarded pagination. The generation guard (stale
 * page responses from a superseded generation are dropped) is a runtime concern in sdui-core;
 * this type only carries the tunables. Valid ranges enforced by the validator: [pageSize]
 * 1..100, [maxPages] 1..50, [initialPageCount] 1..maxPages, [prefetchDistance] 0..50.
 */
@Serializable
data class SduiPaginationSpec(
    val sourceKey: String = "",
    val pageSize: Int = 20,
    val maxPages: Int = 10,
    val initialPageCount: Int = 1,
    val prefetchDistance: Int = 4,
)

/**
 * One flat slice of a screen: an ordered node tree plus optional sticky headers/footers,
 * pagination and trigger wiring.
 *
 * @property sectionId unique section id matching [SduiIds.SECTION_ID]; the patch address.
 * @property title optional section heading rendered by the shell list.
 * @property stickyHeader pin the section's first row while the section is visible.
 * @property stickyFooter pin the section's last row while the section is visible.
 * @property pagination pagination wiring for this section's data source.
 * @property triggerId id of a [SduiScreenDocument.triggers] entry fired with this section.
 * @property a11y section-level accessibility semantics.
 * @property children node tree, depth-bounded by [SduiLimits.MAX_TREE_DEPTH].
 */
@Serializable
data class SduiSection(
    val sectionId: String,
    val title: SduiText? = null,
    val stickyHeader: Boolean = false,
    val stickyFooter: Boolean = false,
    val pagination: SduiPaginationSpec? = null,
    val triggerId: String? = null,
    val a11y: SduiA11ySpec? = null,
    val children: List<SduiNode> = emptyList(),
)

/**
 * A complete server-driven screen.
 *
 * Flat section model: a screen is a FLAT, ordered list of [sections] — sections never nest,
 * and each section owns a node tree bounded by [SduiLimits.MAX_TREE_DEPTH]. Flatness keeps
 * every [SduiPatch] variant addressable by [SduiSection.sectionId] without tree diffing and
 * lets sections scroll, paginate and recycle independently.
 *
 * Document-scoped wiring:
 * - [state] declares the state store's slots for this screen (seeded from
 *   [SduiStateBinding.initial]).
 * - [experiments] materialize into state refs "exp.<name>" at runtime (bucketer in sdui-core).
 * - [triggers] declare event-conditioned actions keyed by [SduiTriggerSpec.triggerId].
 * - [tables] is tableId to key to template; values must be [SduiText.LocalizedMap] or
 *   [SduiText.Literal] (validator rule) and are referenced via [SduiText.TableRef].
 */
@Serializable
data class SduiScreenDocument(
    val schemaVersion: Int,
    val screenId: String,
    val revision: Int = 1,
    val title: SduiText? = null,
    val entryMode: SduiEntryMode = SduiEntryMode.PUSH,
    val chrome: SduiChromeSpec = SduiChromeSpec(),
    val overlay: SduiOverlaySpec? = null,
    val state: List<SduiStateBinding> = emptyList(),
    val experiments: List<SduiExperimentSpec> = emptyList(),
    val triggers: List<SduiTriggerSpec> = emptyList(),
    val tables: Map<String, Map<String, SduiText>> = emptyMap(),
    val sections: List<SduiSection> = emptyList(),
)
