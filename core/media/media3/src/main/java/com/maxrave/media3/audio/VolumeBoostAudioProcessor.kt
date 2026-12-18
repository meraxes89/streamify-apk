package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Thin ExoPlayer [BaseAudioProcessor] wrapper delegating opt-in software volume boost
 * (`1.0f..3.0f`) to [DynamicLoudnessEngine] in 32-bit float with warm bypass at 100%,
 * 2-band LR4 split compression, and a 5 ms lookahead true-peak limiter.
 */
@UnstableApi
class VolumeBoostAudioProcessor(
    private val gainSupplier: () -> Float,
) : BaseAudioProcessor() {
    private val engine = DynamicLoudnessEngine()
    private var floatIn = FloatArray(0)
    private var floatOut = FloatArray(0)
    private var pendingDrainFrames = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        engine.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        engine.targetBoostRatio = gainSupplier()
        engine.resetState(snapDrive = true)
        pendingDrainFrames = 0
    }

    override fun onReset() {
        engine.resetState(snapDrive = true)
        floatIn = FloatArray(0)
        floatOut = FloatArray(0)
        pendingDrainFrames = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        engine.targetBoostRatio = gainSupplier()
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val ch = inputAudioFormat.channelCount.coerceAtLeast(1)
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val frameCount = remaining / (ch * bytesPerSample)
        if (frameCount <= 0) return

        val sampleCount = frameCount * ch
        if (floatIn.size < sampleCount) {
            floatIn = FloatArray(sampleCount)
            floatOut = FloatArray(sampleCount)
        }

        val inOrder = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (isFloat) {
            for (i in 0 until sampleCount) floatIn[i] = inOrder.getFloat()
        } else {
            for (i in 0 until sampleCount) floatIn[i] = inOrder.getShort() / 32768.0f
        }
        inputBuffer.position(inputBuffer.position() + sampleCount * bytesPerSample)

        engine.processFloatInterleaved(floatIn, floatOut, frameCount)

        val output = replaceOutputBuffer(sampleCount * bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)
        if (isFloat) {
            for (i in 0 until sampleCount) output.putFloat(floatOut[i])
        } else {
            for (i in 0 until sampleCount) {
                val dithered = (floatOut[i] + engine.nextTpdfDither()) * 32767.0f
                output.putShort(dithered.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        output.flip()
    }

    override fun onQueueEndOfStream() {
        val drain = (engine.lookaheadFrames - 1).coerceAtLeast(0)
        if (drain == 0) return
        val ch = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleCount = drain * ch
        if (floatIn.size < sampleCount) {
            floatIn = FloatArray(sampleCount)
            floatOut = FloatArray(sampleCount)
        }
        floatIn.fill(0f, 0, sampleCount)
        engine.processFloatInterleaved(floatIn, floatOut, drain)
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val output = replaceOutputBuffer(sampleCount * bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)
        if (isFloat) {
            for (i in 0 until sampleCount) output.putFloat(floatOut[i])
        } else {
            for (i in 0 until sampleCount) {
                val dithered = (floatOut[i] + engine.nextTpdfDither()) * 32767.0f
                output.putShort(dithered.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        output.flip()
    }
}
