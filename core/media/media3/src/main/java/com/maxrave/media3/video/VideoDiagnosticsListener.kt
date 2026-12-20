package com.maxrave.media3.video

import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.maxrave.logger.Logger

/**
 * Correlated diagnostics listener attached strictly to the companion video ExoPlayer.
 * Every emitted line is tagged with `epoch`, `trackId`, and `assetId` so a single
 * switch can be traced end-to-end without polluting CrossfadeExoPlayerAdapter.
 */
@UnstableApi
class VideoDiagnosticsListener(
    private val epochProvider: () -> Long,
    private val trackIdProvider: () -> String?,
    private val assetIdProvider: () -> String?,
    private val switchStartedAtElapsedMsProvider: () -> Long,
    private val onFirstFrameCallback: (epoch: Long, ttffMs: Long) -> Unit = { _, _ -> },
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
) : AnalyticsListener {
    private var lastDriftLogElapsedMs = 0L

    private fun prefix(): String = "epoch=${epochProvider()} track=${trackIdProvider().orEmpty()} asset=${assetIdProvider().orEmpty()}"

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        val isHardware =
            !decoderName.contains("sw", ignoreCase = true) &&
                !decoderName.startsWith("OMX.google.", ignoreCase = true) &&
                !decoderName.startsWith("c2.android.", ignoreCase = true)
        Logger.i(
            TAG,
            "${prefix()} DECODER_INIT decoder=$decoderName hw=$isHardware initMs=$initializationDurationMs",
        )
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        Logger.i(
            TAG,
            "${prefix()} INPUT_FORMAT mime=${format.sampleMimeType} ${format.width}x${format.height} " +
                "fps=${format.frameRate} bitrate=${format.bitrate} codecs=${format.codecs}",
        )
    }

    override fun onRenderedFirstFrame(
        eventTime: AnalyticsListener.EventTime,
        output: Any,
        renderTimeMs: Long,
    ) {
        val epoch = epochProvider()
        val started = switchStartedAtElapsedMsProvider()
        val ttffMs = if (started > 0L) (elapsedRealtimeMs() - started).coerceAtLeast(0L) else -1L
        Logger.i(TAG, "${prefix()} FIRST_FRAME ttffMs=$ttffMs surfaceActive=true")
        onFirstFrameCallback(epoch, ttffMs)
    }

    override fun onDroppedVideoFrames(
        eventTime: AnalyticsListener.EventTime,
        droppedFrames: Int,
        elapsedMs: Long,
    ) {
        Logger.w(TAG, "${prefix()} DROPPED_FRAMES count=$droppedFrames elapsedMs=$elapsedMs")
    }

    override fun onVideoCodecError(
        eventTime: AnalyticsListener.EventTime,
        videoCodecError: Exception,
    ) {
        Logger.e(TAG, "${prefix()} CODEC_ERROR ${videoCodecError.message}")
    }

    override fun onPlayerError(
        eventTime: AnalyticsListener.EventTime,
        error: PlaybackException,
    ) {
        Logger.e(TAG, "${prefix()} PLAYER_ERROR code=${error.errorCodeName} msg=${error.message}")
    }

    /** Throttled log helper (max 1 line per 2 s) for hard-snap drift events. */
    fun logHardSnap(
        driftMs: Long,
        targetPositionMs: Long,
    ) {
        val now = elapsedRealtimeMs()
        if (now - lastDriftLogElapsedMs < DRIFT_LOG_INTERVAL_MS) return
        lastDriftLogElapsedMs = now
        Logger.i(TAG, "${prefix()} DRIFT_HARD_SNAP driftMs=$driftMs targetPos=$targetPositionMs")
    }

    companion object {
        private const val TAG = "VideoCompanion"
        private const val DRIFT_LOG_INTERVAL_MS = 2_000L
    }
}