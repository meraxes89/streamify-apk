package com.maxrave.domain.data.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Merges per-player pipeline events into the one [AudioPipelineInfo] the UI reads.
 *
 * A backend with several player instances (a crossfade partner, precached handles) feeds
 * every instance's events in under its own [token]; events are always recorded against
 * their player, but only the current player's merged snapshot is published. Promoting a
 * player republishes its already-recorded events, so a precache that was decoded before
 * promotion shows its own facts immediately instead of the outgoing track's. Device,
 * mixer and Bluetooth facts are route-global rather than per-player, so they are stored
 * once and merged into whichever snapshot is published.
 *
 * Threading: the media3 adapter calls in on the players' application thread, the same
 * confinement every other adapter callback assumes. [token] is the player instance itself
 * and is compared by identity for "current" — players do not override equals.
 */
class AudioPipelineCollector {
    private val _info = MutableStateFlow<AudioPipelineInfo?>(null)

    /** The current player's merged chain, or null before any player is promoted. */
    val info: StateFlow<AudioPipelineInfo?> = _info.asStateFlow()

    private val byPlayer = mutableMapOf<Any, AudioPipelineInfo>()
    private var current: Any? = null

    private var deviceName: String? = null
    private var routeKind: AudioOutputKind? = null
    private var bluetoothProfile: String? = null
    private var deviceSampleRatesHz: List<Int> = emptyList()
    private var deviceEncodings: List<Int> = emptyList()
    private var systemMixerSampleRateHz: Int? = null

    private var bluetoothCodecName: String? = null
    private var bluetoothSampleRateHz: Int? = null
    private var bluetoothBitDepth: Int? = null
    private var bluetoothBitrateKbps: Int? = null

    /** Start recording [token]'s events. Idempotent; never disturbs recorded facts. */
    fun attach(
        token: Any,
        dspPcmEncoding: Int? = null,
    ) {
        val existing = byPlayer[token]
        byPlayer[token] =
            (existing ?: AudioPipelineInfo()).copy(
                dspPcmEncoding = dspPcmEncoding ?: existing?.dspPcmEncoding,
            )
    }

    /** Forget [token]. Detaching the current player unpublishes until the next promotion. */
    fun detach(token: Any) {
        byPlayer.remove(token)
        if (current === token) current = null
        publish()
    }

    /** Make [token] the published player, replaying whatever it already recorded. */
    fun promote(token: Any?) {
        current = token
        if (token != null) attach(token)
        publish()
    }

    /**
     * Stop publishing without forgetting anything — the local chain is idle while a Cast
     * receiver plays, so its last facts would be stale. Promotion after the session ends
     * republishes the same holder.
     */
    fun clearPublished() {
        _info.value = null
    }

    fun onInputFormat(
        token: Any,
        mimeType: String?,
        codecs: String?,
        bitrateBps: Int?,
        sampleRateHz: Int?,
        channelCount: Int?,
        containerMimeType: String? = null,
    ) {
        update(token) {
            it.copy(
                inputMimeType = mimeType?.takeIf { it.isNotBlank() } ?: it.inputMimeType,
                inputContainerMimeType =
                    containerMimeType?.takeIf { it.isNotBlank() } ?: it.inputContainerMimeType,
                inputCodecs = codecs?.takeIf { it.isNotBlank() } ?: it.inputCodecs,
                inputBitrateBps = bitrateBps ?: it.inputBitrateBps,
                inputSampleRateHz = sampleRateHz ?: it.inputSampleRateHz,
                inputChannelCount = channelCount ?: it.inputChannelCount,
            )
        }
    }

    fun onDecoderInitialized(
        token: Any,
        decoderName: String,
    ) {
        update(token) { it.copy(decoderName = decoderName.takeIf { name -> name.isNotBlank() } ?: it.decoderName) }
    }

    fun onAudioTrackInitialized(
        token: Any,
        encoding: Int?,
        sampleRateHz: Int?,
        bufferSizeBytes: Int?,
    ) {
        update(token) {
            it.copy(
                audioTrackEncoding = encoding ?: it.audioTrackEncoding,
                audioTrackSampleRateHz = sampleRateHz ?: it.audioTrackSampleRateHz,
                audioTrackBufferSizeBytes = bufferSizeBytes ?: it.audioTrackBufferSizeBytes,
            )
        }
    }

    /** Route-global facts: the active output, its capabilities, and the system mixer rate. */
    fun onDeviceChanged(
        deviceName: String?,
        routeKind: AudioOutputKind?,
        bluetoothProfile: String?,
        sampleRatesHz: List<Int>,
        encodings: List<Int>,
        systemMixerSampleRateHz: Int?,
    ) {
        this.deviceName = deviceName
        this.routeKind = routeKind
        this.bluetoothProfile = bluetoothProfile
        this.deviceSampleRatesHz = sampleRatesHz
        this.deviceEncodings = encodings
        this.systemMixerSampleRateHz = systemMixerSampleRateHz
        publish()
    }

    /** Bluetooth codec in force; all-null clears it back to "system managed". */
    fun onBluetoothChanged(
        codecName: String?,
        sampleRateHz: Int?,
        bitDepth: Int?,
        bitrateKbps: Int?,
    ) {
        bluetoothCodecName = codecName
        bluetoothSampleRateHz = sampleRateHz
        bluetoothBitDepth = bitDepth
        bluetoothBitrateKbps = bitrateKbps
        publish()
    }

    private fun update(
        token: Any,
        transform: (AudioPipelineInfo) -> AudioPipelineInfo,
    ) {
        val recorded = byPlayer[token] ?: return
        val next = transform(recorded)
        if (next != recorded) byPlayer[token] = next
        if (current === token) publish()
    }

    private fun publish() {
        val token =
            current ?: run {
                _info.value = null
                return
            }
        val recorded =
            byPlayer[token] ?: run {
                _info.value = null
                return
            }
        _info.value =
            recorded.copy(
                deviceName = deviceName,
                routeKind = routeKind,
                bluetoothProfile = bluetoothProfile,
                deviceSampleRatesHz = deviceSampleRatesHz,
                deviceEncodings = deviceEncodings,
                systemMixerSampleRateHz = systemMixerSampleRateHz,
                bluetoothCodecName = bluetoothCodecName,
                bluetoothSampleRateHz = bluetoothSampleRateHz,
                bluetoothBitDepth = bluetoothBitDepth,
                bluetoothBitrateKbps = bluetoothBitrateKbps,
            )
    }
}