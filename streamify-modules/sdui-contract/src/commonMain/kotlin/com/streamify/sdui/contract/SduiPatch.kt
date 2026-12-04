/**
 * The section-level patch vocabulary and its transport document: incremental screen updates
 * addressed by section id, applied by the patch engine in sdui-core.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * One atomic screen mutation. Patches operate on the FLAT section list of a
 * [SduiScreenDocument] — every variant addresses sections by [SduiSection.sectionId], never by
 * tree position, so patches survive unrelated section churn. A document carries at most
 * [SduiLimits.MAX_SECTIONS_PER_PATCH] inserted sections per [SduiPatchDocument].
 */
@Serializable
sealed interface SduiPatch {
    /**
     * Inserts [sections] immediately after the section with id [afterSectionId].
     */
    @Serializable
    @SerialName("insert_after")
    data class InsertAfter(
        val afterSectionId: String,
        val sections: List<SduiSection> = emptyList(),
    ) : SduiPatch

    /**
     * Atomically swaps the section with id [sectionId] for [section] (ids must match).
     */
    @Serializable
    @SerialName("replace_section")
    data class ReplaceSection(
        val sectionId: String,
        val section: SduiSection,
    ) : SduiPatch

    /**
     * Removes the section with id [sectionId]; a no-op if the section is already gone.
     */
    @Serializable
    @SerialName("remove_section")
    data class RemoveSection(val sectionId: String) : SduiPatch

    /**
     * Merges raw state values into the store.
     *
     * @property updates state ref to raw JSON value; coerced into the bound slot's type by the
     * runtime state store.
     */
    @Serializable
    @SerialName("update_state")
    data class UpdateState(
        val updates: Map<String, JsonElement> = emptyMap(),
    ) : SduiPatch

    /**
     * Appends [items] to the children of the section with id [sectionId] (pagination appends,
     * "load more" content).
     */
    @Serializable
    @SerialName("append_section_items")
    data class AppendSectionItems(
        val sectionId: String,
        val items: List<SduiNode> = emptyList(),
    ) : SduiPatch
}

/**
 * Transport document for a batch of patches. Applied by the patch engine only against the
 * stored revision [baseRevision] of [screenId] — a mismatch means the client's base is stale
 * and the document is refetched instead of applied.
 */
@Serializable
data class SduiPatchDocument(
    val screenId: String,
    val baseRevision: Int,
    val patches: List<SduiPatch> = emptyList(),
    val schemaVersion: Int = 1,
)
