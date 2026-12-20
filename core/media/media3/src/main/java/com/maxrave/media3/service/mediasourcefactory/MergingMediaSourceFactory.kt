package com.maxrave.media3.service.mediasourcefactory

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.MediaStreamKey
import com.maxrave.common.MediaVersion
import com.maxrave.common.StreamLeg
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.logger.Logger
import com.maxrave.media3.exoplayer.forLeg
import com.maxrave.media3.exoplayer.requestedMediaVersion
import com.maxrave.media3.extension.isFullyCached

/**
 * Pure, lock-free [MediaSource.Factory] driven solely by the incoming [MediaItem].
 *
 * Global defaults (such as `watchVideoInsteadOfPlayingAudio`) must be resolved once
 * when constructing/loading the [MediaItem] — never via `runBlocking` on DataStore
 * inside ExoPlayer's prepare path.
 *
 * When [MediaVersion.AUDIO_VIDEO] is requested and the video leg is reachable,
 * audio is always placed at index `0` so it anchors the timeline and master clock,
 * with `adjustPeriodTimeOffsets = true` and `clipDurations = true` to absorb minor
 * DASH audio/video duration mismatches.
 */
@UnstableApi
internal class MergingMediaSourceFactory(
    private val defaultMediaSourceFactory: DefaultMediaSourceFactory,
    // HLS over plain HTTP, for live broadcasts only — see LiveStreamPlayback.kt.
    private val liveStreamMediaSourceFactory: MediaSource.Factory,
    private val context: Context,
    private val downloadCache: Cache,
) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        defaultMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        liveStreamMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        defaultMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        liveStreamMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = defaultMediaSourceFactory.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val trackId = MediaStreamKey.parse(mediaItem.mediaId).cleanId
        if (LiveStreamRegistry.isLive(trackId)) {
            // One HLS playlist carrying audio and video together: no merge, and none of the
            // progressive resolver's caching or chunking.
            Logger.w("Merging Media Source", "$trackId is live; building an HLS source")
            return liveStreamMediaSourceFactory.createMediaSource(
                mediaItem
                    .buildUpon()
                    .setMediaId(trackId)
                    .setUri(LiveStreamPlaylistUri.forVideo(trackId))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build(),
            )
        }

        val requestedVersion = mediaItem.requestedMediaVersion() ?: MediaVersion.AUDIO_ONLY
        val shouldMergeVideo = shouldMergeVideo(requestedVersion = requestedVersion, isVideoUnreachable = isVideoUnreachable(trackId))
        Logger.w("Merging Media Source", "track=$trackId version=$requestedVersion mergeVideo=$shouldMergeVideo")

        val audioItem = mediaItem.forLeg(trackId, StreamLeg.AUDIO)
        val audioSource = defaultMediaSourceFactory.createMediaSource(audioItem)

        if (!shouldMergeVideo) {
            return audioSource
        }

        val videoItem = mediaItem.forLeg(trackId, StreamLeg.VIDEO)
        val videoSource = defaultMediaSourceFactory.createMediaSource(videoItem)

        return MergingMediaSource(
            /* adjustPeriodTimeOffsets = */
            true,
            /* clipDurations = */
            true,
            audioSource,
            videoSource,
        )
    }

    // A track downloaded while video playback was off holds its audio only. Offline, its video
    // half can be neither read nor fetched, and one failing half fails the whole merged source.
    private fun isVideoUnreachable(trackId: String): Boolean =
        downloadCache.isFullyCached(trackId, 0L) &&
            !downloadCache.isFullyCached("${MERGING_DATA_TYPE.VIDEO}$trackId", 0L) &&
            !isOnline()

    private fun isOnline(): Boolean {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return true
        return connectivityManager
            .getNetworkCapabilities(connectivityManager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    companion object {
        /** Pure merge decision kept explicit for unit testing without Android framework state. */
        internal fun shouldMergeVideo(
            requestedVersion: MediaVersion,
            isVideoUnreachable: Boolean,
        ): Boolean = requestedVersion == MediaVersion.AUDIO_VIDEO && !isVideoUnreachable
    }
}