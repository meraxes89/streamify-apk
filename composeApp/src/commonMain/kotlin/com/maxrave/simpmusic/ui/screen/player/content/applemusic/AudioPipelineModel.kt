package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_16BIT
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_24BIT_PACKED
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_32BIT
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_FLOAT
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.AudioPipelineInfo
import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.ActivePlaybackQuality
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Every user-visible word the pipeline dialog needs, resolved by the composable layer and
 * handed to the pure builder below. Keeping localization on this side of the boundary is
 * what makes [buildPipelineModel] testable without a Compose runtime: the builder decides
 * *which* rows exist and what their values say, the dialog only supplies the language.
 */
internal data class PipelineLabels(
    val trackInfo: String,
    val decoder: String,
    val resampler: String,
    val dsp: String,
    val outputDevice: String,
    val castOutput: String,
    val cast: String,
    val source: String,
    val format: String,
    val bitrate: String,
    val sampleRate: String,
    val channels: String,
    val decoderName: String,
    val inputCodec: String,
    val ioRate: String,
    val type: String,
    val quality: String,
    val pcmFormat: String,
    val loudnessNormalization: String,
    val equalizer: String,
    val volumeBoost: String,
    val eightD: String,
    val echo: String,
    val reverb: String,
    val buffers: String,
    val bitExact: String,
    val deviceName: String,
    val route: String,
    val audioTrack: String,
    val systemMixer: String,
    val usbCapability: String,
    val bluetoothProfile: String,
    val codec: String,
    val codecSampleRate: String,
    val codecBitDepth: String,
    val codecBitrate: String,
    val mono: String,
    val stereo: String,
    val none: String,
    val passthrough: String,
    val resampled: String,
    val off: String,
    val active: String,
    val flat: String,
    val system: String,
    val frames: String,
    val systemManaged: String,
    val unknown: String,
    val remotePlayback: String,
    val remoteBypass: String,
    val activeStream: String = "Playing now",
)

/** One labeled fact in a stage. Both sides are final strings — the builder already localized. */
internal data class PipelineRowUi(
    val label: String,
    val value: String,
)

/** Which glyph opens a stage; mapped to `SimpIcons` by the dialog so this file stays UI-free. */
internal enum class PipelineStageIcon {
    TRACK,
    DECODER,
    RESAMPLER,
    DSP,
    OUTPUT,
    CAST,
}

internal data class PipelineStageUi(
    val title: String,
    val icon: PipelineStageIcon,
    val rows: List<PipelineRowUi>,
)

/**
 * Why the samples are not integer-exact end to end, in the order the chain meets them.
 * [detail] carries the already-formatted evidence for the kinds that name it (the resample
 * rates, the Bluetooth codec); the dialog turns the kind into localized words.
 */
internal data class PipelineVerdictUi(
    val kind: Kind,
    val detail: String? = null,
) {
    enum class Kind {
        LOUDNESS,
        EQUALIZER,
        VOLUME_BOOST,
        ECHO,
        REVERB,
        EIGHT_D,
        RESAMPLED,
        BLUETOOTH_LOSSY,
        CLEAN,
        CAST_REMOTE,
    }
}

internal data class PipelineUiModel(
    val stages: List<PipelineStageUi>,
    val verdict: PipelineVerdictUi,
)

/**
 * Everything the builder is allowed to know, pre-resolved by the dialog: the live chain
 * from the player, the served format row, the extract source, the Cast state, the output's
 * display names (already localized, kind fallback applied), and the DSP switches. Nothing
 * here is a flow or a composable read — the dialog snapshots state into this per frame of
 * the dialog's own recomposition, never per audio frame.
 */
internal data class AudioPipelineInputs(
    val pipeline: AudioPipelineInfo?,
    val format: NewFormatEntity?,
    val extractSource: String?,
    /** Live engine quality (ADR-028): what is actually playing, beside the catalog row above. */
    val activeQuality: ActivePlaybackQuality? = null,
    val isCasting: Boolean,
    val castDeviceName: String?,
    val deviceDisplayName: String?,
    val routeDisplayName: String?,
    val normalizeEnabled: Boolean,
    val equalizerEnabled: Boolean,
    val equalizerIsSystem: Boolean,
    val volumeBoostEnabled: Boolean,
    val volumeBoostPercent: Int,
    val echoEnabled: Boolean,
    val reverbEnabled: Boolean,
    val eightDEnabled: Boolean,
    val eightDAvailable: Boolean,
) {
    val loudnessDb: Float? get() = format?.loudnessDb
    val volumeBoostActive: Boolean get() = volumeBoostEnabled && volumeBoostPercent > 100
    val eightDActive: Boolean get() = eightDEnabled && eightDAvailable
}

private const val PIPELINE_DASH = "—"

/**
 * The whole dialog model in one pure pass: five stages for local playback (three for Cast,
 * where the decoder-to-output chain simply does not exist on this device), and the
 * signal-integrity verdict. Missing facts render as a dash rather than omitted rows, the
 * same way the reference dialog does — except the conditional Bluetooth/USB/mixer rows,
 * which only exist when their route is in force.
 */
internal fun buildPipelineModel(
    inputs: AudioPipelineInputs,
    labels: PipelineLabels,
): PipelineUiModel {
    val pipeline = inputs.pipeline
    val format = inputs.format

    val inputMime = pipeline?.inputMimeType ?: format?.mimeType
    // The container comes from the format's own MIME when the pipeline reported none:
    // ExoPlayer's sample MIME is the elementary stream (audio/mp4a-latm), which names the
    // codec but never the container the samples arrived in.
    val containerMime = pipeline?.inputContainerMimeType ?: format?.mimeType
    val inputCodecs = pipeline?.inputCodecs ?: format?.codecs
    // Positive figures only (#551): ExoPlayer reports NO_VALUE (-1) for a bitrate
    // it never measured, and a row written with unknown bitrate carries null —
    // either way the dialog shows the dash rather than a fabricated "0 kbps".
    val inputBitrateBps = (pipeline?.inputBitrateBps ?: format?.bitrate)?.takeIf { it > 0 }
    val inputSampleRateHz = pipeline?.inputSampleRateHz ?: format?.sampleRate
    val inputChannels = pipeline?.inputChannelCount

    val trackStage =
        PipelineStageUi(
            title = labels.trackInfo,
            icon = PipelineStageIcon.TRACK,
            rows =
                buildList {
                    add(PipelineRowUi(labels.source, inputs.extractSource?.takeIf { it.isNotBlank() } ?: labels.unknown))
                    // ADR-028 parity: what the engine is actually playing, beside
                    // the catalog row — the two disagree after an aborted swap.
                    inputs.activeQuality?.let { active ->
                        add(PipelineRowUi(labels.activeStream, activeQualityLabel(active)))
                    }
                    add(PipelineRowUi(labels.format, formatLabel(inputMime, inputCodecs, containerMime) ?: PIPELINE_DASH))
                    add(PipelineRowUi(labels.bitrate, inputBitrateBps?.let { "${it.kbpsRound()} kbps" } ?: PIPELINE_DASH))
                    add(PipelineRowUi(labels.sampleRate, inputSampleRateHz?.let { rateText(it) } ?: PIPELINE_DASH))
                    add(PipelineRowUi(labels.channels, channelsLabel(inputChannels, labels) ?: PIPELINE_DASH))
                },
        )

    if (inputs.isCasting) {
        return PipelineUiModel(
            stages =
                listOf(
                    trackStage,
                    PipelineStageUi(
                        title = labels.castOutput,
                        icon = PipelineStageIcon.CAST,
                        rows =
                            listOf(
                                PipelineRowUi(labels.deviceName, inputs.castDeviceName?.takeIf { it.isNotBlank() } ?: PIPELINE_DASH),
                                PipelineRowUi(labels.route, labels.cast),
                                PipelineRowUi(labels.remotePlayback, labels.remoteBypass),
                            ),
                    ),
                ),
            verdict = PipelineVerdictUi(PipelineVerdictUi.Kind.CAST_REMOTE),
        )
    }

    val trackEncodingLabel = pipeline?.audioTrackEncoding?.let { encodingLabel(it) }
    val trackRateHz = pipeline?.audioTrackSampleRateHz
    val outRateText = trackRateHz?.let { rateText(it) }
    val ioRateText =
        when {
            inputSampleRateHz != null && outRateText != null -> "${rateText(inputSampleRateHz)} → $outRateText"
            inputSampleRateHz != null -> "${rateText(inputSampleRateHz)} → $PIPELINE_DASH"
            outRateText != null -> "$PIPELINE_DASH → $outRateText"
            else -> PIPELINE_DASH
        }
    val isPassthrough =
        inputSampleRateHz != null && trackRateHz != null && inputSampleRateHz == trackRateHz

    val decoderStage =
        PipelineStageUi(
            title = labels.decoder,
            icon = PipelineStageIcon.DECODER,
            rows =
                listOf(
                    PipelineRowUi(labels.decoderName, pipeline?.decoderName?.takeIf { it.isNotBlank() } ?: PIPELINE_DASH),
                    PipelineRowUi(labels.inputCodec, codecLabel(inputMime, inputCodecs) ?: PIPELINE_DASH),
                ),
        )

    val resamplerStage =
        PipelineStageUi(
            title = labels.resampler,
            icon = PipelineStageIcon.RESAMPLER,
            rows =
                listOf(
                    PipelineRowUi(labels.ioRate, ioRateText),
                    PipelineRowUi(
                        labels.type,
                        if (inputSampleRateHz == null ||
                            trackRateHz == null
                        ) {
                            PIPELINE_DASH
                        } else if (isPassthrough) {
                            labels.none
                        } else {
                            labels.resampled
                        },
                    ),
                    PipelineRowUi(
                        labels.quality,
                        if (inputSampleRateHz == null ||
                            trackRateHz == null
                        ) {
                            PIPELINE_DASH
                        } else if (isPassthrough) {
                            labels.passthrough
                        } else {
                            labels.resampled
                        },
                    ),
                ),
        )

    val verdict = pipelineVerdict(inputs, pipeline, ioRateText)

    val buffersLabelValue =
        pipeline?.let { info ->
            val frames = info.audioTrackBufferFrames()
            val ms = info.audioTrackBufferDurationMs()
            if (frames != null && ms != null) "${ms}ms · $frames ${labels.frames}" else PIPELINE_DASH
        } ?: PIPELINE_DASH

    val dspStage =
        PipelineStageUi(
            title = labels.dsp,
            icon = PipelineStageIcon.DSP,
            rows =
                listOf(
                    // Internal chain encoding when the backend runs bridged float DSP
                    // under a PCM16 track (#549 review): the DSP stage is Float32 even
                    // when the AudioTrack below it is PCM16.
                    PipelineRowUi(
                        labels.pcmFormat,
                        pipeline?.dspPcmEncoding?.let { encodingLabel(it) } ?: trackEncodingLabel ?: PIPELINE_DASH,
                    ),
                    PipelineRowUi(labels.sampleRate, outRateText ?: PIPELINE_DASH),
                    PipelineRowUi(labels.loudnessNormalization, loudnessGainLabel(inputs, labels)),
                    PipelineRowUi(
                        labels.equalizer,
                        when {
                            !inputs.equalizerEnabled -> labels.flat
                            inputs.equalizerIsSystem -> labels.system
                            else -> labels.active
                        },
                    ),
                    PipelineRowUi(labels.volumeBoost, if (inputs.volumeBoostActive) "${inputs.volumeBoostPercent}%" else labels.off),
                    PipelineRowUi(labels.eightD, if (inputs.eightDActive) labels.active else labels.off),
                    PipelineRowUi(labels.echo, if (inputs.echoEnabled) labels.active else labels.off),
                    PipelineRowUi(labels.reverb, if (inputs.reverbEnabled) labels.active else labels.off),
                    PipelineRowUi(labels.buffers, buffersLabelValue),
                ),
        )

    val outputRows =
        mutableListOf(
            PipelineRowUi(labels.deviceName, inputs.deviceDisplayName?.takeIf { it.isNotBlank() } ?: PIPELINE_DASH),
            PipelineRowUi(labels.route, inputs.routeDisplayName?.takeIf { it.isNotBlank() } ?: PIPELINE_DASH),
            PipelineRowUi(
                labels.audioTrack,
                audioTrackLabel(trackEncodingLabel, outRateText),
            ),
        )
    pipeline?.systemMixerSampleRateHz?.let { mixerHz ->
        outputRows += PipelineRowUi(labels.systemMixer, "AudioFlinger ${rateText(mixerHz)}")
    }
    if (pipeline?.routeKind == AudioOutputKind.USB && pipeline.hasUsbCapabilities()) {
        outputRows += PipelineRowUi(labels.usbCapability, usbCapabilityLabel(pipeline))
    }
    if (pipeline?.routeKind == AudioOutputKind.BLUETOOTH) {
        // Profile comes from the device type (A2DP vs LE Audio) — never guessed from the
        // route kind, which covers both families.
        pipeline.bluetoothProfile?.let { outputRows += PipelineRowUi(labels.bluetoothProfile, it) }
        outputRows += PipelineRowUi(labels.codec, pipeline.bluetoothCodecName?.takeIf { it.isNotBlank() } ?: labels.systemManaged)
        pipeline.bluetoothSampleRateHz?.let { outputRows += PipelineRowUi(labels.codecSampleRate, rateText(it)) }
        pipeline.bluetoothBitDepth?.let { outputRows += PipelineRowUi(labels.codecBitDepth, "$it-bit") }
        pipeline.bluetoothBitrateKbps?.let { outputRows += PipelineRowUi(labels.codecBitrate, "$it kbps") }
    }

    val outputStage =
        PipelineStageUi(
            title = labels.outputDevice,
            icon = PipelineStageIcon.OUTPUT,
            rows = outputRows,
        )

    return PipelineUiModel(
        stages = listOf(trackStage, decoderStage, resamplerStage, dspStage, outputStage),
        verdict = verdict,
    )
}

/**
 * Signal-integrity verdict in chain order: every stage that alters samples names itself,
 * loudness first (it meets the samples first in Streamify's graph, ahead of EQ), then the
 * DSP switches, then the resample, then a lossy Bluetooth re-encode. `CLEAN` only claims
 * the samples survive *this app* untouched — the Android mixer behind the AudioTrack may
 * still resample, and no public API can prove otherwise, so the dialog words it that way.
 */
internal fun pipelineVerdict(
    inputs: AudioPipelineInputs,
    pipeline: AudioPipelineInfo?,
    ioRateText: String,
): PipelineVerdictUi =
    when {
        inputs.normalizeEnabled && inputs.loudnessDb != null -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.LOUDNESS)
        }
        inputs.equalizerEnabled -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.EQUALIZER)
        }
        inputs.volumeBoostActive -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.VOLUME_BOOST)
        }
        inputs.echoEnabled -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.ECHO)
        }
        inputs.reverbEnabled -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.REVERB)
        }
        inputs.eightDActive -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.EIGHT_D)
        }
        pipeline?.isResampled == true -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.RESAMPLED, detail = ioRateText)
        }
        pipeline?.routeKind == AudioOutputKind.BLUETOOTH && !pipeline.isLosslessBluetoothCodec() -> {
            PipelineVerdictUi(
                PipelineVerdictUi.Kind.BLUETOOTH_LOSSY,
                detail = pipeline.bluetoothCodecName?.takeIf { it.isNotBlank() },
            )
        }
        else -> {
            PipelineVerdictUi(PipelineVerdictUi.Kind.CLEAN)
        }
    }

/** aptX Lossless is the one bit-exact A2DP codec; anything else on a Bluetooth route re-encodes. */
private fun AudioPipelineInfo.isLosslessBluetoothCodec(): Boolean = bluetoothCodecName?.lowercase()?.contains("lossless") == true

private fun AudioPipelineInfo.hasUsbCapabilities(): Boolean = deviceSampleRatesHz.isNotEmpty() || deviceEncodings.isNotEmpty()

/** "AAC · 44.1 kHz → Float32 · 48 kHz" — the sheet row's live one-line summary, or null. */
internal fun AudioPipelineInfo.summaryLabel(): String? {
    val left =
        listOfNotNull(
            codecLabel(inputMimeType, inputCodecs),
            inputSampleRateHz?.let { rateText(it) },
        ).joinToString(" · ")
    val right =
        listOfNotNull(
            audioTrackEncoding?.let { encodingLabel(it) },
            audioTrackSampleRateHz?.let { rateText(it) },
        ).joinToString(" · ")
    return when {
        left.isNotBlank() && right.isNotBlank() -> "$left → $right"
        left.isNotBlank() -> left
        right.isNotBlank() -> right
        else -> null
    }
}

/** 44100 → "44.1 kHz", 48000 → "48 kHz", 2822400 → "2.8224 MHz". Non-positive → dash. */
internal fun rateText(hz: Int): String {
    if (hz <= 0) return PIPELINE_DASH
    if (hz >= 1_000_000) {
        // Hundredths of a MHz would lose real rates (176.4k is below this branch; DSD rates
        // are not), so carry four trimmed decimals of the MHz figure via integer math.
        val scaled = (hz.toLong() * 10_000L / 1_000_000L).toInt()
        val whole = scaled / 10_000
        val frac = (scaled % 10_000).toString().padStart(4, '0').trimEnd('0')
        return if (frac.isEmpty()) "$whole MHz" else "$whole.$frac MHz"
    }
    val tenths = (hz + 50) / 100
    return if (tenths % 10 == 0) "${tenths / 10} kHz" else "${tenths / 10}.${tenths % 10} kHz"
}

/** Codec display name from the structured codecs string, falling back to the mime subtype. */
internal fun codecLabel(
    mimeType: String?,
    codecs: String?,
): String? {
    val codecKey = codecs?.lowercase().orEmpty()
    when {
        codecKey.contains("opus") -> return "Opus"
        codecKey.contains("mp4a") -> return "AAC"
        codecKey.contains("flac") -> return "FLAC"
        codecKey.contains("vorbis") -> return "Vorbis"
        codecKey.contains("ac-3") || codecKey.contains("ec-3") -> return "Dolby"
        codecKey.contains("mp3") -> return "MP3"
    }
    // Elementary-stream MIMEs name the codec directly when no codecs string arrived.
    val mimeKey = mimeType?.lowercase().orEmpty()
    when {
        mimeKey.contains("mp4a") -> return "AAC"
        mimeKey.contains("opus") -> return "Opus"
        mimeKey.contains("flac") -> return "FLAC"
        mimeKey.contains("mpeg") -> return "MP3"
    }
    val subtype = mimeType?.substringAfter('/', "")?.substringBefore(';')?.trim()
    return subtype?.takeIf { it.isNotBlank() }?.uppercase()
}

/** Container display name from the mime subtype ("M4A" for mp4 audio), or null when unknown. */
internal fun containerLabel(mimeType: String?): String? =
    when (
        mimeType
            ?.substringAfter('/', "")
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
    ) {
        "mp4" -> "M4A"
        "webm" -> "WebM"
        "mpeg" -> "MP3"
        "ogg" -> "Ogg"
        "flac" -> "FLAC"
        "wav", "x-wav", "wave" -> "WAV"
        "aac" -> "AAC"
        else -> null
    }

/** "JioSaavn · 320 kbps" for the live engine quality (ADR-028); bitrate omitted when unverified. */
internal fun activeQualityLabel(active: ActivePlaybackQuality): String {
    val source =
        when (active.source) {
            ActiveAudioSource.YOUTUBE -> "YouTube"
            ActiveAudioSource.SAAVN -> "JioSaavn"
            ActiveAudioSource.LOCAL_DOWNLOAD -> "Download"
            ActiveAudioSource.UNKNOWN -> "Unknown"
        }
    val bitrate = active.verifiedBitrateBps?.takeIf { it > 0 }?.let { " · ${it.kbpsRound()} kbps" }.orEmpty()
    return source + bitrate
}

/** "AAC (M4A)" when both halves are known, the known half alone otherwise, null when neither. */
internal fun formatLabel(
    mimeType: String?,
    codecs: String?,
    containerMimeType: String? = mimeType,
): String? {
    val codec = codecLabel(mimeType, codecs)
    val container = containerLabel(containerMimeType)
    return when {
        codec != null && container != null -> "$codec ($container)"
        codec != null -> codec
        else -> container
    }
}

/** Display name for a raw `ENCODING_*` value (see domain `AUDIO_ENCODING_*` constants). */
internal fun encodingLabel(encoding: Int): String? =
    when (encoding) {
        AUDIO_ENCODING_PCM_FLOAT -> "Float32"
        AUDIO_ENCODING_PCM_32BIT -> "PCM32"
        AUDIO_ENCODING_PCM_24BIT_PACKED -> "PCM24"
        AUDIO_ENCODING_PCM_16BIT -> "PCM16"
        3 -> "PCM8" // android.media.AudioFormat.ENCODING_PCM_8BIT
        else -> null
    }

private fun audioTrackLabel(
    encodingLabel: String?,
    rateLabel: String?,
): String =
    when {
        encodingLabel != null && rateLabel != null -> "$encodingLabel / $rateLabel"
        encodingLabel != null -> encodingLabel
        rateLabel != null -> rateLabel
        else -> PIPELINE_DASH
    }

private fun channelsLabel(
    channels: Int?,
    labels: PipelineLabels,
): String? =
    when (channels) {
        null, 0 -> null
        1 -> labels.mono
        2 -> labels.stereo
        else -> channels.toString()
    }

/**
 * The gain loudness normalization is applying, formatted like the reference dialog's
 * `%+.1f dB` without `String.format` (unavailable with locale control in commonMain):
 * YouTube's `loudnessDb` is the correction's inverse, so the applied gain is its negation.
 */
private fun loudnessGainLabel(
    inputs: AudioPipelineInputs,
    labels: PipelineLabels,
): String {
    if (!inputs.normalizeEnabled) return labels.off
    val loudnessDb = inputs.loudnessDb ?: return PIPELINE_DASH
    val appliedTenths = (abs(loudnessDb) * 10f).roundToInt()
    if (appliedTenths == 0) return "0.0 dB"
    val sign = if (loudnessDb <= 0f) "+" else "-"
    return "$sign${appliedTenths / 10}.${appliedTenths % 10} dB"
}

private fun usbCapabilityLabel(pipeline: AudioPipelineInfo): String {
    val encodings =
        pipeline.deviceEncodings.mapNotNull { encodingLabel(it) }.distinct()
    val rates =
        pipeline.deviceSampleRatesHz
            .distinct()
            .sorted()
            .map { rateText(it) }
    return listOfNotNull(
        encodings.takeIf { it.isNotEmpty() }?.joinToString(" · "),
        rates.takeIf { it.isNotEmpty() }?.joinToString(", "),
    ).joinToString(" · ")
}

private fun Int.kbpsRound(): Int = (this / 1000.0).roundToInt()