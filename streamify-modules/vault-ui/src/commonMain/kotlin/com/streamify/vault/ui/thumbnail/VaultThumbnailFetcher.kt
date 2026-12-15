package com.streamify.vault.ui.thumbnail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.CachePolicy
import coil3.request.Options
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import okio.Buffer
import okio.FileSystem

/**
 * Coil model for vault thumbnails. [toString] (served to Coil via
 * [VaultThumbnailKeyer]) carries the item id + a version stamp (engine
 * `updatedAtEpochMs`): re-encrypted or replaced thumbs invalidate instead of
 * serving stale bytes forever. Id only — never a filename — in cache keys.
 */
data class VaultThumbnailRequest(
    val item: VaultUiItem,
) {
    override fun toString(): String = vaultThumbnailCacheKey(this)
}

/** Pure cache-key derivation (unit-tested without Coil request plumbing). */
fun vaultThumbnailCacheKey(request: VaultThumbnailRequest): String = "vault-thumb:${request.item.id}:v${request.item.updatedAtEpochMs}"

/** Registers the versioned key with Coil; without a Keyer custom data types are uncached. */
object VaultThumbnailKeyer : Keyer<VaultThumbnailRequest> {
    override fun key(
        data: VaultThumbnailRequest,
        options: Options,
    ): String = vaultThumbnailCacheKey(data)
}

/** Serves decrypted thumbnail bytes from [VaultThumbnailProvider] (WebP thumbnails). */
class VaultThumbnailFetcher(
    private val request: VaultThumbnailRequest,
    private val fileSystem: FileSystem,
    private val provider: VaultThumbnailProvider,
) : Fetcher {
    override suspend fun fetch(): SourceFetchResult {
        val bytes =
            provider.thumbnailBytes(request.item)
                ?: throw IllegalStateException("No thumbnail for ${request.item.id}")
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), fileSystem),
            mimeType = "image/webp",
            dataSource = DataSource.MEMORY,
        )
    }

    class Factory(
        private val provider: VaultThumbnailProvider,
    ) : Fetcher.Factory<VaultThumbnailRequest> {
        override fun create(
            data: VaultThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = VaultThumbnailFetcher(data, options.fileSystem, provider)
    }
}

fun vaultThumbnailImageLoader(
    context: PlatformContext,
    provider: VaultThumbnailProvider,
): ImageLoader =
    ImageLoader
        .Builder(context)
        .diskCachePolicy(CachePolicy.DISABLED)
        .components {
            add(VaultThumbnailFetcher.Factory(provider))
            add(VaultThumbnailKeyer)
        }.build()

@Composable
fun rememberVaultThumbnailLoader(provider: VaultThumbnailProvider): ImageLoader {
    val context = LocalPlatformContext.current
    return remember(context, provider) { vaultThumbnailImageLoader(context, provider) }
}