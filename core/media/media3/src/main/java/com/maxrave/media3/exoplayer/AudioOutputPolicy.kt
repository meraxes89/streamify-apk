package com.maxrave.media3.exoplayer

import com.maxrave.domain.data.player.AudioOutputKind

/**
 * Decides whether this player should open a Float32 AudioTrack (#547 Phase 3).
 *
 * Auto-policy only — Streamify has no user output-mode preference, so there is no
 * requested-mode gate: the route and what it advertises are the whole decision.
 *
 * - Built-in phone speaker (`DEVICE_SPEAKER`) never goes float: OEM speaker paths
 *   accept float tracks then convert in AudioFlinger, and on affected devices that
 *   combination has produced distortion. PCM16 there is also lossless for every
 *   source this app plays.
 * - A Bluetooth route whose negotiated codec carries more than 16 bits (LDAC /
 *   aptX HD at 24/32-bit, from `BluetoothCodecTracker`) always goes float: A2DP
 *   devices almost never list PCM_FLOAT in their encodings, and a 16-bit track would
 *   truncate the DSP'd float signal before the codec encoder ever sees it.
 * - Any other external route (USB, wired, HDMI) goes float only when the device
 *   advertises `ENCODING_PCM_FLOAT` in its `AudioDeviceInfo.encodings`.
 *
 * Why this is safe to wire as a per-player build-time decision: the sink's own float
 * branch stays disabled (`enableFloatOutput` is never set), so the decoder always
 * hands the chain PCM16 and every processor runs; the tail bridge then emits float
 * and the output provider opens the track at the pipeline's output encoding. No
 * float decoder output is ever requested, which is also why BitChord's Samsung
 * FLAC-decoder guard (a float-decoder timestamp bug) does not apply here.
 *
 * Timing: evaluated when a player is built (including precaches). A route change
 * mid-track takes effect on the next built player; a pre-connected headset whose
 * codec broadcast has not fired yet reads as unknown bit depth and may stay PCM16
 * for that player — the safe direction.
 */
internal object AudioOutputPolicy {
    fun shouldUseFloatTrack(
        routeKind: AudioOutputKind?,
        advertisesPcmFloat: Boolean,
        bluetoothBitDepth: Int? = null,
    ): Boolean {
        if (routeKind == null || routeKind == AudioOutputKind.DEVICE_SPEAKER) return false
        if (routeKind == AudioOutputKind.BLUETOOTH && (bluetoothBitDepth ?: 0) > 16) return true
        return advertisesPcmFloat
    }

    const val BLUETOOTH_MIXER_SAMPLE_RATE_HZ = 48_000

    /**
     * Preferred output sample rate for `SonicAudioProcessor` on Bluetooth routes (ADR-032, #606).
     *
     * On-device Bluetooth A2DP captures (`205624.txt`) proved every silent track was
     * `c2.android.aac.decoder` opening a `44100 Hz` (`buf=88200`) `AudioTrack`, while
     * YouTube Opus (`48000 Hz`, `buf=96000`) was always audible. Returning [BLUETOOTH_MIXER_SAMPLE_RATE_HZ]
     * for Bluetooth routes keeps every `AudioTrack` on Android's native 48 kHz mixer path;
     * non-Bluetooth routes return `null` (native rate).
     */
    fun preferredBluetoothSampleRateHz(routeKind: AudioOutputKind?): Int? =
        if (routeKind == AudioOutputKind.BLUETOOTH) BLUETOOTH_MIXER_SAMPLE_RATE_HZ else null
}