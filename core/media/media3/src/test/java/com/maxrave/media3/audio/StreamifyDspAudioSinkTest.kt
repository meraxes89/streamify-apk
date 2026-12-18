package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@UnstableApi
class StreamifyDspAudioSinkTest {
    private class FakeDelegateSink(
        var maxBytesPerWrite: Int = Int.MAX_VALUE,
    ) {
        val written = mutableListOf<Byte>()
        var configuredConfig: AudioSink.AudioSinkConfig? = null
        var eosCalls = 0
        var flushCalls = 0
        var resetCalls = 0
        var delegateHasPending = false

        val sink: AudioSink =
            Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "configure" -> {
                        configuredConfig = args[0] as AudioSink.AudioSinkConfig
                        null
                    }
                    "handleBuffer" -> {
                        val buf = args[0] as ByteBuffer
                        val toRead = minOf(buf.remaining(), maxBytesPerWrite)
                        repeat(toRead) { written += buf.get() }
                        if (!buf.hasRemaining()) {
                            true
                        } else {
                            false
                        }
                    }
                    "playToEndOfStream" -> {
                        eosCalls++
                        null
                    }
                    "hasPendingData" -> delegateHasPending
                    "flush" -> {
                        flushCalls++
                        null
                    }
                    "reset" -> {
                        resetCalls++
                        null
                    }
                    else -> defaultReturn(method.returnType)
                }
            } as AudioSink

        private fun defaultReturn(type: Class<*>): Any? =
            when (type) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
    }

    /** Minimal PCM16 passthrough processor that appends a fixed tail when EOS is queued. */
    private class TailAppendingProcessor(
        private val tailBytes: ByteArray,
    ) : AudioProcessor {
        private var configured = AudioProcessor.AudioFormat.NOT_SET
        private var currentOutput: ByteBuffer = AudioProcessor.EMPTY_BUFFER
        private var inputEnded = false
        private var tailQueued = false
        var eosQueuedCount = 0

        override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            configured = inputAudioFormat
            return inputAudioFormat
        }

        override fun isActive(): Boolean = configured != AudioProcessor.AudioFormat.NOT_SET

        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val copy = ByteBuffer.allocate(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
            copy.put(inputBuffer)
            copy.flip()
            currentOutput = copy
        }

        override fun queueEndOfStream() {
            inputEnded = true
            eosQueuedCount++
            if (!tailQueued && tailBytes.isNotEmpty()) {
                tailQueued = true
                currentOutput = ByteBuffer.wrap(tailBytes.copyOf()).order(ByteOrder.nativeOrder())
            }
        }

        override fun getOutput(): ByteBuffer = currentOutput

        override fun isEnded(): Boolean = inputEnded && !currentOutput.hasRemaining()

        override fun flush() {
            currentOutput = AudioProcessor.EMPTY_BUFFER
            inputEnded = false
            tailQueued = false
        }

        override fun reset() {
            flush()
            configured = AudioProcessor.AudioFormat.NOT_SET
            eosQueuedCount = 0
        }
    }

    private fun pcm16Config(
        sampleRate: Int = 44_100,
        channels: Int = 2,
        bufferSizeOverride: Int = 8192,
    ): AudioSink.AudioSinkConfig =
        AudioSink.AudioSinkConfig
            .Builder(
                Format
                    .Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setPcmEncoding(C.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelCount(channels)
                    .build(),
            ).setPreferredBufferSizeOverride(bufferSizeOverride)
            .build()

    @Test
    fun configureUpdatesDelegateConfigAndGatesTelemetryDynamically() {
        val fake = FakeDelegateSink()
        var audible = false
        val reported = mutableListOf<Format>()
        val proc = TailAppendingProcessor(byteArrayOf())
        val sink =
            StreamifyDspAudioSink(
                delegate = fake.sink,
                processors = arrayOf(proc),
                isAudible = { audible },
                onOutputFormatConfigured = { reported += it },
            )

        val config = pcm16Config(sampleRate = 44_100, bufferSizeOverride = 4096)
        sink.configure(config)
        assertEquals(0, reported.size)
        assertEquals(4096, fake.configuredConfig?.preferredBufferSizeOverride)
        assertEquals(44_100, fake.configuredConfig?.format?.sampleRate)

        audible = true
        sink.configure(pcm16Config(sampleRate = 48_000, bufferSizeOverride = 9600))
        assertEquals(1, reported.size)
        assertEquals(48_000, reported.single().sampleRate)
        assertEquals(9600, fake.configuredConfig?.preferredBufferSizeOverride)
    }

    @Test
    fun partialWriteRetainsPendingBytesWithoutLossOrDuplication() {
        val fake = FakeDelegateSink(maxBytesPerWrite = 2)
        val proc = TailAppendingProcessor(byteArrayOf())
        val sink = StreamifyDspAudioSink(delegate = fake.sink, processors = arrayOf(proc))
        sink.configure(pcm16Config())

        val first = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        assertFalse(sink.handleBuffer(first, presentationTimeUs = 10_000L, encodedAccessUnitCount = 1))
        assertTrue(sink.hasPendingData())
        assertContentEquals(byteArrayOf(1, 2), fake.written.toByteArray())

        // Retry with full acceptance: drains retained bytes [3, 4] first, then accepts [5, 6].
        fake.maxBytesPerWrite = Int.MAX_VALUE
        val second = ByteBuffer.wrap(byteArrayOf(5, 6))
        assertTrue(sink.handleBuffer(second, presentationTimeUs = 20_000L, encodedAccessUnitCount = 1))
        assertFalse(sink.hasPendingData())
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6), fake.written.toByteArray())
    }

    @Test
    fun playToEndOfStreamFlushesProcessorTailBeforeNotifyingDelegate() {
        val tail = byteArrayOf(9, 10, 11, 12)
        val fake = FakeDelegateSink(maxBytesPerWrite = 2)
        val proc = TailAppendingProcessor(tail)
        val sink = StreamifyDspAudioSink(delegate = fake.sink, processors = arrayOf(proc))
        sink.configure(pcm16Config())

        // First EOS call queues EOS, writes half the tail, and stops before delegate EOS.
        sink.playToEndOfStream()
        assertEquals(1, proc.eosQueuedCount)
        assertEquals(0, fake.eosCalls)
        assertTrue(sink.hasPendingData())
        assertContentEquals(byteArrayOf(9, 10), fake.written.toByteArray())

        // Second EOS call finishes draining the tail and then forwards EOS to delegate.
        fake.maxBytesPerWrite = Int.MAX_VALUE
        sink.playToEndOfStream()
        assertEquals(1, proc.eosQueuedCount)
        assertEquals(1, fake.eosCalls)
        assertFalse(sink.hasPendingData())
        assertContentEquals(tail, fake.written.toByteArray())
    }

    @Test
    fun pendingSinkBufferRetainsExactInstanceUntilCleared() {
        val pending = PendingSinkBuffer()
        assertFalse(pending.hasPending())

        val buf = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        pending.store(buf, timeUs = 42_000L, accessUnitCount = 1)
        assertTrue(pending.hasPending())
        assertSame(buf, pending.buffer)
        assertEquals(42_000L, pending.presentationTimeUs)
        assertEquals(1, pending.encodedAccessUnitCount)

        buf.position(buf.limit())
        assertFalse(pending.hasPending())

        pending.clear()
        assertFalse(pending.hasPending())
        assertEquals(0, pending.encodedAccessUnitCount)
    }
}
