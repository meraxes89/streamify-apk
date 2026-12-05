/**
 * Domain widget nodes: native Streamify catalog widgets whose rendering lives in the app and is
 * reached through renderer ports; the contract carries only references and presentation flags.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Layout variant of a [MediaCard].
 */
@Serializable
enum class SduiMediaCardVariant {
    @SerialName("compact") COMPACT,
    @SerialName("wide") WIDE,
    @SerialName("hero") HERO,
}

/**
 * Native track row widget.
 *
 * @property trackRef track reference resolved by the app's HomeBrain/Room adapters through the
 * renderer ports; the contract never carries track payloads.
 * @property showArtwork render the track's artwork thumbnail.
 * @property showIndex render the 1-based position index.
 * @property heroKey shared-element hero transition key for the artwork.
 */
@Serializable
@SerialName("track_row")
data class TrackRow(
    val trackRef: String,
    val showArtwork: Boolean = true,
    val showIndex: Boolean = false,
    val heroKey: String? = null,
    val onTap: SduiAction? = null,
    val onSecondaryAction: SduiAction? = null,
    val bindNowPlayingId: String? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiDomainNode

/**
 * Native media (album/playlist/artist) card widget.
 *
 * @property mediaRef media reference resolved by the app's adapters through the renderer ports.
 * @property variant card layout variant.
 * @property heroKey shared-element hero transition key for the artwork.
 */
@Serializable
@SerialName("media_card")
data class MediaCard(
    val mediaRef: String,
    val variant: SduiMediaCardVariant = SduiMediaCardVariant.COMPACT,
    val heroKey: String? = null,
    val onTap: SduiAction? = null,
    val onSecondaryAction: SduiAction? = null,
    val bindNowPlayingId: String? = null,
    override val meta: SduiNodeMeta = SduiNodeMeta(),
) : SduiDomainNode
