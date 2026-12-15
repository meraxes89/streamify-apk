package com.streamify.vault.ui.thumbnail

import coil3.fetch.FetchResult
import coil3.fetch.SourceFetchResult
import coil3.request.ImageRequest
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
        assertEquals("vault-thumb:file-1:v42", VaultThumbnailRequest(item()).toString())
    }

    @Test
    fun fetchReturnsBytesAsWebpSource() =
        runTest {
            val request =
                ImageRequest
                    .Builder()
                    .data(VaultThumbnailRequest(item()))
                    .build()
            val fetcher = VaultThumbnailFetcher(StubProvider(byteArrayOf(1, 2, 3)), request)

            val result = fetcher.fetch()

            assertIs<SourceFetchResult>(result)
            assertEquals("image/webp", result.mimeType)
            assertEquals(listOf(1.toByte(), 2.toByte(), 3.toByte()), result.source.readByteArray().toList())
        }

    @Test
    fun fetchErrorsWhenProviderHasNoThumbnail() =
        runTest {
            val request =
                ImageRequest
                    .Builder()
                    .data(VaultThumbnailRequest(item()))
                    .build()
            val fetcher = VaultThumbnailFetcher(StubProvider(null), request)

            val result = fetcher.fetch()

            assertTrue(result is FetchResult.Error)
        }

    @Test
    fun factoryOnlyClaimsVaultThumbnailRequests() {
        val factory = VaultThumbnailFetcher.Factory(StubProvider(null))
        val request =
            ImageRequest
                .Builder()
                .data("https://example.invalid/thumb.webp")
                .build()

        assertEquals(null, factory.create(request, emptyList(), coil3.request.Options()))
    }
}