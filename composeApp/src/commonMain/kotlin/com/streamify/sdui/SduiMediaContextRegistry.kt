package com.streamify.sdui

import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiNowPlayingSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lightweight playable reference stored in [SduiMediaContextRegistry] so SDUI rows can launch
 * contextual queue playback without leaking domain entities into `:streamify-sdui-contract`.
 */
data class PlayableMediaRef(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUri: String? = null,
    val collectionId: String? = null,
)

/**
 * Screen-scoped bounded registry mapping `listKey` -> ordered [PlayableMediaRef] items.
 * Cleared when the hosting [com.streamify.sdui.ui.SduiHostedScreen] leaves composition.
 */
class SduiMediaContextRegistry(
    private val maxLists: Int = 24,
) {
    private val lists = LinkedHashMap<String, List<PlayableMediaRef>>()

    fun register(
        listKey: String,
        items: List<PlayableMediaRef>,
    ) {
        if (lists.size >= maxLists && !lists.containsKey(listKey)) {
            val eldestKey = lists.keys.firstOrNull()
            if (eldestKey != null) lists.remove(eldestKey)
        }
        lists[listKey] = items
    }

    /**
     * Resolves the item for [action.mediaId], verifying `list[index].id == action.mediaId` first
     * and falling back to scanning the list by `mediaId` if pagination/refresh shifted indices.
     */
    fun resolve(
        listKey: String?,
        index: Int?,
        mediaId: String,
    ): PlayableMediaRef? {
        if (listKey == null) return null
        val list = lists[listKey] ?: return null
        if (index != null && index in list.indices && list[index].id == mediaId) {
            return list[index]
        }
        return list.firstOrNull { it.id == mediaId }
    }

    fun listFor(listKey: String?): List<PlayableMediaRef> = if (listKey == null) emptyList() else lists[listKey].orEmpty()

    fun clear() {
        lists.clear()
    }
}

/**
 * Coarse-grained now-playing port for SDUI active-track indicators (0 Hz during playback).
 */
interface SduiPlaybackStatePort {
    val summary: StateFlow<SduiNowPlayingSummary>
}

class DefaultSduiPlaybackStatePort : SduiPlaybackStatePort {
    private val _summary = MutableStateFlow(SduiNowPlayingSummary())
    override val summary: StateFlow<SduiNowPlayingSummary> = _summary

    fun update(
        activeMediaId: String?,
        activeCollectionId: String? = null,
        isPlaying: Boolean = false,
    ) {
        _summary.value =
            SduiNowPlayingSummary(
                activeMediaId = activeMediaId,
                activeCollectionId = activeCollectionId,
                isPlaying = isPlaying,
            )
    }
}

/**
 * Host-side callbacks for SDUI media/library actions, keeping `core/` at zero diff.
 */
interface SduiMediaActionHandler {
    fun onPlayMedia(
        action: SduiAction.PlayMedia,
        resolved: PlayableMediaRef?,
        queue: List<PlayableMediaRef>,
    ) {}

    fun onPlayCollection(action: SduiAction.PlayCollection) {}

    fun onEnqueueMedia(action: SduiAction.EnqueueMedia) {}

    fun onOpenMediaMenu(
        action: SduiAction.OpenMediaMenu,
        resolved: PlayableMediaRef?,
    ) {}

    fun onToggleLibrarySave(action: SduiAction.ToggleLibrarySave) {}
}

/**
 * Precomputed glass rendering tier so low-tier Android (API 26–32 / Vivo) and WasmJS use
 * translucent fallback without allocating blur shaders.
 */
enum class GraphicsCapabilityTier {
    FULL_LIQUID_GLASS,
    TRANSLUCENT_FALLBACK,
}