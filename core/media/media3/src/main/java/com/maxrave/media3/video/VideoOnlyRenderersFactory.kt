package com.maxrave.media3.video

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * [DefaultRenderersFactory] for the silent companion video engine.
 *
 * Overrides [buildAudioRenderers] to a no-op so zero AudioTrack, DSP, or audio
 * codec resources are ever allocated by the video plane.
 */
@UnstableApi
class VideoOnlyRenderersFactory(
    context: Context,
) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        // Intentionally empty: companion video plane never allocates an audio pipeline.
    }
}