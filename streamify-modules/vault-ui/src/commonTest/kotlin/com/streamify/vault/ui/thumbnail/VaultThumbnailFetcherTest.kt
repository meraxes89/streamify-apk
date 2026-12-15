package com.streamify.vault.ui.thumbnail

import coil3.decode.DataSource
import coil3.fetch.SourceFetchResult
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class VaultThumbnailFetcherTest {
    private fun item() =
        VaultUiItem(
            id = "file-1",
            name = "clip.mp4",
            isFolder = false,
            category = MediaCategory.VIDEO,
            sizeBytes = 10L,
            updatedAtEpochMs = 42L,
            thumbKey = "file-1",
        )

    private class StubProvider(
        private val bytes: ByteArray?,
    ) : VaultThumbnailProvider {
        override suspend fun thumbnailBytes(item: VaultUiItem): ByteArray? = bytes
    }

    @Test
    fun cacheKeyIncludesIdAndVersion() {
        assertEquals("vault-thumb:file-1:v42", vaultThumbnailCacheKey(VaultThumbnailRequest(item())))
        assertEquals("vault-thumb:file-1:v42", VaultThumbnailRequest(item()).toString())
    }

    @Test
    fun fetchReturnsBytesAsWebpSource() =
        runTest {
            val fetcher =
                VaultThumbnailFetcher(
                    request = VaultThumbnailRequest(item()),
                    fileSystem = FileSystem.SYSTEM,
                    provider = StubProvider(byteArrayOf(1, 2, 3)),
                )

            val result = fetcher.fetch()

            assertIs<SourceFetchResult>(result)
            assertEquals("image/webp", result.mimeType)
            assertEquals(DataSource.MEMORY, result.dataSource)
            assertEquals(
                listOf(1.toByte(), 2.toByte(), 3.toByte()),
                result.source
                    .source()
                    .readByteArray()
                    .toList(),
            )
        }

    @Test
    fun fetchThrowsWhenProviderHasNoThumbnail() =
        runTest {
            val fetcher =
                VaultThumbnailFetcher(
                    request = VaultThumbnailRequest(item()),
                    fileSystem = FileSystem.SYSTEM,
                    provider = StubProvider(null),
                )

            // Coil 3 signals fetch failures by throwing (no FetchResult.Error).
            assertFailsWith<IllegalStateException> { fetcher.fetch() }
        }
}