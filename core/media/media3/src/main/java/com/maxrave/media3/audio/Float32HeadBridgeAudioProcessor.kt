package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Head of the Float32 DSP bridge (#547): converts the chain's PCM16 input to Float32 so
 * every stage after it works with headroom instead of clipping at ±1 between stages.
 *
 * This exists because `DefaultAudioSink` only runs custom processors on its PCM16 branch
 * (its float branch drops the chain entirely in media3 1.11.1), so float DSP has to happen
 * *inside* the chain: the sink prepends `ToInt16PcmAudioProcessor`, this bridge immediately
 * un-quantizes to Float32 (`short / 32768`, exact in float — a power-of-two divisor), the
 * Streamify stages run unbounded, and [Float32TailBridgeAudioProcessor] re-quantizes once
 * at the end. On the phone's PCM16 route that is the only quantization/refinement boundary
 * the samples cross after decoding.
 *
 * Float input passes through byte-identical: the bridge is also correct (if redundant) on a
 * chain fed float directly.
 */
@UnstableApi
class Float32HeadBridgeAudioProcessor : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT,
            -> {
                AudioProcessor.AudioFormat(
                    inputAudioFormat.sampleRate,
                    inputAudioFormat.channelCount,
                    C.ENCODING_PCM_FLOAT,
                )
            }
            else -> {
                AudioProcessor.AudioFormat.NOT_SET
            }
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            val output = replaceOutputBuffer(remaining)
            output.put(inputBuffer)
            output.flip()
            return
        }

        val output = replaceOutputBuffer(remaining * 2).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        while (inputBuffer.remaining() >= 2) {
            output.putFloat(inputBuffer.short / 32768.0f)
        }
        // Trailing partial-frame bytes cannot be decoded; copy them through so the buffer is
        // always fully consumed (leaving a byte behind makes the pipeline re-offer it forever).
        while (inputBuffer.hasRemaining()) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }
}