package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class LimiterAudioProcessorTest {
    private fun floatBuffer(floats: FloatArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { buf.putFloat(it) }
        buf.flip()
        return buf
    }

    private fun pcmBuffer(shorts: ShortArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        shorts.forEach { buf.putShort(it) }
        buf.flip()
        return buf
    }

    private fun drainBytes(processor: LimiterAudioProcessor): ByteArray {
        val collected = mutableListOf<Byte>()
        val chunk = ByteArray(8192)
        while (true) {
            val out = processor.getOutput()
            if (!out.hasRemaining()) break
            val n = minOf(chunk.size, out.remaining())
            out.get(chunk, 0, n)
            collected.addAll(chunk.toList().subList(0, n))
        }
        return collected.toByteArray()
    }

    private fun runFloat(
        processor: LimiterAudioProcessor,
        floats: FloatArray,
    ): FloatArray {
        processor.queueInput(floatBuffer(floats))
        val bytes = drainBytes(processor)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(buf.remaining() / 4) { buf.getFloat(it * 4) }
    }

    private fun newFloatLimiter(needed: () -> Boolean): LimiterAudioProcessor {
        val processor = LimiterAudioProcessor(needed)
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, configured.encoding)
        processor.flush()
        return processor
    }

    @Test
    fun belowCeilingPassesFloatExact() {
        val processor = newFloatLimiter { true }
        val input = floatArrayOf(0.5f, -0.9f, 0.0f, 0.25f, -0.985f, 0.1f)
        val out = runFloat(processor, input)
        assertEquals(input.toList(), out.toList())
    }

    @Test
    fun parkedLimiterPassesOversUntouched() {
        // No upstream shaping (needed=false) and never engaged: a master peak past the
        // ceiling is the program's own peak and passes byte-identical.
        val processor = newFloatLimiter { false }
        val input = floatArrayOf(1.8f, -1.8f, 0.5f, -0.5f)
        val out = runFloat(processor, input)
        assertEquals(input.toList(), out.toList())
    }

    @Test
    fun attacksInstantlyOnOvershootingFrame() {
        val processor = newFloatLimiter { true }
        val input = floatArrayOf(2.0f, -2.0f, 0.5f, -0.5f)
        val out = runFloat(processor, input)
        // Frame 0 scaled by its own peak: both channels land on the 0.985 ceiling.
        assertEquals(0.985f, out[0], 1e-6f)
        assertEquals(-0.985f, out[1], 1e-6f)
        // Frame 1 is still scaled near the bottom of the release (80 ms time constant at
        // 48 kHz moves the reduction by ~0.03% per frame): 0.5 * ~0.4926.
        assertTrue(out[2] in 0.24f..0.26f, "release too fast or slow: frame1=${out[2]}")
        assertEquals(-out[2], out[3], 1e-6f)
    }

    @Test
    fun releasesAndParksWhenNoLongerNeeded() {
        var needed = true
        val processor = newFloatLimiter { needed }
        val loud = runFloat(processor, floatArrayOf(2.0f, 2.0f))
        assertEquals(0.985f, loud[0], 1e-6f)

        needed = false
        val quiet = floatArrayOf(0.1f, -0.1f)
        var lastOut: FloatArray = floatArrayOf()
        // ~1 s of quiet audio in 100 ms buffers: the reduction releases past the park
        // threshold and a later buffer copies through exactly.
        repeat(10) {
            lastOut = runFloat(processor, FloatArray(9_600) { quiet[it % 2] })
        }
        val expected = FloatArray(9_600) { quiet[it % 2] }
        assertEquals(expected.toList(), lastOut.toList())
    }

    @Test
    fun pcm16ModeLimitsToCeiling() {
        val processor = LimiterAudioProcessor { true }
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)
        processor.flush()

        processor.queueInput(pcmBuffer(shortArrayOf(32767, 32767, 16384, 16384)))
        val bytes = drainBytes(processor)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = ShortArray(buf.remaining() / 2) { buf.getShort(it * 2) }

        // 32767 * (0.985 / (32767/32768)) = 32276.02… truncated toward zero (±1 float rounding).
        assertTrue(out[0].toInt() in 32275..32276, "limited peak=${out[0]}")
        assertTrue(out[1].toInt() in 32275..32276, "limited peak=${out[1]}")
        // Next frame still under the released reduction (~0.985).
        assertTrue(out[2].toInt() in 16130..16150, "second frame not release-scaled: ${out[2]}")
    }

    @Test
    fun flushResetsReduction() {
        val processor = newFloatLimiter { true }
        runFloat(processor, floatArrayOf(2.0f, 2.0f))
        processor.flush()
        val out = runFloat(processor, floatArrayOf(0.5f, -0.5f))
        assertEquals(listOf(0.5f, -0.5f), out.toList())
    }

    @Test
    fun quietFloatAfterLoudRecoversTowardUnity() {
        val processor = newFloatLimiter { true }
        runFloat(processor, floatArrayOf(2.0f, -2.0f))
        // One second of quiet stereo frames at 0.5: with an 80 ms release the reduction is
        // back within 0.1% of unity, so the output is the input to float precision.
        val quiet = FloatArray(48_000 * CHANNELS) { 0.5f }
        val out = runFloat(processor, quiet)
        val last = out[out.size - 1]
        assertTrue(abs(last - 0.5f) < 0.001f, "reduction did not release: last=$last")
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
    }
}