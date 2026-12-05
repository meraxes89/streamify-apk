package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Coarse-grained now-playing summary for O(1) active-track highlighting in [TrackRow] and
 * [MediaCard]. Never carries seekbar positions or audio level ticks.
 */
data class SduiNowPlayingSummary(
    val activeMediaId: String? = null,
    val activeCollectionId: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Semantic glass surface tier passed to `SduiComposePorts.SduiGlassSurface`; platform adapters
 * decide whether to render live backdrop shaders or translucent fallback.
 */
@Serializable
enum class SduiGlassStyle {
    @SerialName("subtle")
    SUBTLE,

    @SerialName("elevated")
    ELEVATED,

    @SerialName("hero_chrome")
    HERO_CHROME,
}