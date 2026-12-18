package com.maxrave.simpmusic.ui.screen.player.content

import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.Speaker
import com.streamify.continuity.router.PlaybackSurfaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActiveOutputUiStateTest {
    @Test
    fun connectRemoteTakesPrecedenceOverCastAndBluetooth() {
        val bt = AudioOutput(id = "bt-1", name = "AirPods Pro", kind = AudioOutputKind.BLUETOOTH, isActive = true)
        val cast = GenericCastState(isRemote = true, deviceName = "Living Room TV")
        val surface =
            PlaybackSurfaceState(
                isRemoteControlling = true,
                hasOtherOnlineDevices = true,
                activeDeviceId = "dev-phone",
                activeDeviceName = "Pixel 9 Pro",
                activeDevicePlatform = "android",
            )

        val resolved = resolveActiveOutputUiState(surface, cast, bt, bt.name)

        assertEquals(ActiveOutputTargetKind.CONNECT_REMOTE_PHONE, resolved.kind)
        assertEquals("Pixel 9 Pro", resolved.label)
        assertTrue(resolved.isExternalOrRemote)
        assertTrue(resolved.isRemoteConnect)
        assertFalse(resolved.hasAvailableConnectPeers)
        assertEquals(SimpIcons.Smartphone, resolved.icon())
        assertTrue(resolved.accessibilityStateLabel().contains("Pixel 9 Pro"))
    }

    @Test
    fun desktopOrWebConnectRemoteMapsToSpeakerGlyph() {
        val surface =
            PlaybackSurfaceState(
                isRemoteControlling = true,
                activeDeviceId = "dev-mac",
                activeDeviceName = "MacBook Pro",
                activeDevicePlatform = "desktop",
            )

        val resolved = resolveActiveOutputUiState(surface, GenericCastState.NOT_CASTING, null, null)

        assertEquals(ActiveOutputTargetKind.CONNECT_REMOTE_SPEAKER, resolved.kind)
        assertEquals(SimpIcons.Speaker, resolved.icon())
    }

    @Test
    fun castTakesPrecedenceOverLocalAccessoryAndPreservesPeerDot() {
        val wired = AudioOutput(id = "wired-1", name = "USB DAC", kind = AudioOutputKind.USB, isActive = true)
        val cast = GenericCastState(isRemote = true, deviceName = "Kitchen Speaker")
        val surface = PlaybackSurfaceState(isRemoteControlling = false, hasOtherOnlineDevices = true)

        val resolved = resolveActiveOutputUiState(surface, cast, wired, wired.name)

        assertEquals(ActiveOutputTargetKind.CAST, resolved.kind)
        assertEquals("Kitchen Speaker", resolved.label)
        assertTrue(resolved.isExternalOrRemote)
        assertTrue(resolved.hasAvailableConnectPeers)
        assertEquals(SimpIcons.MusicCast, resolved.icon())
    }

    @Test
    fun bluetoothSelectedWhenIdleShowsAccessoryLabelAndPeerDot() {
        val bt = AudioOutput(id = "bt-1", name = "Sony WH-1000XM5", kind = AudioOutputKind.BLUETOOTH, isActive = true)
        val surface = PlaybackSurfaceState(isRemoteControlling = false, hasOtherOnlineDevices = true)

        val resolved = resolveActiveOutputUiState(surface, GenericCastState.NOT_CASTING, bt, bt.name)

        assertEquals(ActiveOutputTargetKind.LOCAL_ACCESSORY, resolved.kind)
        assertEquals("Sony WH-1000XM5", resolved.label)
        assertFalse(resolved.isExternalOrRemote)
        assertTrue(resolved.hasAvailableConnectPeers)
        assertEquals(SimpIcons.Headphones, resolved.icon())
    }

    @Test
    fun dormantSessionFormatsLastOnLabelWithoutMarkingExternal() {
        val speaker = AudioOutput(id = "spk", name = "Phone Speaker", kind = AudioOutputKind.DEVICE_SPEAKER, isActive = true)
        val surface =
            PlaybackSurfaceState(
                isRemoteControlling = false,
                isDormant = true,
                hasOtherOnlineDevices = true,
                activeDeviceName = "Galaxy Tab",
            )

        val resolved = resolveActiveOutputUiState(surface, GenericCastState.NOT_CASTING, speaker, speaker.name)

        assertEquals(ActiveOutputTargetKind.CONNECT_DORMANT, resolved.kind)
        assertEquals("Last on Galaxy Tab", resolved.label)
        assertFalse(resolved.isExternalOrRemote)
        assertTrue(resolved.isDormant)
        assertTrue(resolved.hasAvailableConnectPeers)
    }
}
