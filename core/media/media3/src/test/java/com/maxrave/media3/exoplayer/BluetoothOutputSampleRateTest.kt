package com.maxrave.media3.exoplayer

import com.maxrave.domain.data.player.AudioOutputKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BluetoothOutputSampleRateTest {
    @Test
    fun bluetoothRoutesTarget48kHzMixerRate() {
        assertEquals(
            AudioOutputPolicy.BLUETOOTH_MIXER_SAMPLE_RATE_HZ,
            AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.BLUETOOTH),
        )
    }

    @Test
    fun nonBluetoothRoutesKeepNativeSampleRate() {
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(null))
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.DEVICE_SPEAKER))
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.WIRED))
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.USB))
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.HDMI))
        assertNull(AudioOutputPolicy.preferredBluetoothSampleRateHz(AudioOutputKind.OTHER))
    }
}
