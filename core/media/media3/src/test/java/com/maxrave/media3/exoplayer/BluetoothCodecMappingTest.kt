package com.maxrave.media3.exoplayer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BluetoothCodecMappingTest {
    @Test
    fun codecNamesCoverStandardTypes() {
        assertEquals("SBC", bluetoothCodecName(SOURCE_CODEC_TYPE_SBC))
        assertEquals("AAC", bluetoothCodecName(SOURCE_CODEC_TYPE_AAC))
        assertEquals("aptX", bluetoothCodecName(SOURCE_CODEC_TYPE_APTX))
        assertEquals("aptX HD", bluetoothCodecName(SOURCE_CODEC_TYPE_APTX_HD))
        assertEquals("LDAC", bluetoothCodecName(SOURCE_CODEC_TYPE_LDAC))
        assertEquals("LC3", bluetoothCodecName(SOURCE_CODEC_TYPE_LC3))
        assertEquals("Opus", bluetoothCodecName(SOURCE_CODEC_TYPE_OPUS))
        assertEquals("Vendor codec (99)", bluetoothCodecName(99))
    }

    @Test
    fun sampleRateAcceptsPlainRatesAndMasks() {
        assertEquals(44_100, bluetoothSampleRateHz(44_100))
        assertEquals(96_000, bluetoothSampleRateHz(96_000))
        assertEquals(48_000, bluetoothSampleRateHz(1 shl 1))
        assertEquals(192_000, bluetoothSampleRateHz(1 shl 5))
        // A mask with several bits resolves to its highest set rate, like AOSP's decoder.
        assertEquals(96_000, bluetoothSampleRateHz((1 shl 3) or (1 shl 1)))
        assertNull(bluetoothSampleRateHz(0))
        assertNull(bluetoothSampleRateHz(-1))
        assertNull(bluetoothSampleRateHz(64))
        assertNull(bluetoothSampleRateHz(123_456))
    }

    @Test
    fun bitDepthAcceptsPlainDepthsAndMasks() {
        assertEquals(16, bluetoothBitDepth(16))
        assertEquals(24, bluetoothBitDepth(24))
        assertEquals(32, bluetoothBitDepth(32))
        assertEquals(24, bluetoothBitDepth(1 shl 1))
        assertEquals(32, bluetoothBitDepth((1 shl 2) or (1 shl 0)))
        assertNull(bluetoothBitDepth(0))
        assertNull(bluetoothBitDepth(8))
        assertNull(bluetoothBitDepth(12))
    }

    @Test
    fun ldacNominalBitratesPerQualityMode() {
        assertEquals(990, ldacBitrateKbps(1000L))
        assertEquals(660, ldacBitrateKbps(1001L))
        assertEquals(330, ldacBitrateKbps(1002L))
        // 1003 is adaptive bitrate: no fixed nominal rate to report.
        assertNull(ldacBitrateKbps(1003L))
        assertNull(ldacBitrateKbps(0L))
    }
}