package com.streamify.vault.data.transfer

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultStorageDirectories
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Sink
import okio.Timeout
import okio.buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PackfileArenaAndPreviewTest {
    private class FakeAeadCrypto : CryptoEnginePort {
        override val isSupported: Boolean = true
        private var counter = 1

        override suspend fun ensureInitialized() = Unit

        override fun randomBytes(length: Int): ByteArray = ByteArray(length) { i -> ((i + counter++) and 0xFF).toByte() }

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
            val stream = Blake3.hash(key + nonce)
            val cipher = ByteArray(plaintext.size + 16)
            for (i in plaintext.indices) {
                cipher[i] = (plaintext[i].toInt() xor stream[i % stream.size].toInt()).toByte()
            }
            val tag = Blake3.hash(key + nonce + associatedData + cipher.copyOfRange(0, plaintext.size)).copyOf(16)
            tag.copyInto(cipher, plaintext.size)
            return cipher
        }

        override fun aeadDecrypt(
            ciphertextAndTag: ByteArray,
            associatedData: ByteArray,
            nonce: ByteArray,
            key: ByteArray,
        ): ByteArray {
            val plainLen = ciphertextAndTag.size - 16
            val cipherPart = ciphertextAndTag.copyOfRange(0, plainLen)
            val actualTag = ciphertextAndTag.copyOfRange(plainLen, ciphertextAndTag.size)
            val expectedTag = Blake3.hash(key + nonce + associatedData + cipherPart).copyOf(16)
            require(actualTag.contentEquals(expectedTag)) { "AEAD auth tag mismatch" }
            val stream = Blake3.hash(key + nonce)
            return ByteArray(plainLen) { i ->
                (cipherPart[i].toInt() xor stream[i % stream.size].toInt()).toByte()
            }
        }

        override fun blake3(data: ByteArray): ByteArray = Blake3.hash(data)
    }

    private class MemoryFileStore : VaultLocalFileStore {
        override val isSupported: Boolean = true
        val files = mutableMapOf<String, ByteArray>()

        override fun directories(): VaultStorageDirectories =
            VaultStorageDirectories("/vault/thumbs", "/vault/offline", "/vault/previews", "/vault/staging", "/vault/spool")

        override fun exists(path: String): Boolean = path in files

        override fun fileSize(path: String): Long = files[path]?.size?.toLong() ?: 0L

        override fun fileName(path: String): String = path.substringAfterLast('/')

        override fun readAllBytes(path: String): ByteArray = files.getValue(path)

        override fun writeBytes(
            path: String,
            bytes: ByteArray,
        ) {
            files[path] = bytes.copyOf()
        }

        override fun openRangeSource(
            path: String,
            offset: Long,
            byteCount: Long,
        ): BufferedSource {
            val data = files.getValue(path)
            val end = minOf(data.size.toLong(), offset + byteCount).toInt()
            return Buffer().write(data.copyOfRange(offset.toInt(), end))
        }

        override fun openSink(path: String): BufferedSink {
            val buf = Buffer()
            return (
                object : Sink {
                    override fun write(
                        source: Buffer,
                        byteCount: Long,
                    ) {
                        buf.write(source, byteCount)
                    }

                    override fun flush() = Unit

                    override fun timeout(): Timeout = Timeout.NONE

                    override fun close() {
                        files[path] = buf.readByteArray()
                    }
                }
            ).buffer()
        }

        override fun atomicMove(
            sourcePath: String,
            targetPath: String,
        ) {
            files[targetPath] = files.remove(sourcePath)!!
        }

        override fun deleteIfExists(path: String) {
            files.remove(path)
        }

        override fun ensureDir(dirPath: String) = Unit

        override fun joinPath(
            parent: String,
            child: String,
        ): String = "$parent/$child"
    }

    @Test
    fun packfileArenaBatchesSmallFilesAndThumbnailsWithinBoundsAndDecryptsCleanly() =
        runTest {
            val crypto = FakeAeadCrypto()
            val store = MemoryFileStore()
            val cipher = FramedSubchunkCipher(crypto)
            val keyring = VaultKeyringEngine(crypto)
            val arena = PackfileArenaBuilder(cipher, keyring, store)

            val umk = crypto.randomBytes(32)
            val id1 = "11111111-1111-4111-8111-111111111111"
            val id2 = "22222222-2222-4222-8222-222222222222"
            val songBytes = "song-bytes-payload".encodeToByteArray()
            val lyricBytes = "verse-1-lyric-text".encodeToByteArray()
            val thumb1 = "webp-thumb-bytes".encodeToByteArray()
            store.writeBytes("/local/song.mp3", songBytes)
            store.writeBytes("/local/lyrics.lrc", lyricBytes)

            val batches =
                arena.buildBatches(
                    umk = umk,
                    smallFiles =
                        listOf(
                            PendingSmallFileInput(
                                fileId = id1,
                                folderId = null,
                                name = "song.mp3",
                                sizeBytes = songBytes.size.toLong(),
                                mimeType = "audio/mpeg",
                                mediaCategory = MediaCategory.AUDIO,
                                localPath = "/local/song.mp3",
                                thumbnailWebpBytes = thumb1,
                            ),
                            PendingSmallFileInput(
                                fileId = id2,
                                folderId = null,
                                name = "lyrics.lrc",
                                sizeBytes = lyricBytes.size.toLong(),
                                mimeType = "text/plain",
                                mediaCategory = MediaCategory.DOCUMENT,
                                localPath = "/local/lyrics.lrc",
                                thumbnailWebpBytes = null,
                            ),
                        ),
                    maxPackBytes = VaultCryptoConstants.CHUNK_SIZE_BYTES,
                    maxItemsPerPack = 500,
                )

            assertEquals(1, batches.size)
            val pack = batches.first()
            assertEquals(2, pack.manifest.size)

            val entry1 = pack.manifest[0]
            assertEquals(id1, entry1.fileId)
            assertTrue(entry1.thumbPackOffset != null && entry1.thumbStoredSize != null)
            assertTrue(entry1.packOffset >= entry1.thumbPackOffset!! + entry1.thumbStoredSize!!)
            assertTrue(entry1.packOffset + entry1.storedSize <= pack.packCipherBytes.size)

            // Slice and decrypt BOTH file 1 and its thumbnail from the single pack payload using file 1's wrapped DEK
            val dek1 = keyring.unwrapDek(umk, entry1.wrappedDekB64!!, id1)
            val thumbCipher =
                pack.packCipherBytes.copyOfRange(
                    entry1.thumbPackOffset!!.toInt(),
                    entry1.thumbPackOffset!!.toInt() + entry1.thumbStoredSize!!,
                )
            val plainThumb = arena.decryptThumbnailBytes(id1, dek1, thumbCipher)
            assertTrue(thumb1.contentEquals(plainThumb))

            val fileCipher =
                pack.packCipherBytes.copyOfRange(
                    entry1.packOffset.toInt(),
                    entry1.packOffset.toInt() + entry1.storedSize,
                )
            val plainOut = Buffer()
            cipher.decryptChunkStream(
                fileId = id1,
                version = 1,
                chunkIndex = 0,
                totalFileChunks = 1,
                expectedPlainSize = songBytes.size,
                expectedPlainBlake3Hex = entry1.blake3Hex,
                dek = dek1,
                cipherSource = Buffer().write(fileCipher),
                plainSink = plainOut,
            )
            assertTrue(songBytes.contentEquals(plainOut.readByteArray()))
        }

    @Test
    fun packfileArenaSplitsMultipleBatchesWhenMaxItemsOrBytesExceeded() =
        runTest {
            val crypto = FakeAeadCrypto()
            val store = MemoryFileStore()
            val cipher = FramedSubchunkCipher(crypto)
            val keyring = VaultKeyringEngine(crypto)
            val arena = PackfileArenaBuilder(cipher, keyring, store)

            val umk = crypto.randomBytes(32)
            store.writeBytes("/local/a.txt", "alpha".encodeToByteArray())
            store.writeBytes("/local/b.txt", "bravo".encodeToByteArray())
            store.writeBytes("/local/c.txt", "charlie".encodeToByteArray())

            val batches =
                arena.buildBatches(
                    umk = umk,
                    smallFiles =
                        listOf(
                            PendingSmallFileInput(
                                "11111111-1111-4111-8111-111111111111",
                                null,
                                "a.txt",
                                5,
                                "text/plain",
                                MediaCategory.DOCUMENT,
                                "/local/a.txt",
                            ),
                            PendingSmallFileInput(
                                "22222222-2222-4222-8222-222222222222",
                                null,
                                "b.txt",
                                5,
                                "text/plain",
                                MediaCategory.DOCUMENT,
                                "/local/b.txt",
                            ),
                            PendingSmallFileInput(
                                "33333333-3333-4333-8333-333333333333",
                                null,
                                "c.txt",
                                7,
                                "text/plain",
                                MediaCategory.DOCUMENT,
                                "/local/c.txt",
                            ),
                        ),
                    maxItemsPerPack = 2,
                )

            assertEquals(2, batches.size)
            assertEquals(2, batches[0].manifest.size)
            assertEquals(1, batches[1].manifest.size)
        }
}