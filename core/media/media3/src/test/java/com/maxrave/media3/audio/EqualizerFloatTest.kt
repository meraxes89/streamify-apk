package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class EqualizerFloatTest {
    private fun sineFloats(frames: Int): FloatArray =
        FloatArray(frames * CHANNELS) { idx ->
            val frame = idx / CHANNELS
            (0.5 * sin(2.0 * PI * 1_000.0 * frame / SAMPLE_RATE)).toFloat()
        }

    private fun runProcessor(
        processor: EqualizerAudioProcessor,
        encoding: Int,
        bytes: ByteBuffer,
    ): ByteBuffer {
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, encoding))
        assertEquals(encoding, configured.encoding)
        processor.flush()
        processor.queueInput(bytes)
        val out = processor.getOutput()
        // Drain any remainder the processor is still holding (none expected mid-stream).
        val collected = mutableListOf<Byte>()
        val chunk = ByteArray(8192)
        while (out.hasRemaining()) {
            val n = minOf(chunk.size, out.remaining())
            out.get(chunk, 0, n)
            collected.addAll(chunk.toList().subList(0, n))
        }
        return ByteBuffer.wrap(collected.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun floatBuffer(floats: FloatArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { buf.putFloat(it) }
        buf.flip()
        return buf
    }

    private fun pcmBuffer(floats: FloatArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(floats.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { buf.putShort((it * 32768.0).toInt().coerceIn(-32768, 32767).toShort()) }
        buf.flip()
        return buf
    }

    private fun floatsOf(buf: ByteBuffer): FloatArray {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(buf.remaining() / 4) { buf.getFloat(it * 4) }
    }

    private fun shortsOf(buf: ByteBuffer): ShortArray {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(buf.remaining() / 2) { buf.getShort(it * 2) }
    }

    private fun boostCurve() =
        EqualizerCurve(
            bandsDb = List(EQUALIZER_BANDS_HZ.size) { index -> if (index == BOOST_BAND) 12f else 0f },
            preampDb = 0f,
        )

    @Test
    fun flatCurvePassesFloatThroughExact() {
        val input = sineFloats(1_024)
        val out = floatsOf(runProcessor(EqualizerAudioProcessor { EqualizerCurve.FLAT }, C.ENCODING_PCM_FLOAT, floatBuffer(input)))
        assertEquals(input.toList(), out.toList())
    }

    @Test
    fun flatCurvePassesPcm16ThroughExact() {
        val floats = sineFloats(1_024)
        val expected = ShortArray(floats.size) { (floats[it] * 32768.0).toInt().coerceIn(-32768, 32767).toShort() }
        val out = shortsOf(runProcessor(EqualizerAudioProcessor { EqualizerCurve.FLAT }, C.ENCODING_PCM_16BIT, pcmBuffer(floats)))
        assertEquals(expected.toList(), out.toList())
    }

    @Test
    fun floatModePreservesBoostHeadroomPcm16Clamps() {
        val frames = 9_600
        val floats = sineFloats(frames)
        val curve = boostCurve()

        val floatOut = floatsOf(runProcessor(EqualizerAudioProcessor { curve }, C.ENCODING_PCM_FLOAT, floatBuffer(floats)))
        val floatPeak = floatOut.maxOf { abs(it) }
        // +12 dB at the sine's own frequency on a 0.5-amplitude sine peaks near 2.0 in float.
        assertTrue(floatPeak > 1.5f, "float boost peak was clamped: $floatPeak")

        val pcmOut = shortsOf(runProcessor(EqualizerAudioProcessor { curve }, C.ENCODING_PCM_16BIT, pcmBuffer(floats)))
        assertTrue(pcmOut.any { it == Short.MAX_VALUE }, "PCM16 boost peak should hard-clip at full scale")
    }

    @Test
    fun settledFloatAndPcm16Agree() {
        val frames = 49_152
        // Both modes hear the identical samples: float values are the exact PCM16 shorts
        // scaled, so any divergence is output quantization only.
        val source = sineFloats(frames)
        val floats = FloatArray(source.size) { (source[it] * 32768.0).toInt() / 32768.0f }
        val curve =
            EqualizerCurve(
                bandsDb = List(EQUALIZER_BANDS_HZ.size) { index -> if (index == BOOST_BAND) 6f else 0f },
                preampDb = -6f,
            )

        val floatOut = floatsOf(runProcessor(EqualizerAudioProcessor { curve }, C.ENCODING_PCM_FLOAT, floatBuffer(floats)))
        val pcmOut = shortsOf(runProcessor(EqualizerAudioProcessor { curve }, C.ENCODING_PCM_16BIT, pcmBuffer(floats)))

        // Settled segment only: identical biquad math in both modes, differing by quantization.
        val tailStart = (frames - 2_048) * CHANNELS
        for (i in tailStart until floatOut.size) {
            val pcmAsFloat = pcmOut[i] / 32768.0f
            assertTrue(
                abs(floatOut[i] - pcmAsFloat) <= 2.0f / 32768.0f,
                "settled sample $i diverged: float=${floatOut[i]} pcm=$pcmAsFloat",
            )
        }
    }

    @Test
    fun curveEnableGlidesInsteadOfStepping() {
        var curve = EqualizerCurve.FLAT
        val processor = EqualizerAudioProcessor { curve }
        processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        processor.flush()

        fun runSegment(frames: Int): FloatArray {
            val buf = floatBuffer(sineFloats(frames))
            processor.queueInput(buf)
            val out = processor.getOutput().duplicate().order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(out.remaining() / 4) { out.getFloat(it * 4) }
        }

        fun rms(values: FloatArray): Double = kotlin.math.sqrt(values.map { it.toDouble() * it }.average())

        runSegment(4_800)
        val settledFlatRms = rms(runSegment(4_800))

        curve = boostCurve()
        val firstBlockRms = rms(runSegment(256))

        // Feed well past the 2048-frame glide and measure the settled level.
        var settledRms = 0.0
        repeat(10) { runSegment(4_800) }
        settledRms = rms(runSegment(4_800))

        assertTrue(settledRms > settledFlatRms * 2.0, "boost never engaged: flat=$settledFlatRms settled=$settledRms")
        assertTrue(
            firstBlockRms < (settledFlatRms + settledRms) / 2.0,
            "first block after enable already at settled level: first=$firstBlockRms flat=$settledFlatRms settled=$settledRms",
        )
    }

    @Test
    fun glideAdvancesAcrossSmallBuffers() {
        // Buffers smaller than the 256-frame glide block must still advance the glide
        // (#549 review): the block counter is carried across queueInput calls.
        var curve = EqualizerCurve.FLAT
        val processor = EqualizerAudioProcessor { curve }
        processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        processor.flush()

        fun feed(frames: Int): FloatArray {
            val all = sineFloats(frames)
            val collected = mutableListOf<Float>()
            var offset = 0
            while (offset < frames) {
                val count = minOf(128, frames - offset)
                val slice = all.copyOfRange(offset * CHANNELS, (offset + count) * CHANNELS)
                processor.queueInput(floatBuffer(slice))
                val out = processor.getOutput().duplicate().order(ByteOrder.LITTLE_ENDIAN)
                while (out.remaining() >= 4) collected.add(out.float)
                offset += count
            }
            return collected.toFloatArray()
        }

        fun rms(values: FloatArray): Double = kotlin.math.sqrt(values.map { it.toDouble() * it }.average())

        feed(4_800)
        val flatRms = rms(feed(4_800))

        curve = boostCurve()
        // 4800 frames in 128-frame buffers: the 2048-frame glide completes several
        // buffers in, and the settled level must show the boost.
        repeat(4) { feed(4_800) }
        val settledRms = rms(feed(4_800))

        assertTrue(settledRms > flatRms * 2.0, "glide stalled across small buffers: flat=$flatRms settled=$settledRms")
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val BOOST_BAND = 5 // 1000 Hz in EQUALIZER_BANDS_HZ
    }
}