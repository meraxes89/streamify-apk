package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Tail of the Float32 DSP bridge (#547): the single re-quantization point at the end of the
 * chain, Float32 → PCM16 for the AudioTrack.
 *
 * TPDF dither is applied only while [ditherEnabled] says some upstream stage is actually
 * altering samples — dither is only correct where precision is being reduced by processing,
 * and adding it to an untouched signal would turn a bit-identical idle path into a noisy
 * one. With dither off the encode is exact for every value the head bridge decoded
 * (`short / 32768` then `round(x * 32768)`), so idle phone playback through the whole
 * bridged chain is byte-identical to the unbridged chain. The supplier is sampled once per
 * buffer, like every other stage's settings, so toggling any effect mid-track engages
 * dither on the very next buffer.
 *
 * PCM16 input passes through untouched for standalone correctness outside the bridge.
 *
 * With [outputFloat] the bridge instead emits Float32 identity (no quantization, no
 * dither): the pipeline's output encoding is what the sink's output provider opens
 * the AudioTrack at, so this is the switch that puts a float track under a route
 * `AudioOutputPolicy` selected — while the sink itself stays on its PCM16 branch
 * (decoder input is PCM16, so its float branch never triggers and the chain always
 * runs). Only ever set it from that policy; on a route that cannot carry float the
 * track open would fail downstream instead of degrading here.
 */
@UnstableApi
class Float32TailBridgeAudioProcessor(
    private val ditherEnabled: () -> Boolean,
    private val outputFloat: Boolean = false,
) : BaseAudioProcessor() {
    // Xorshift64* — audio-thread confined (one instance per player), allocation-free, and
    // good enough for dither (the requirement is decorrelated ±½LSB noise, not cryptography).
    private var rngState = 0x2545F4914F6CDD1DL

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_FLOAT -> {
                AudioProcessor.AudioFormat(
                    inputAudioFormat.sampleRate,
                    inputAudioFormat.channelCount,
                    if (outputFloat) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT,
                )
            }
            C.ENCODING_PCM_16BIT -> {
                inputAudioFormat
            }
            else -> {
                AudioProcessor.AudioFormat.NOT_SET
            }
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            val output = replaceOutputBuffer(remaining)
            output.put(inputBuffer)
            output.flip()
            return
        }

        if (outputFloat) {
            // Float track: samples pass at full float precision — no quantization step
            // exists to dither, and the limiter already bounded the peaks upstream.
            val output = replaceOutputBuffer(remaining)
            output.put(inputBuffer)
            output.flip()
            return
        }

        val output = replaceOutputBuffer((remaining / 4) * 2 + (remaining % 4)).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        val dither = ditherEnabled()
        while (inputBuffer.remaining() >= 4) {
            var sample = inputBuffer.float
            if (dither) sample += nextTpdf()
            val scaled = (sample * 32768.0f).coerceIn(-32768.0f, 32767.0f)
            output.putShort(scaled.roundToInt().toShort())
        }
        while (inputBuffer.hasRemaining()) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }

    /** Triangular PDF dither in LSB units: the sum of two uniforms minus one, scaled to ±½ LSB. */
    private fun nextTpdf(): Float = (nextUnitFloat() + nextUnitFloat() - 1.0f) / 32768.0f

    private fun nextUnitFloat(): Float {
        var x = rngState
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        rngState = x
        val r = x * 0x2545F4914F6CDD1DL
        return ((r ushr 40) and 0xFFFFFFL).toFloat() / 16777216.0f
    }
}