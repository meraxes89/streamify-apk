/**
 * Accessibility semantics for SDUI nodes: roles, descriptions, live regions and heading flags
 * consumed by the Compose renderer and checked by the validator.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Semantic role exposed to platform accessibility services; drives focus, activation and
 * traversal behavior in the renderer.
 */
@Serializable
enum class SduiSemanticRole {
    @SerialName("button") BUTTON,
    @SerialName("checkbox") CHECKBOX,
    @SerialName("switch") SWITCH,
    @SerialName("tab") TAB,
    @SerialName("image") IMAGE,
    @SerialName("link") LINK,
    @SerialName("header") HEADER,
    @SerialName("list") LIST,
    @SerialName("list_item") LIST_ITEM,
}

/**
 * Announcements urgency for nodes whose content changes at runtime.
 */
@Serializable
enum class SduiLiveRegion {
    @SerialName("polite") POLITE,
    @SerialName("assertive") ASSERTIVE,
}

/**
 * Per-node accessibility contract. Interactive icon-only nodes (e.g. TokenIcon with an action)
 * MUST carry [contentDescription] — a validator rule, not a rendering courtesy. [heading] and
 * [liveRegion] map directly onto Compose semantics properties in sdui-compose.
 */
@Serializable
data class SduiA11ySpec(
    val role: SduiSemanticRole? = null,
    val contentDescription: SduiText? = null,
    val stateDescription: SduiText? = null,
    val heading: Boolean = false,
    val liveRegion: SduiLiveRegion? = null,
    val mergeDescendants: Boolean = false,
)
