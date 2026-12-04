/**
 * Hybrid data nodes: server-driven placement of app-provided content — native slots and local
 * data-bound lists — each with server-authored loading/empty/fallback trees.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Hybrid native slot: the app provides native content for [slotKey] through its slot adapter
 * registry; when no adapter is registered the server-authored [fallback] tree renders instead.
 *
 * @property slotKey adapter registry key matching [SduiIds.SLOT_KEY].
 * @property fallback tree rendered when no app adapter is registered for [slotKey].
 * @property loadingContent tree rendered while the slot's adapter is still producing content.
 * @property emptyContent tree rendered when the adapter reports an empty result.
 */
@Serializable
@SerialName("local_slot")
data class LocalSlot(
    val slotKey: String,
    val fallback: List<SduiNode> = emptyList(),
    val loadingContent: List<SduiNode> = emptyList(),
    val emptyContent: List<SduiNode> = emptyList(),
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiDataNode

/**
 * Data-bound list over a local data source: items come from the app (sourceKey-scoped), while
 * the visual shape of every item is the server-authored [itemTemplate].
 *
 * [itemTemplate] nodes may reference "item.<field>" state refs, resolved by the runtime in
 * item scope (one evaluation per bound item). Pagination attaches here: generation-guarded and
 * scoped to [sourceKey], driven by [pagination].
 *
 * @property sourceKey local data source key matching [SduiIds.SOURCE_KEY].
 * @property itemTemplate per-item node template.
 * @property emptyContent tree rendered when the source yields zero items.
 * @property loadingContent tree rendered during the initial load.
 * @property pagination optional pagination wiring for [sourceKey].
 */
@Serializable
@SerialName("local_data_bound_list")
data class LocalDataBoundList(
    val sourceKey: String,
    val itemTemplate: List<SduiNode> = emptyList(),
    val emptyContent: List<SduiNode> = emptyList(),
    val loadingContent: List<SduiNode> = emptyList(),
    val pagination: SduiPaginationSpec? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiDataNode
