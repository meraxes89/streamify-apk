package com.maxrave.media3.repository

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import com.maxrave.common.Config
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SaavnCacheKeys
import com.maxrave.media3.extension.isFullyCached
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@UnstableApi
internal class CacheRepositoryImpl(
    private val playerCache: SimpleCache,
    private val downloadCache: SimpleCache,
    private val canvasCache: SimpleCache,
) : CacheRepository {
    override suspend fun getCacheSize(cacheName: String): Long =
        when (cacheName) {
            Config.PLAYER_CACHE -> {
                playerCache.cacheSpace
            }
            Config.DOWNLOAD_CACHE -> {
                downloadCache.cacheSpace
            }
            Config.CANVAS_CACHE -> {
                canvasCache.cacheSpace
            }
            else -> 0L
        }

    override fun clearCache(cacheName: String) {
        when (cacheName) {
            Config.PLAYER_CACHE -> {
                playerCache.keys.forEach { key ->
                    playerCache.removeResource(key)
                }
            }
            Config.DOWNLOAD_CACHE -> {
                downloadCache.keys.forEach { key ->
                    downloadCache.removeResource(key)
                }
            }
            Config.CANVAS_CACHE -> {
                canvasCache.keys.forEach { key ->
                    canvasCache.removeResource(key)
                }
            }
            else -> { /* no-op */ }
        }
    }

    override suspend fun getAllCacheKeys(cacheName: String): List<String> =
        when (cacheName) {
            Config.PLAYER_CACHE -> {
                playerCache.keys.toList()
            }
            Config.DOWNLOAD_CACHE -> {
                downloadCache.keys.toList()
            }
            Config.CANVAS_CACHE -> {
                canvasCache.keys.toList()
            }
            else -> emptyList()
        }

    // SimpleCache is synchronized, and a write in progress holds its lock, so these stay off the
    // caller's thread. The video stream of a song is cached under its own prefixed key.
    override suspend fun getFullyCachedSongIds(): List<String> =
        withContext(Dispatchers.IO) {
            // Saavn bytes live under the "saavn:" namespace (#557): normalize both
            // namespaces back to the bare videoId so callers see one id per song.
            playerCache.keys
                .filter { key ->
                    !key.startsWith(MERGING_DATA_TYPE.VIDEO) && playerCache.isFullyCached(key, 0L)
                }.map { key -> key.removePrefix(SaavnCacheKeys.PREFIX) }
                .distinct()
        }

    override suspend fun removeCachedSong(videoId: String) =
        withContext(Dispatchers.IO) {
            playerCache.removeResource(videoId)
            playerCache.removeResource(MERGING_DATA_TYPE.VIDEO + videoId)
            // The Saavn namespace is a separate key (#557): deleting only the plain
            // key would orphan the upgraded copy and resurrect it on the next play.
            playerCache.removeResource(SaavnCacheKeys.of(videoId))
        }
}