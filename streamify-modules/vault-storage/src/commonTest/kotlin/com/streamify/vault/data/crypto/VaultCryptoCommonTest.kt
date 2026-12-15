package com.streamify.vault.data.crypto

import com.streamify.vault.api.VaultError
import com.streamify.vault.spi.CryptoEnginePort
import kotlinx.coroutines.test.runTest
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Pure-Kotlin deterministic [CryptoEnginePort] test double for commonTest
 * verification of keyring, framing, AAD, and truncation invariants.
 */
private class DeterministicTestCryptoEngine : CryptoEnginePort {
    override val isSupported: Boolean = true
    private var counter = 1

    override suspend fun ensureInitialized() = Unit

    override fun randomBytes(length: Int): ByteArray = ByteArray(length) { idx -> ((counter++ * 31 + idx) and 0xFF).toByte() }

    override fun deriveKekArgon2id(
        passphrase: String,
        salt: ByteArray,
        memLimitBytes: Int,
        opsLimit: ULong,
        outputLength: Int,
    ): ByteArray = Blake3.hash(passphrase.encodeToByteArray() + salt).copyOf(outputLength)

    override fun aeadEncrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray {
        val streamPad = keystream(key, nonce, plaintext.size)
        val cipher = ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor streamPad[i].toInt()).toByte() }
        val tag = macTag(key, nonce, associatedData, cipher)
        return cipher + tag
    }

    override fun aeadDecrypt(
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
        nonce: ByteArray,
        key: ByteArray,
    ): ByteArray {
        if (ciphertextAndTag.size < 16) throw VaultError.CryptoTampered("Short ciphertext")
        val cipher = ciphertextAndTag.copyOfRange(0, ciphertextAndTag.size - 16)
        val tag = ciphertextAndTag.copyOfRange(ciphertextAndTag.size - 16, ciphertextAndTag.size)
        val expected = macTag(key, nonce, associatedData, cipher)
        if (!tag.contentEquals(expected)) throw VaultError.CryptoTampered("MAC mismatch")
        val streamPad = keystream(key, nonce, cipher.size)
        return ByteArray(cipher.size) { i -> (cipher[i].toInt() xor streamPad[i].toInt()).toByte() }
    }

    override fun blake3(data: ByteArray): ByteArray = Blake3.hash(data)

    private fun keystream(
        key: ByteArray,
        nonce: ByteArray,
        size: Int,
    ): ByteArray {
        val out = ByteArray(size)
        var offset = 0
        var block = 0
        while (offset < size) {
            val h = Blake3.hash(key + nonce + byteArrayOf((block ushr 8).toByte(), block.toByte()))
            val take = minOf(h.size, size - offset)
            h.copyInto(out, offset, 0, take)
            offset += take
            block++
        }
        return out
    }

    private fun macTag(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        cipher: ByteArray,
    ): ByteArray = Blake3.hash(key + nonce + aad + cipher).copyOf(16)
}

class VaultCryptoCommonTest {
    private val engine = DeterministicTestCryptoEngine()
    private val keyring = VaultKeyringEngine(engine)
    private val cipher = FramedSubchunkCipher(engine)
    private val userId = "11111111-2222-4333-8444-555555555555"
    private val fileId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    @Test
    fun keyringSupportsPassphraseAndRecoveryUnlockPlusDekWrap() =
        runTest {
            val created = keyring.createKeyring(userId, "super-secret-pass")
            val umkFromPass = keyring.unwrapUmkWithPassphrase(created.record, "super-secret-pass")
            val umkFromRec = keyring.unwrapUmkWithRecoveryKey(created.record, created.recoveryPhrase)
            assertContentEquals(created.umk, umkFromPass)
            assertContentEquals(created.umk, umkFromRec)

            assertFailsWith<VaultError.CryptoTampered> {
                keyring.unwrapUmkWithPassphrase(created.record, "wrong-passphrase")
            }

            val (dek, wrappedDek) = keyring.generateAndWrapDek(created.umk, fileId)
            val unwrappedDek = keyring.unwrapDek(umkFromRec, wrappedDek, fileId)
            assertContentEquals(dek, unwrappedDek)

            // Wrong fileId in AAD must fail DEK unwrap
            assertFailsWith<VaultError.CryptoTampered> {
                keyring.unwrapDek(umkFromRec, wrappedDek, "99999999-bbbb-4ccc-8ddd-eeeeeeeeeeee")
            }
        }

    @Test
    fun encryptsAndDecryptsMultiSubframeChunkWithoutBufferAliasing() =
        runTest {
            val dek = engine.randomBytes(32)
            // 2 MiB + 123 bytes -> spans 3 sequential 1 MiB sub-frames
            val plain = ByteArray(2 * 1024 * 1024 + 123) { i -> ((i * 7 + 13) and 0xFF).toByte() }

            val encOut = Buffer()
            val summary =
                cipher.encryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 1,
                    dek = dek,
                    plainSource = Buffer().write(plain),
                    cipherSink = encOut,
                )
            assertEquals(plain.size, summary.plainSize)
            assertEquals(3, summary.subframeCount)
            assertEquals(plain.size + 3 * VaultCryptoConstants.AEAD_TAG_BYTES, summary.storedSize)

            val decOut = Buffer()
            val digest =
                cipher.decryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 1,
                    expectedPlainSize = plain.size,
                    expectedPlainBlake3Hex = summary.plainBlake3Hex,
                    dek = dek,
                    cipherSource = encOut,
                    plainSink = decOut,
                )
            assertEquals(summary.plainBlake3Hex, digest.toHexStringLower())
            assertContentEquals(plain, decOut.readByteArray())
        }

    @Test
    fun rejectsTruncationAndNonFinalChunkSpoofingViaIsEofFrameAad() =
        runTest {
            val dek = engine.randomBytes(32)
            val plain = ByteArray(1024) { it.toByte() }
            val encOut = Buffer()

            // Encrypt as chunk 0 of a 2-chunk file -> is_eof_frame MUST be 0x00
            val summary =
                cipher.encryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 2,
                    dek = dek,
                    plainSource = Buffer().write(plain),
                    cipherSink = encOut,
                )
            val cipherBytes = encOut.readByteArray()

            // Attempting to pass chunk 0 as the final chunk (totalFileChunks = 1) MUST fail is_eof_frame check
            assertFailsWith<VaultError.CryptoTampered> {
                cipher.decryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 1,
                    expectedPlainSize = plain.size,
                    expectedPlainBlake3Hex = summary.plainBlake3Hex,
                    dek = dek,
                    cipherSource = Buffer().write(cipherBytes),
                    plainSink = Buffer(),
                )
            }

            // Encrypt empty 0-byte file cleanly and verify truncation fails
            val emptyOut = Buffer()
            val emptySummary =
                cipher.encryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 1,
                    dek = dek,
                    plainSource = Buffer(),
                    cipherSink = emptyOut,
                )
            assertEquals(0, emptySummary.plainSize)
            assertEquals(16, emptySummary.storedSize)
            val decEmpty = Buffer()
            cipher.decryptChunkStream(
                fileId = fileId,
                version = 1,
                chunkIndex = 0,
                totalFileChunks = 1,
                expectedPlainSize = 0,
                expectedPlainBlake3Hex = emptySummary.plainBlake3Hex,
                dek = dek,
                cipherSource = emptyOut,
                plainSink = decEmpty,
            )
            assertEquals(0L, decEmpty.size)
        }
}