package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.maxrave.domain.data.player.AudioEffects
import com.maxrave.domain.data.player.ReverbEffect
import com.maxrave.domain.data.player.ReverbPreset
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class FloatChainProcessorsTest {
    private fun sineFloats(
        frames: Int,
        freqHz: Double = 440.0,
        amplitude: Double = 0.5,
    ): FloatArray =
        FloatArray(frames * CHANNELS) { idx ->
            val frame = idx / CHANNELS
            (amplitude * sin(2.0 * PI * freqHz * frame / SAMPLE_RATE)).toFloat()
        }

    private fun floatBuffer(floats: FloatArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { buf.putFloat(it) }
        buf.flip()
        return buf
    }

    private fun drainFloats(processor: AudioProcessor): FloatArray {
        val collected = mutableListOf<Float>()
        while (true) {
            val out = processor.getOutput()
            if (!out.hasRemaining()) break
            out.order(ByteOrder.LITTLE_ENDIAN)
            while (out.remaining() >= 4) collected.add(out.float)
            if (out.hasRemaining()) break
        }
        return collected.toFloatArray()
    }

    private fun <T : AudioProcessor> T.configureFloat(): T {
        val configured = configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, configured.encoding)
        flush()
        return this
    }

    private fun rms(values: FloatArray): Double = if (values.isEmpty()) 0.0 else kotlin.math.sqrt(values.map { it.toDouble() * it }.average())

    @Test
    fun sleepFadeScalesFloatByGain() {
        val processor = SleepFadeAudioProcessor { 0.5f }.configureFloat()
        val input = sineFloats(2_048)
        processor.queueInput(floatBuffer(input))
        val out = drainFloats(processor)
        assertEquals(input.size, out.size)
        input.indices.forEach { i -> assertEquals(input[i] * 0.5f, out[i], 1e-7f, "sample $i") }
    }

    @Test
    fun sleepFadeAtUnityGainPassesFloatExact() {
        val processor = SleepFadeAudioProcessor { 1.0f }.configureFloat()
        val input = sineFloats(2_048)
        processor.queueInput(floatBuffer(input))
        assertEquals(input.toList(), drainFloats(processor).toList())
    }

    @Test
    fun crossfadeFilterAttenuatesHighFrequenciesInFloat() {
        val processor = CrossfadeFilterAudioProcessor().configureFloat()
        processor.enabled = true
        processor.filterType = BiquadFilter.FilterType.LOW_PASS
        processor.cutoffFrequencyHz = 500f

        val input = sineFloats(9_600, freqHz = 8_000.0)
        processor.queueInput(floatBuffer(input))
        val out = drainFloats(processor)
        assertEquals(input.size, out.size)
        // Settled segment (skip the filter's first block of transient).
        val tail = out.copyOfRange(out.size - 4_800, out.size)
        assertTrue(rms(tail) < rms(input.copyOfRange(input.size - 4_800, input.size)) * 0.25, "8 kHz sine barely attenuated")
        assertTrue(tail.all { it.isFinite() })
    }

    @Test
    fun crossfadeFilterDisabledPassesFloatExact() {
        val processor = CrossfadeFilterAudioProcessor().configureFloat()
        val input = sineFloats(1_024)
        processor.queueInput(floatBuffer(input))
        assertEquals(input.toList(), drainFloats(processor).toList())
    }

    @Test
    fun reverbBypassPassesFloatExact() {
        val processor = ConvolutionReverbAudioProcessor { AudioEffects.NONE }.configureFloat()
        val input = sineFloats(1_024)
        processor.queueInput(floatBuffer(input))
        assertEquals(input.toList(), drainFloats(processor).toList())
    }

    @Test
    fun reverbWetFloatIsFiniteAndChangesSignal() {
        val effects = AudioEffects(delay = null, reverb = ReverbEffect(ReverbPreset.ROOM, mix = 0.5f))
        val wet = ConvolutionReverbAudioProcessor { effects }.configureFloat()
        val input = sineFloats(16_384)
        wet.queueInput(floatBuffer(input))
        wet.queueEndOfStream()
        val out = drainFloats(wet)

        assertEquals(input.size, out.size)
        assertTrue(out.all { it.isFinite() }, "wet float output not finite")
        assertNotEquals(rms(input), rms(out), 1e-6, "wet output identical to dry — reverb did not run")
        assertTrue(abs(out.maxOf { abs(it) }) < 50.0, "wet float output exploded")
    }

    @Test
    fun echoProcessorFloatBypassPassesExact() {
        val processor = EchoAudioProcessor { AudioEffects.NONE }.configureFloat()
        val input = sineFloats(1_024)
        processor.queueInput(floatBuffer(input))
        assertEquals(input.toList(), drainFloats(processor).toList())
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
    }
}