package com.streamify.sync.blend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GzipCodecJvmTest {
    @Test
    fun `compress and decompress round-trips canonical JSON UTF-8`() {
        val sample = """{"v":1,"source_cursor":42,"familiar_tracks":[]}""".repeat(10).encodeToByteArray()
        val gz = GzipCodec.compress(sample)
        assertTrue(gz.size >= 2 && gz[0] == 0x1f.toByte() && gz[1] == 0x8b.toByte())
        val restored = GzipCodec.decompress(gz)
        assertEquals(sample.decodeToString(), restored.decodeToString())
    }
}