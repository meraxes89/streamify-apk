/**
 * Canonical identifier grammars and wire-format limits for the SDUI contract, shared by
 * sdui-core (validator/runtime), tools/sdui-studio (DSL) and sdui-compose (renderer).
 */
package com.streamify.sdui.contract

/**
 * Identifier grammars enforced by the validator (sdui-core) and mirrored by the authoring DSL
 * (tools/sdui-studio) so both sides reject or accept exactly the same identifiers.
 */
object SduiIds {
    /**
     * Screen ids: lowercase letter followed by lowercase alphanumerics/underscores, 1..64 chars.
     */
    val SCREEN_ID: Regex = Regex("""^[a-z][a-z0-9_]{0,63}$""")

    /**
     * Section ids: same grammar as [SCREEN_ID]; unique within a screen document.
     */
    val SECTION_ID: Regex = Regex("""^[a-z][a-z0-9_]{0,63}$""")

    /**
     * Node ids: same grammar as [SCREEN_ID]; optional, but unique within a section when present.
     */
    val NODE_ID: Regex = Regex("""^[a-z][a-z0-9_]{0,63}$""")

    /**
     * LocalSlot keys: the app-side adapter registry key, same grammar as [SCREEN_ID].
     */
    val SLOT_KEY: Regex = Regex("""^[a-z][a-z0-9_]{0,63}$""")

    /**
     * Local data source keys (e.g. pagination sources), same grammar as [SCREEN_ID].
     */
    val SOURCE_KEY: Regex = Regex("""^[a-z][a-z0-9_]{0,63}$""")

    /**
     * Dotted state reference path, e.g. "filters.genre", "exp.home_hero", "item.title" (1..128 chars).
     * Each segment starts with a letter and continues with alphanumerics/underscores.
     */
    val STATE_REF: Regex = Regex("""^(?=.{1,128}$)[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)*$""")
}

/**
 * Wire-format limits enforced by SduiValidator (sdui-core) and mirrored here so tooling and
 * runtime share one authority instead of re-declaring magic numbers.
 */
object SduiLimits {
    /** Maximum number of sections in a [SduiScreenDocument]. */
    const val MAX_SECTIONS: Int = 60

    /** Maximum depth of a section's node tree (children of children, root = depth 1). */
    const val MAX_TREE_DEPTH: Int = 8

    /** Maximum total node count across all sections of one screen document. */
    const val MAX_TOTAL_NODES: Int = 600

    /** Maximum encoded payload size in bytes (canonical JSON text of the shipped document). */
    const val MAX_PAYLOAD_BYTES: Int = 256 * 1024

    /** Maximum structural depth of an [SduiExpr] or [SduiPredicate] tree. */
    const val MAX_EXPR_DEPTH: Int = 5

    /** Maximum number of sections a single [SduiPatchDocument] may insert. */
    const val MAX_SECTIONS_PER_PATCH: Int = 10

    /** Maximum items per bound page in [LocalDataBoundList]. */
    const val MAX_BOUND_PAGE_ITEMS: Int = 200

    /** Maximum number of active [SduiRuntime] instances kept in coordinator LRU. */
    const val MAX_ACTIVE_RUNTIMES: Int = 3
}
