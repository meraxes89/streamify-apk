package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class Float32BridgeTest {
    private fun runPcm16ToFloat(shorts: ShortArray): FloatArray {
        val processor = Float32HeadBridgeAudioProcessor()
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_FLOAT, configured.encoding)
        processor.flush()
        val input = ByteBuffer.allocateDirect(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        shorts.forEach { input.putShort(it) }
        input.flip()
        processor.queueInput(input)
        val out = processor.getOutput()
        val floats = FloatArray(out.remaining() / 4)
        out.order(ByteOrder.LITTLE_ENDIAN)
        floats.indices.forEach { floats[it] = out.float }
        return floats
    }

    private fun runFloatToPcm16(
        floats: FloatArray,
        ditherEnabled: () -> Boolean,
    ): ShortArray {
        val processor = Float32TailBridgeAudioProcessor(ditherEnabled)
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)
        processor.flush()
        val input = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { input.putFloat(it) }
        input.flip()
        processor.queueInput(input)
        val out = processor.getOutput()
        val shorts = ShortArray(out.remaining() / 2)
        out.order(ByteOrder.LITTLE_ENDIAN)
        shorts.indices.forEach { shorts[it] = out.short }
        return shorts
    }

    @Test
    fun headBridgeDecodesPcm16Exactly() {
        val shorts = shortArrayOf(0, 1, -1, 32767, -32768, 12345, -22222)
        val floats = runPcm16ToFloat(shorts)
        shorts.indices.forEach { i ->
            assertEquals(shorts[i] / 32768.0f, floats[i], "sample $i")
        }
    }

    @Test
    fun headBridgePassesFloatThrough() {
        val processor = Float32HeadBridgeAudioProcessor()
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, configured.encoding)
        processor.flush()
        val floats = floatArrayOf(0.25f, -0.5f, 1.75f)
        val input = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { input.putFloat(it) }
        input.flip()
        processor.queueInput(input)
        val out = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        floats.indices.forEach { i -> assertEquals(floats[i], out.float, "sample $i") }
    }

    @Test
    fun tailBridgeRoundTripsPcm16ExactlyWhenDitherOff() {
        val shorts = shortArrayOf(0, 1, -1, 2, -2, 32767, -32768, 12345, -22222, 16384, -16384)
        val floats = FloatArray(shorts.size) { shorts[it] / 32768.0f }
        val roundTripped = runFloatToPcm16(floats) { false }
        assertEquals(shorts.toList(), roundTripped.toList())
    }

    @Test
    fun tailBridgeClampsOvershootInsteadOfWrapping() {
        val floats = floatArrayOf(2.0f, -2.0f, 1.0f, -1.0f)
        val shorts = runFloatToPcm16(floats) { false }
        assertEquals(listOf(32767.toShort(), (-32768).toShort(), 32767.toShort(), (-32768).toShort()), shorts.toList())
    }

    @Test
    fun tailBridgeDitherStaysWithinOneLsbAndVaries() {
        // 100.4 LSB in float: undithered rounding always lands on 100; TPDF must spread the
        // result over 99..101 without ever straying further, and must actually vary.
        val value = 100.4f / 32768.0f
        val floats = FloatArray(4_096) { value }
        val shorts = runFloatToPcm16(floats) { true }
        assertTrue(shorts.all { it in 99..101 }, "dithered samples strayed: ${shorts.toSet()}")
        assertTrue(shorts.toSet().size > 1, "same fractional input produced a constant output — dither not applied")
        // Mean stays unbiased at the true value (within a generous bound for 4096 samples).
        val mean = shorts.map { it.toDouble() }.average()
        assertTrue(mean in 99.4..101.4, "dithered mean drifted: $mean")
    }

    @Test
    fun tailBridgePassesPcm16ThroughWhenStandalone() {
        val processor = Float32TailBridgeAudioProcessor(ditherEnabled = { true })
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)
        processor.flush()
        val shorts = shortArrayOf(7, -9, 300)
        val input = ByteBuffer.allocateDirect(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        shorts.forEach { input.putShort(it) }
        input.flip()
        processor.queueInput(input)
        val out = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        shorts.indices.forEach { i -> assertEquals(shorts[i], out.short, "sample $i") }
    }

    @Test
    fun tailBridgeOutputFloatPassesFloatIdentity() {
        // #547 Phase 3: with outputFloat the tail emits Float32 untouched — no
        // quantization, no dither (even with the dither supplier on), overs included.
        val processor = Float32TailBridgeAudioProcessor(ditherEnabled = { true }, outputFloat = true)
        val configured = processor.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, configured.encoding)
        processor.flush()
        val floats = floatArrayOf(0.25f, -0.5f, 1.8f, -1.8f, 0.000030518f)
        val input = ByteBuffer.allocateDirect(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        floats.forEach { input.putFloat(it) }
        input.flip()
        processor.queueInput(input)
        val out = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        floats.indices.forEach { i -> assertEquals(floats[i], out.float, "sample $i") }
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
    }
}