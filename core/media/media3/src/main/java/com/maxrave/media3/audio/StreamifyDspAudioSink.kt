package com.maxrave.media3.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Pure buffer-retention helper for [StreamifyDspAudioSink] (ADR-032, mirrors BitChord's
 * `PrecisionAudioSink` partial-consumption contract): when [delegate] returns `false`, the
 * same processed buffer must be kept and re-offered on the next `handleBuffer` or
 * `playToEndOfStream` call.
 */
internal class PendingSinkBuffer {
    var buffer: ByteBuffer? = null
        private set
    var presentationTimeUs: Long = C.TIME_UNSET
        private set
    var encodedAccessUnitCount: Int = 0
        private set

    fun hasPending(): Boolean = buffer?.hasRemaining() == true

    fun store(
        output: ByteBuffer,
        timeUs: Long,
        accessUnitCount: Int,
    ) {
        buffer = output
        presentationTimeUs = timeUs
        encodedAccessUnitCount = accessUnitCount
    }

    fun clear() {
        buffer = null
        presentationTimeUs = C.TIME_UNSET
        encodedAccessUnitCount = 0
    }
}

/**
 * Upstream DSP [ForwardingAudioSink] (ADR-032, mirroring BitChord's `PrecisionAudioSink`).
 *
 * Runs Streamify's custom Float32/PCM [AudioProcessor] chain **before** [DefaultAudioSink],
 * leaving [DefaultAudioSink]'s own `DefaultAudioProcessorChain` completely stock (only
 * `SilenceSkippingAudioProcessor` and `SonicAudioProcessor`).
 *
 * - Uses Media3 1.11.1's [configure(AudioSink.AudioSinkConfig)] signature (the 3-arg overload
 *   is final on [ForwardingAudioSink] and unused by `MediaCodecAudioRenderer`).
 * - Partial consumption from [delegate] is handled by retaining the exact same output
 *   [ByteBuffer] inside [PendingSinkBuffer] until [delegate] accepts all remaining bytes.
 * - End-of-stream flushing drains every active processor (e.g. reverb tail, limiter/boost
 *   lookahead) via [playToEndOfStream] before notifying [delegate], and [hasPendingData]
 *   reports held/un-drained buffers accurately so the renderer does not discard them.
 * - Compressed/non-PCM formats pass straight through untouched.
 */
@UnstableApi
class StreamifyDspAudioSink(
    delegate: AudioSink,
    private val processors: Array<AudioProcessor>,
    private val isAudible: () -> Boolean = { true },
    private val onOutputFormatConfigured: ((Format) -> Unit)? = null,
) : ForwardingAudioSink(delegate) {
    private val activeProcessors = mutableListOf<AudioProcessor>()
    private val pending = PendingSinkBuffer()
    private var dspActive = false
    private var lastPresentationTimeUs: Long = 0L
    private var drainingEndOfStream = false
    private var eosDrainIndex = 0
    private var eosQueued = BooleanArray(0)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        resetDspState()
        val inputFormat = audioSinkConfig.format
        val pcmEncoding = inputFormat.pcmEncoding
        val isLinearPcm =
            pcmEncoding == C.ENCODING_PCM_16BIT || pcmEncoding == C.ENCODING_PCM_FLOAT
        if (!isLinearPcm || inputFormat.sampleRate <= 0 || inputFormat.channelCount <= 0) {
            super.configure(audioSinkConfig)
            return
        }

        var currentFormat =
            AudioProcessor.AudioFormat(
                inputFormat.sampleRate,
                inputFormat.channelCount,
                pcmEncoding,
            )
        for (processor in processors) {
            val out = processor.configure(currentFormat)
            if (processor.isActive && out != AudioProcessor.AudioFormat.NOT_SET) {
                activeProcessors += processor
                processor.flush()
                currentFormat = out
            }
        }

        dspActive = activeProcessors.isNotEmpty()
        eosQueued = BooleanArray(activeProcessors.size)
        val delegateFormat =
            if (dspActive) {
                inputFormat
                    .buildUpon()
                    .setPcmEncoding(currentFormat.encoding)
                    .setSampleRate(currentFormat.sampleRate)
                    .setChannelCount(currentFormat.channelCount)
                    .build()
            } else {
                inputFormat
            }
        if (isAudible()) {
            onOutputFormatConfigured?.invoke(delegateFormat)
        }
        val delegateConfig =
            if (dspActive) {
                AudioSink.AudioSinkConfig
                    .Builder(delegateFormat)
                    .setPreferredBufferSizeOverride(audioSinkConfig.preferredBufferSizeOverride)
                    .setOutputChannelMapping(audioSinkConfig.outputChannelMapping)
                    .setTimeline(audioSinkConfig.timeline)
                    .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                    .build()
            } else {
                audioSinkConfig
            }
        super.configure(delegateConfig)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (!dspActive) {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (!drainPending()) {
            return false
        }
        lastPresentationTimeUs = presentationTimeUs
        return processFromStage(
            startIndex = 0,
            inputBuffer = buffer,
            presentationTimeUs = presentationTimeUs,
            encodedAccessUnitCount = encodedAccessUnitCount,
        ) && !buffer.hasRemaining()
    }

    override fun playToEndOfStream() {
        if (!dspActive) {
            super.playToEndOfStream()
            return
        }
        if (!drainPending()) {
            return
        }
        if (!drainingEndOfStream) {
            drainingEndOfStream = true
            eosDrainIndex = 0
        }
        if (!drainEndOfStream()) {
            return
        }
        super.playToEndOfStream()
    }

    override fun hasPendingData(): Boolean =
        pending.hasPending() ||
            activeProcessors.any { it.output.hasRemaining() } ||
            super.hasPendingData()

    override fun flush() {
        pending.clear()
        drainingEndOfStream = false
        eosDrainIndex = 0
        eosQueued.fill(false)
        for (processor in activeProcessors) {
            processor.flush()
        }
        super.flush()
    }

    override fun reset() {
        resetDspState()
        for (processor in processors) {
            processor.reset()
        }
        super.reset()
    }

    private fun resetDspState() {
        pending.clear()
        activeProcessors.clear()
        dspActive = false
        lastPresentationTimeUs = 0L
        drainingEndOfStream = false
        eosDrainIndex = 0
        eosQueued = BooleanArray(0)
    }

    private fun drainPending(): Boolean {
        if (!pending.hasPending()) return true
        val retained = pending.buffer!!
        val consumed =
            super.handleBuffer(
                retained,
                pending.presentationTimeUs,
                pending.encodedAccessUnitCount,
            )
        if (!consumed || retained.hasRemaining()) {
            return false
        }
        pending.clear()
        return true
    }

    private fun processFromStage(
        startIndex: Int,
        inputBuffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        var stageBuffer = inputBuffer
        for (i in startIndex until activeProcessors.size) {
            val processor = activeProcessors[i]
            if (stageBuffer.hasRemaining()) {
                processor.queueInput(stageBuffer)
            }
            stageBuffer = processor.output
            if (!stageBuffer.hasRemaining()) {
                return true
            }
        }
        val consumed = super.handleBuffer(stageBuffer, presentationTimeUs, encodedAccessUnitCount)
        if (!consumed || stageBuffer.hasRemaining()) {
            pending.store(stageBuffer, presentationTimeUs, encodedAccessUnitCount)
            return false
        }
        return true
    }

    private fun drainEndOfStream(): Boolean {
        while (eosDrainIndex < activeProcessors.size) {
            val processor = activeProcessors[eosDrainIndex]
            if (!eosQueued[eosDrainIndex]) {
                processor.queueEndOfStream()
                eosQueued[eosDrainIndex] = true
            }
            val output = processor.output
            if (output.hasRemaining()) {
                val flushed =
                    processFromStage(
                        startIndex = eosDrainIndex + 1,
                        inputBuffer = output,
                        presentationTimeUs = lastPresentationTimeUs,
                        encodedAccessUnitCount = 1,
                    )
                if (!flushed) {
                    return false
                }
            }
            if (!processor.isEnded) {
                return false
            }
            eosDrainIndex++
        }
        return true
    }
}
