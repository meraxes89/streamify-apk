package com.streamify.vault.data.crypto

import com.streamify.vault.api.VaultError
import kotlinx.coroutines.test.runTest
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Verifies real native Libsodium Argon2id + XChaCha20-Poly1305 integration
 * on JVM and Android host test lanes.
 */
class LibsodiumCryptoEngineTest {
    private val crypto = LibsodiumCryptoEngine()
    private val keyring = VaultKeyringEngine(crypto)
    private val cipher = FramedSubchunkCipher(crypto)
    private val userId = "11111111-2222-4333-8444-555555555555"
    private val fileId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    @Test
    fun realLibsodiumKeyringAndSubframeRoundTrip() =
        runTest {
            val bundle = keyring.createKeyring(userId, "correct-horse-battery-staple")
            assertEquals(32, bundle.umk.size)

            val umkPass = keyring.unwrapUmkWithPassphrase(bundle.record, "correct-horse-battery-staple")
            val umkRec = keyring.unwrapUmkWithRecoveryKey(bundle.record, bundle.recoveryPhrase)
            assertContentEquals(bundle.umk, umkPass)
            assertContentEquals(bundle.umk, umkRec)

            assertFailsWith<VaultError.CryptoTampered> {
                keyring.unwrapUmkWithPassphrase(bundle.record, "incorrect-passphrase")
            }

            val (dek, wrappedDek) = keyring.generateAndWrapDek(bundle.umk, fileId)
            assertContentEquals(dek, keyring.unwrapDek(umkRec, wrappedDek, fileId))

            // Encrypt > 1 MiB payload across 2 native XChaCha20-Poly1305 sub-frames
            val plain = ByteArray(1_200_000) { i -> ((i * 19 + 5) and 0xFF).toByte() }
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
            assertEquals(2, summary.subframeCount)

            val cipherBytes = encOut.readByteArray()
            val decOut = Buffer()
            cipher.decryptChunkStream(
                fileId = fileId,
                version = 1,
                chunkIndex = 0,
                totalFileChunks = 1,
                expectedPlainSize = plain.size,
                expectedPlainBlake3Hex = summary.plainBlake3Hex,
                dek = dek,
                cipherSource = Buffer().write(cipherBytes),
                plainSink = decOut,
            )
            assertContentEquals(plain, decOut.readByteArray())

            // Single-bit ciphertext tamper must fail Poly1305 authentication
            val tampered = cipherBytes.copyOf()
            tampered[500] = (tampered[500].toInt() xor 0x01).toByte()
            assertFailsWith<VaultError.CryptoTampered> {
                cipher.decryptChunkStream(
                    fileId = fileId,
                    version = 1,
                    chunkIndex = 0,
                    totalFileChunks = 1,
                    expectedPlainSize = plain.size,
                    expectedPlainBlake3Hex = summary.plainBlake3Hex,
                    dek = dek,
                    cipherSource = Buffer().write(tampered),
                    plainSink = Buffer(),
                )
            }
        }
}