package com.maxrave.kotlinytmusicscraper.jiosaavn

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class DesCipherTest {
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun unhex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun fipsVector() {
        // FIPS 46-3 worked example.
        val key = unhex("133457799BBCDFF1")
        assertEquals("85e813540f0ab405", hex(DesCipher.encryptBlock(key, unhex("0123456789ABCDEF"))))
        assertEquals("0123456789abcdef", hex(DesCipher.decryptBlock(key, unhex("85E813540F0AB405"))))
    }

    @Test
    fun roundTripsBlocks() {
        val key = "38346591".encodeToByteArray()
        val block = "https://".encodeToByteArray()
        assertTrue(DesCipher.decryptBlock(key, DesCipher.encryptBlock(key, block)).contentEquals(block))
    }

    @Test
    fun pkcs5DecryptStripsPadding() {
        val key = "38346591".encodeToByteArray()
        val plain = "https://aac.saavncdn.com/123/abc_96.mp4".encodeToByteArray()
        val pad = 8 - (plain.size % 8)
        val padded = plain + ByteArray(pad) { pad.toByte() }
        val encrypted = ByteArray(padded.size)
        for (offset in padded.indices step 8) {
            DesCipher.encryptBlock(key, padded.copyOfRange(offset, offset + 8)).copyInto(encrypted, offset)
        }
        assertEquals(plain.decodeToString(), DesCipher.decryptEcbPkcs5(key, encrypted)?.decodeToString())
    }

    @Test
    fun pkcs5RejectsBadPaddingAndShapes() {
        val key = "38346591".encodeToByteArray()
        assertNull(DesCipher.decryptEcbPkcs5(key, ByteArray(0)))
        assertNull(DesCipher.decryptEcbPkcs5(key, ByteArray(7)))
        // Encrypts cleanly but the last byte is not a valid pad length.
        val forged = DesCipher.encryptBlock(key, ByteArray(8))
        assertNull(DesCipher.decryptEcbPkcs5(key, forged))
    }

    @Test
    fun decryptsSaavnFixtureUrl() {
        // "https://aac.saavncdn.com/123/abc_96.mp4" under the catalogue key.
        val encrypted = "ID2ieOjCrwfgWvL5sXl4B1ImC5QfbsDyQd+aqn5Yzr2U+KewMUhPxQ=="
        assertEquals("https://aac.saavncdn.com/123/abc_96.mp4", DesCipher.decryptSaavnUrl(encrypted))
    }

    @Test
    fun garbageDecryptsToBlank() {
        assertEquals("", DesCipher.decryptSaavnUrl(""))
        assertEquals("", DesCipher.decryptSaavnUrl("not base64!!"))
        assertEquals("", DesCipher.decryptSaavnUrl(Base64.encode(ByteArray(8))))
    }
}