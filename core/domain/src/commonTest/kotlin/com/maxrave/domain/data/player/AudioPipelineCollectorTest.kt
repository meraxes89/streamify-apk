package com.maxrave.domain.data.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioPipelineCollectorTest {
    private fun feedTrack(
        collector: AudioPipelineCollector,
        token: Any,
        decoder: String,
        rateHz: Int,
    ) {
        collector.attach(token)
        collector.onInputFormat(token, "audio/opus", "opus", 160_000, rateHz, 2, containerMimeType = "audio/webm")
        collector.onDecoderInitialized(token, decoder)
        collector.onAudioTrackInitialized(token, AUDIO_ENCODING_PCM_FLOAT, 48_000, 192_000)
    }

    @Test
    fun onlyCurrentPlayerPublishes() {
        val collector = AudioPipelineCollector()
        val outgoing = Any()
        val incoming = Any()
        feedTrack(collector, outgoing, "c2.android.opus.dec", 48_000)
        feedTrack(collector, incoming, "c2.android.aac.dec", 44_100)

        collector.promote(outgoing)
        var info = collector.info.value
        assertEquals("c2.android.opus.dec", info?.decoderName)
        assertEquals(48_000, info?.inputSampleRateHz)

        // The incoming player's later events stay recorded but unpublished.
        collector.onDecoderInitialized(incoming, "c2.android.aac.dec.v2")
        assertEquals("c2.android.opus.dec", collector.info.value?.decoderName)

        collector.promote(incoming)
        info = collector.info.value
        assertEquals("c2.android.aac.dec.v2", info?.decoderName)
        assertEquals(44_100, info?.inputSampleRateHz)
        assertTrue(info!!.isResampled)
    }

    @Test
    fun attachRecordsDspEncoding() {
        val collector = AudioPipelineCollector()
        val player = Any()
        collector.attach(player, AUDIO_ENCODING_PCM_FLOAT)
        collector.promote(player)
        assertEquals(AUDIO_ENCODING_PCM_FLOAT, collector.info.value?.dspPcmEncoding)
        // Re-attaching without an encoding does not clear a recorded one.
        collector.attach(player)
        assertEquals(AUDIO_ENCODING_PCM_FLOAT, collector.info.value?.dspPcmEncoding)
    }

    @Test
    fun precacheFactsSurvivePromotion() {
        val collector = AudioPipelineCollector()
        val precached = Any()
        feedTrack(collector, precached, "c2.android.opus.dec", 48_000)

        collector.promote(precached)
        val info = collector.info.value
        assertEquals("audio/opus", info?.inputMimeType)
        assertEquals("audio/webm", info?.inputContainerMimeType)
        assertEquals(AUDIO_ENCODING_PCM_FLOAT, info?.audioTrackEncoding)
        assertEquals(48_000, info?.audioTrackSampleRateHz)
    }

    @Test
    fun deviceAndBluetoothFactsMergeIntoCurrentSnapshot() {
        val collector = AudioPipelineCollector()
        val player = Any()
        feedTrack(collector, player, "c2.android.opus.dec", 48_000)
        collector.promote(player)

        collector.onDeviceChanged(
            deviceName = "Pixel Buds Pro 2",
            routeKind = AudioOutputKind.BLUETOOTH,
            bluetoothProfile = "A2DP",
            sampleRatesHz = listOf(48_000),
            encodings = listOf(AUDIO_ENCODING_PCM_FLOAT),
            systemMixerSampleRateHz = 48_000,
        )
        collector.onBluetoothChanged("AAC", 44_100, null, null)

        var info = collector.info.value
        assertEquals("Pixel Buds Pro 2", info?.deviceName)
        assertEquals(AudioOutputKind.BLUETOOTH, info?.routeKind)
        assertEquals("A2DP", info?.bluetoothProfile)
        assertEquals(listOf(48_000), info?.deviceSampleRatesHz)
        assertEquals(48_000, info?.systemMixerSampleRateHz)
        assertEquals("AAC", info?.bluetoothCodecName)
        assertEquals(44_100, info?.bluetoothSampleRateHz)
        // Per-player facts ride along untouched.
        assertEquals("c2.android.opus.dec", info?.decoderName)

        collector.onBluetoothChanged(null, null, null, null)
        info = collector.info.value
        assertNull(info?.bluetoothCodecName)
        assertEquals("Pixel Buds Pro 2", info?.deviceName)
    }

    @Test
    fun detachCurrentUnpublishesAndCastClearKeepsHolder() {
        val collector = AudioPipelineCollector()
        val player = Any()
        val other = Any()
        feedTrack(collector, player, "c2.android.opus.dec", 48_000)
        feedTrack(collector, other, "c2.android.aac.dec", 44_100)
        collector.promote(player)

        collector.detach(other)
        assertEquals("c2.android.opus.dec", collector.info.value?.decoderName)

        collector.clearPublished()
        assertNull(collector.info.value)

        // Cast ended: the same holder republishes without new events.
        collector.promote(player)
        assertEquals("c2.android.opus.dec", collector.info.value?.decoderName)

        collector.detach(player)
        assertNull(collector.info.value)
    }

    @Test
    fun blankAndMissingEventsNeverOverwriteKnownFacts() {
        val collector = AudioPipelineCollector()
        val player = Any()
        feedTrack(collector, player, "c2.android.opus.dec", 48_000)
        collector.promote(player)

        collector.onInputFormat(player, "", null, null, null, null)
        collector.onDecoderInitialized(player, "")

        val info = collector.info.value
        assertEquals("audio/opus", info?.inputMimeType)
        assertEquals("opus", info?.inputCodecs)
        assertEquals("c2.android.opus.dec", info?.decoderName)
    }

    @Test
    fun bufferMathUsesEncodingAndChannels() {
        val pcm16Stereo =
            AudioPipelineInfo(
                inputChannelCount = 2,
                audioTrackEncoding = AUDIO_ENCODING_PCM_16BIT,
                audioTrackSampleRateHz = 48_000,
                audioTrackBufferSizeBytes = 192_000,
            )
        assertEquals(48_000, pcm16Stereo.audioTrackBufferFrames())
        assertEquals(1_000, pcm16Stereo.audioTrackBufferDurationMs())

        val floatMono =
            pcm16Stereo.copy(
                inputChannelCount = 1,
                audioTrackEncoding = AUDIO_ENCODING_PCM_FLOAT,
                audioTrackBufferSizeBytes = 192_000,
            )
        assertEquals(48_000, floatMono.audioTrackBufferFrames())

        val packed24 =
            pcm16Stereo.copy(
                audioTrackEncoding = AUDIO_ENCODING_PCM_24BIT_PACKED,
                audioTrackBufferSizeBytes = 144_000,
            )
        assertEquals(24_000, packed24.audioTrackBufferFrames())
        assertEquals(500, packed24.audioTrackBufferDurationMs())
    }

    @Test
    fun bufferMathRefusesUnknownRateOrChannels() {
        val noChannels =
            AudioPipelineInfo(
                audioTrackEncoding = AUDIO_ENCODING_PCM_16BIT,
                audioTrackSampleRateHz = 48_000,
                audioTrackBufferSizeBytes = 192_000,
            )
        assertNull(noChannels.audioTrackBufferFrames())
        assertNull(noChannels.audioTrackBufferDurationMs())

        val noRate = noChannels.copy(inputChannelCount = 2, audioTrackSampleRateHz = null)
        assertEquals(48_000, noRate.audioTrackBufferFrames())
        assertNull(noRate.audioTrackBufferDurationMs())
    }

    @Test
    fun resampleDetectionNeedsBothRates() {
        assertFalse(AudioPipelineInfo().isResampled)
        assertFalse(AudioPipelineInfo(inputSampleRateHz = 48_000).isResampled)
        assertFalse(
            AudioPipelineInfo(inputSampleRateHz = 48_000, audioTrackSampleRateHz = 48_000).isResampled,
        )
        assertTrue(
            AudioPipelineInfo(inputSampleRateHz = 44_100, audioTrackSampleRateHz = 48_000).isResampled,
        )
    }
}