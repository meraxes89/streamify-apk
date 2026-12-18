package com.maxrave.domain.data.player

/**
 * One place the sound can leave by: the device's own speaker, a wired or Bluetooth headset, a USB
 * DAC, HDMI.
 *
 * [id] is opaque — only the backend that listed the output can route to it (an `AudioDeviceInfo`
 * id on Android, an mpv `audio-device` name on desktop). [isActive] marks the one the sound is
 * leaving by right now, whether the user picked it or the system did.
 *
 * [sampleRatesHz] and [encodings] are what the device says it can accept, with the platform's
 * "any" marker (0) already dropped by the producer; empty when the backend does not know or
 * the device advertises no fixed set. Encodings hold raw `android.media.AudioFormat`
 * `ENCODING_*` values on Android.
 */
data class AudioOutput(
    val id: String,
    val name: String,
    val kind: AudioOutputKind,
    val isActive: Boolean,
    val sampleRatesHz: List<Int> = emptyList(),
    val encodings: List<Int> = emptyList(),
)

enum class AudioOutputKind {
    DEVICE_SPEAKER,
    WIRED,
    BLUETOOTH,
    USB,
    HDMI,
    OTHER,
}
