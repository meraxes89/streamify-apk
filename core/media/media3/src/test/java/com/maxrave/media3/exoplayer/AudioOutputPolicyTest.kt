package com.maxrave.media3.exoplayer

import com.maxrave.domain.data.player.AudioOutputKind
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioOutputPolicyTest {
    @Test
    fun phoneSpeakerNeverFloats() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.DEVICE_SPEAKER,
                advertisesPcmFloat = true,
                bluetoothBitDepth = 24,
            ),
        )
    }

    @Test
    fun unknownRouteNeverFloats() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = null,
                advertisesPcmFloat = true,
                bluetoothBitDepth = 24,
            ),
        )
    }

    @Test
    fun hiResBluetoothFloatsWithoutAdvertisedFloat() {
        // A2DP devices almost never list PCM_FLOAT; the negotiated codec depth is the
        // authority that a 16-bit track would truncate a >16-bit signal.
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothBitDepth = 24,
            ),
        )
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothBitDepth = 32,
            ),
        )
    }

    @Test
    fun sixteenBitBluetoothNeedsAdvertisedFloat() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothBitDepth = 16,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothBitDepth = null,
            ),
        )
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.BLUETOOTH,
                advertisesPcmFloat = true,
                bluetoothBitDepth = 16,
            ),
        )
    }

    @Test
    fun externalRoutesFollowAdvertisedFloat() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.USB,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.USB,
                advertisesPcmFloat = false,
            ),
        )
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.WIRED,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.HDMI,
                advertisesPcmFloat = false,
            ),
        )
        assertTrue(
            AudioOutputPolicy.shouldUseFloatTrack(
                routeKind = AudioOutputKind.OTHER,
                advertisesPcmFloat = true,
            ),
        )
    }
}