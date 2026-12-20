package com.maxrave.media3.exoplayer

import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.maxrave.common.MediaStreamKey
import com.maxrave.common.MediaVersion
import com.maxrave.common.StreamLeg
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.data.player.GenericTracks

internal const val EXTRA_MEDIA_VERSION = "streamify.media_version"
internal const val EXTRA_SWITCH_GENERATION = "streamify.switch_generation"

@UnstableApi
internal fun MediaItem.requestedMediaVersion(): MediaVersion? {
    val raw = requestMetadata.extras?.getString(EXTRA_MEDIA_VERSION) ?: return null
    return MediaVersion.entries.firstOrNull { it.name == raw }
}

@UnstableApi
internal fun MediaItem.switchGeneration(): Long =
    requestMetadata.extras?.getLong(EXTRA_SWITCH_GENERATION, 0L) ?: 0L

/**
 * Builds a single-leg [MediaItem] from a canonical [trackId] without mutating or
 * double-prefixing any existing `uri` or `customCacheKey`.
 *
 * Uses the typed internal URI (`streamify://media/{audio|video}/<trackId>`) for
 * explicit resolver intent while keeping legacy-compatible cache keys
 * (`<trackId>` for audio, `"Video<trackId>"` for video).
 */
@UnstableApi
internal fun MediaItem.forLeg(
    trackId: String,
    leg: StreamLeg,
): MediaItem {
    val key = MediaStreamKey.forLeg(trackId, leg)
    return buildUpon()
        .setMediaId(key.cleanId)
        .setUri(key.streamUri)
        .setCustomCacheKey(key.cacheKey)
        .build()
}

// Extension functions for conversions between Media3 and Generic types
// (extracted when unused ExoPlayerAdapter.kt was deleted in S06 Part 2 PR 0).

@UnstableApi
fun GenericMediaItem.toMedia3MediaItem(): MediaItem {
    val cleanId =
        if (mediaId.isNotBlank()) {
            MediaStreamKey.parse(mediaId).cleanId
        } else {
            mediaId
        }
    val extras =
        Bundle().apply {
            mediaVersion?.let { putString(EXTRA_MEDIA_VERSION, it.name) }
            if (switchGeneration != 0L) {
                putLong(EXTRA_SWITCH_GENERATION, switchGeneration)
            }
        }
    val requestMetadata =
        MediaItem.RequestMetadata
            .Builder()
            .setExtras(extras)
            .build()

    val builder =
        MediaItem
            .Builder()
            .setMediaId(cleanId)
            .setMediaMetadata(metadata.toMedia3MediaMetadata())
            .setRequestMetadata(requestMetadata)

    val audioKey = cleanId.takeIf { it.isNotBlank() }?.let { MediaStreamKey.forLeg(it, StreamLeg.AUDIO) }
    val effectiveUri =
        uri?.takeIf { it.isNotBlank() }
            ?: audioKey?.streamUri
            ?: customCacheKey?.takeIf { it.isNotBlank() }
    val effectiveCacheKey =
        customCacheKey?.takeIf { it.isNotBlank() }
            ?: audioKey?.cacheKey
            ?: effectiveUri
    effectiveUri?.let { builder.setUri(it) }
    effectiveCacheKey?.let { builder.setCustomCacheKey(it) }

    return builder.build()
}

@UnstableApi
fun MediaItem.toGenericMediaItem(): GenericMediaItem =
    GenericMediaItem(
        mediaId = mediaId,
        uri = localConfiguration?.uri.toString(),
        metadata = mediaMetadata.toGenericMediaMetadata(),
        customCacheKey = localConfiguration?.customCacheKey,
        mediaVersion = requestedMediaVersion(),
        switchGeneration = switchGeneration(),
    )

fun GenericMediaMetadata.toMedia3MediaMetadata(): MediaMetadata =
    MediaMetadata
        .Builder()
        .apply {
            title?.let { setTitle(it) }
            artist?.let { setArtist(it) }
            albumTitle?.let { setAlbumTitle(it) }
            artworkUri?.let { setArtworkUri(it.toUri()) }
            description?.let { setDescription(it) }
        }.build()

fun MediaMetadata.toGenericMediaMetadata(): GenericMediaMetadata =
    GenericMediaMetadata(
        title = title?.toString(),
        artist = artist?.toString(),
        albumTitle = albumTitle?.toString(),
        artworkUri = artworkUri.toString(),
        description = description?.toString(),
    )

internal fun GenericPlaybackParameters.toMedia3PlaybackParameters(): PlaybackParameters = PlaybackParameters(speed, pitch)

internal fun PlaybackParameters.toGenericPlaybackParameters(): GenericPlaybackParameters = GenericPlaybackParameters(speed, pitch)

fun Tracks.toGenericTracks(): GenericTracks {
    val genericGroups =
        groups.map { group ->
            GenericTracks.GenericTrackGroup(trackCount = group.length)
        }
    return GenericTracks(groups = genericGroups)
}
