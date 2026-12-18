package com.maxrave.domain.data.player

/**
 * One snapshot of the live signal chain behind the track that is playing now: what the
 * decoder was handed, what the decoder produced, what the AudioTrack was opened with, and
 * where the sound leaves the phone. The Audio Pipeline dialog (issue #543) renders this
 * merged with the stream's own format row and the user's DSP preferences; this type carries
 * only what a player backend can observe about its own output, so every field is nullable
 * and null means "not reported" — never a guess.
 *
 * [audioTrackEncoding] and [deviceEncodings] hold raw `android.media.AudioFormat`
 * `ENCODING_*` values on Android (see the `AUDIO_ENCODING_*` constants below); a backend on
 * another platform fills them only when it has an encoding to name. [deviceSampleRatesHz]
 * and [deviceEncodings] are the active output's advertised capabilities with the platform's
 * "any" marker (0) already dropped by the producer.
 */
data class AudioPipelineInfo(
    // Decoder input, as the format arrived. [inputMimeType] is the elementary sample MIME
    // ExoPlayer reports (audio/mp4a-latm, audio/opus); [inputContainerMimeType] is the
    // container the samples arrived in (audio/mp4, audio/webm) — the two diverge on most
    // real streams, so both are kept.
    val inputMimeType: String? = null,
    val inputContainerMimeType: String? = null,
    val inputCodecs: String? = null,
    val inputBitrateBps: Int? = null,
    val inputSampleRateHz: Int? = null,
    val inputChannelCount: Int? = null,
    // Decoder.
    val decoderName: String? = null,
    // AudioTrack as opened.
    val audioTrackEncoding: Int? = null,
    /**
     * Sample encoding of the internal DSP chain itself, when the backend runs its stages
     * in a different format than the track it opens — e.g. Streamify's Float32 bridges
     * (#547) encode to a PCM16 track on phone routes, so the DSP stage is Float32 while
     * the AudioTrack is PCM16. Null when the backend makes no such distinction (the
     * dialog then reports the track encoding for both stages).
     */
    val dspPcmEncoding: Int? = null,
    val audioTrackSampleRateHz: Int? = null,
    val audioTrackBufferSizeBytes: Int? = null,
    // Output device and the system mixer behind it.
    val deviceName: String? = null,
    val routeKind: AudioOutputKind? = null,
    val deviceSampleRatesHz: List<Int> = emptyList(),
    val deviceEncodings: List<Int> = emptyList(),
    val systemMixerSampleRateHz: Int? = null,
    // Bluetooth transport in force on a Bluetooth route ("A2DP", "LE Audio"), as resolved
    // from the output device type — a route kind alone cannot tell classic A2DP from LE
    // Audio, and calling LE Audio earbuds "A2DP" would mislabel them. Null off Bluetooth.
    val bluetoothProfile: String? = null,
    // Bluetooth codec in force on an A2DP route, when the platform reports one. All null
    // means "system managed" — the codec is negotiated below the app and not exposed.
    val bluetoothCodecName: String? = null,
    val bluetoothSampleRateHz: Int? = null,
    val bluetoothBitDepth: Int? = null,
    val bluetoothBitrateKbps: Int? = null,
) {
    /** The chain resampled somewhere between decoder input and AudioTrack. */
    val isResampled: Boolean
        get() =
            inputSampleRateHz != null &&
                audioTrackSampleRateHz != null &&
                inputSampleRateHz != audioTrackSampleRateHz

    /**
     * AudioTrack buffer size in frames, derived from the byte size the sink reported:
     * frames are bytes divided by bytes-per-sample × channels. Null when any input is
     * missing — a frame count computed from a guessed channel count would be a lie.
     */
    fun audioTrackBufferFrames(): Int? {
        val bytes = audioTrackBufferSizeBytes?.takeIf { it > 0 } ?: return null
        val channels = inputChannelCount?.takeIf { it > 0 } ?: return null
        val bytesPerFrame = audioTrackBytesPerSample(audioTrackEncoding) * channels
        return bytes / bytesPerFrame
    }

    /** AudioTrack buffer length in milliseconds, when both the frames and the rate are known. */
    fun audioTrackBufferDurationMs(): Int? {
        val frames = audioTrackBufferFrames() ?: return null
        val rate = audioTrackSampleRateHz?.takeIf { it > 0 } ?: return null
        return frames * 1000 / rate
    }
}

// Raw android.media.AudioFormat ENCODING_* values, mirrored so commonMain never imports
// Android. Only the PCM family is listed — anything else keeps the 2-byte default below
// only when a producer reports an encoding at all; unknown values are the producer's to
// interpret, this table just sizes the buffers Media3 opens for the known ones.
const val AUDIO_ENCODING_PCM_16BIT = 2
const val AUDIO_ENCODING_PCM_FLOAT = 4
const val AUDIO_ENCODING_PCM_32BIT = 5
const val AUDIO_ENCODING_PCM_24BIT_PACKED = 6

/** Bytes in one sample of [encoding]; 2 (16-bit) for PCM16 and for anything unlisted. */
fun audioTrackBytesPerSample(encoding: Int?): Int =
    when (encoding) {
        AUDIO_ENCODING_PCM_FLOAT, AUDIO_ENCODING_PCM_32BIT -> 4
        AUDIO_ENCODING_PCM_24BIT_PACKED -> 3
        else -> 2
    }