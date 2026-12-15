package com.streamify.vault.ui.thumbnail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.ImageRequest
import coil3.request.Options
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import okio.Buffer

/**
 * Coil model for vault thumbnails. [toString] is Coil's default cache key, so it
 * carries the item id + a version stamp (engine `updatedAtEpochMs`): re-encrypted
 * or replaced thumbs invalidate instead of serving stale bytes forever.
 */
data class VaultThumbnailRequest(
    val item: VaultUiItem,
) {
    override fun toString(): String = "vault-thumb:${item.id}:v${item.updatedAtEpochMs}"
}

/** Serves decrypted thumbnail bytes from [VaultThumbnailProvider] (WebP thumbnails). */
class VaultThumbnailFetcher(
    private val provider: VaultThumbnailProvider,
    private val request: ImageRequest,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val model =
            request.model as? VaultThumbnailRequest
                ?: return FetchResult.Error(IllegalArgumentException("Unsupported model: ${request.model}"))
        val bytes =
            provider.thumbnailBytes(model.item)
                ?: return FetchResult.Error(IllegalStateException("No thumbnail for ${model.item.id}"))
        return SourceFetchResult(
            source = Buffer().write(bytes),
            mimeType = "image/webp",
            dataSource = DataSource.DISK,
        )
    }

    class Factory(
        private val provider: VaultThumbnailProvider,
    ) : Fetcher.Factory<VaultThumbnailRequest> {
        override fun create(
            request: ImageRequest,
            allFetchers: List<Fetcher.Factory<*>>,
            options: Options,
        ): Fetcher? =
            if (request.model is VaultThumbnailRequest) {
                VaultThumbnailFetcher(provider, request)
            } else {
                null
            }
    }
}

fun vaultThumbnailImageLoader(provider: VaultThumbnailProvider): ImageLoader =
    ImageLoader
        .Builder()
        .components {
            add(VaultThumbnailFetcher.Factory(provider))
        }.build()

@Composable
fun rememberVaultThumbnailLoader(provider: VaultThumbnailProvider): ImageLoader = remember(provider) { vaultThumbnailImageLoader(provider) }