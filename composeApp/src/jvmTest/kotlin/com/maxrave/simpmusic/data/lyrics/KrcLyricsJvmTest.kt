package com.maxrave.simpmusic.data.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** End-to-end KRC decode: XOR + bounded zlib inflate via the JVM actual. */
class KrcLyricsJvmTest {
    private val key =
        intArrayOf(
            0x40,
            0x47,
            0x61,
            0x77,
            0x5E,
            0x32,
            0x74,
            0x47,
            0x51,
            0x36,
            0x31,
            0x2D,
            0xCE,
            0xD2,
            0x6E,
            0x69,
        )

    private fun encodeKrc(text: String): String {
        val deflater = Deflater()
        deflater.setInput(text.encodeToByteArray())
        deflater.finish()
        val compressed = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            compressed.write(buffer, 0, count)
        }
        deflater.end()
        val payload = compressed.toByteArray()
        val encrypted =
            ByteArray(payload.size) { i ->
                ((payload[i].toInt() and 0xFF) xor key[i % key.size]).toByte()
            }
        return Base64.encode("krc1".encodeToByteArray() + encrypted)
    }

    @Test
    fun decodesAWellFormedPayload() {
        val text = "[1000,500]<0,300,0>Hello <300,200,0>world"
        val decoded = assertNotNull(KrcLyrics.decode(encodeKrc(text)))
        assertEquals(text, decoded)
        assertEquals(1, KrcLyrics.parse(decoded).size)
    }

    @Test
    fun anInflateBombIsRejectedAtTheCeiling() {
        // Compresses far below the 512 KiB ceiling but inflates far past it.
        val bomb = "A".repeat(2 * 1024 * 1024)
        assertNull(KrcLyrics.decode(encodeKrc(bomb)))
    }
}