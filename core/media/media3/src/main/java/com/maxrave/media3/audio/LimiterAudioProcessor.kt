package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp

/**
 * End-of-chain peak limiter (#547 Phase 2): a per-frame envelope scaler ported from
 * BitChord's `LoudnessProcessor` limiter (minus its loudness normalization, which
 * Streamify applies through the session `LoudnessEnhancer` instead).
 *
 * The resimulation of the reference algorithm:
 * - Each frame's peak (after scaling) sets a wanted reduction `LIMIT / peak` when it
 *   exceeds [LIMIT]; the reduction attacks instantly to that value, so a whole frame is
 *   scaled by its own peak and can never clip.
 * - Release is exponential with an 80 ms time constant — fast enough to get out of the
 *   way of the next phrase, slow enough not to pump.
 * - [limiterNeeded] reports whether any upstream stage can currently push peaks past full
 *   scale (EQ shaping, echo/reverb, boost, 8D, crossfade filter). While it is false and
 *   the reduction has mostly released (`>= [PARK_REDUCTION]`), the processor **parks**:
 *   samples pass through byte-identical and the reduction resets. A limiter that cannot
 *   engage also cannot pump, distort, or cost CPU — and program material that legitimately
 *   peaks past [LIMIT] with no shaping stage active is the master's own peak, not ours to
 *   turn down.
 *
 * Ceiling is 0.985 (−0.13 dBFS), just under full scale so float and PCM16 outputs round
 * the same way. This replaces the previous stateless per-sample `tanh` waveshaper, which
 * distorted every sample above −0.5 dBFS on every buffer whether or not anything upstream
 * could overshoot — and never engaged at all in the crossfade chain, the one place the
 * overs actually come from.
 *
 * Dual-mode (#547): Float32 in the bridged chain (unbounded input, scaled output), PCM16
 * in the legacy `provideRendererFactory` chain where the old limiter lived. A standalone
 * instance defaults to always-needed (a limiter that guards peaks regardless of source);
 * the crossfade chain passes its live DSP-active supplier.
 */
@UnstableApi
class LimiterAudioProcessor(
    private val limiterNeeded: () -> Boolean = { true },
) : BaseAudioProcessor() {
    private var sampleRate = 0
    private var channelCount = 0
    private var floatMode = false

    /** Current gain reduction multiplier, 0 < reduction <= 1. */
    private var reduction = 1.0f

    /** Release one-pole coefficient for the configured sample rate. */
    private var releaseCoef = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        floatMode = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        releaseCoef = coefficient(RELEASE_SECONDS, sampleRate)
        reduction = 1.0f
        return inputAudioFormat
    }

    override fun onFlush() {
        reduction = 1.0f
    }

    override fun onReset() {
        reduction = 1.0f
        releaseCoef = 0f
        sampleRate = 0
        channelCount = 0
        floatMode = false
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        // Parked: nothing upstream can overshoot and a previous engagement has fully
        // released. Bulk-copy byte-identical (the whole point of the park), and reset the
        // reduction so the next engagement attacks from unity.
        if (!limiterNeeded() && reduction >= PARK_REDUCTION) {
            reduction = 1.0f
            val output = replaceOutputBuffer(remaining)
            output.put(inputBuffer)
            output.flip()
            return
        }

        val channels = channelCount.coerceAtLeast(1)
        val bytesPerSample = if (floatMode) 4 else 2
        val output = replaceOutputBuffer(remaining).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())

        var reduction = this.reduction
        val release = releaseCoef
        while (inputBuffer.remaining() >= bytesPerSample * channels) {
            // Read one frame, find its peak, update the reduction, then write the frame
            // scaled — the frame is scaled by its own peak, so no lookahead is needed and
            // no sample can pass at a level the frame already measured as too hot.
            val frameStart = inputBuffer.position()
            var peak = 0f
            for (c in 0 until channels) {
                val sample = readSample(inputBuffer, frameStart + c * bytesPerSample)
                val magnitude = abs(sample)
                if (magnitude > peak) peak = magnitude
            }
            val wanted = if (peak > LIMIT) LIMIT / peak else 1.0f
            reduction = if (wanted < reduction) wanted else reduction + (wanted - reduction) * release

            for (c in 0 until channels) {
                val sample = readSample(inputBuffer, frameStart + c * bytesPerSample)
                writeSample(output, sample * reduction)
            }
            inputBuffer.position(frameStart + channels * bytesPerSample)
        }
        this.reduction = reduction

        // Trailing partial-frame bytes: copy through so the buffer is always fully consumed.
        while (inputBuffer.hasRemaining()) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }

    private fun readSample(
        buffer: ByteBuffer,
        position: Int,
    ): Float =
        if (floatMode) {
            buffer.getFloat(position)
        } else {
            buffer.getShort(position) / 32768.0f
        }

    private fun writeSample(
        output: ByteBuffer,
        sample: Float,
    ) {
        if (floatMode) {
            output.putFloat(sample)
        } else {
            val scaled = (sample * 32768.0f).coerceIn(-32768.0f, 32767.0f)
            output.putShort(scaled.toInt().toShort())
        }
    }

    private fun coefficient(
        seconds: Double,
        rate: Int,
    ): Float = if (rate <= 0) 1.0f else (1.0 - exp(-1.0 / (seconds * rate))).toFloat()

    private companion object {
        /** Ceiling just under full scale, so float and PCM16 outputs round the same way. */
        const val LIMIT = 0.985f

        /** How quickly the limiter lets go after a peak, in seconds (one-pole time constant). */
        const val RELEASE_SECONDS = 0.08

        /** Little enough reduction left (about 0.25 dB) to drop the limiter into park. */
        const val PARK_REDUCTION = 0.97f
    }
}