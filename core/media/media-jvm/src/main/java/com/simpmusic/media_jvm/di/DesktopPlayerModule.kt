package com.simpmusic.media_jvm.di

import com.maxrave.common.Config.PROCESS_SCOPE
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.notification.DesktopNotificationManager
import com.maxrave.domain.repository.CacheRepository
import com.simpmusic.media_jvm.download.DownloadUtils
import com.simpmusic.media_jvm.mpv.MpvPlayerAdapter
import com.simpmusic.media_jvm.notification.NucleusDesktopNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.module

private const val DESKTOP_PLAYER_SCOPE = "desktopPlayerScope"

private val desktopPlayerModule =
    module {
        // Non-cancellable process scope for shared core/data consumers (CommonRepositoryImpl,
        // ListenTogether*, and JvmMediaPlayerHandlerImpl). Keeps Desktop-Player-Thread isolated
        // from DB and network work.
        single<CoroutineScope>(qualifier = named(PROCESS_SCOPE)) {
            CoroutineScope(Dispatchers.Default + SupervisorJob())
        }

        single<CoroutineScope>(qualifier = named(DESKTOP_PLAYER_SCOPE)) {
            // Single-thread dispatcher: serializes all MpvPlayerAdapter operations onto one thread
            // so the adapter's state machine never races with itself. libmpv is thread-safe on its
            // own, but the adapter's playlist/crossfade state still assumes a single writer.
            // UI listener notifications are dispatched to Dispatchers.Main separately.
            val playerDispatcher = Executors.newSingleThreadExecutor { r ->
                Thread(r, "Desktop-Player-Thread").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            CoroutineScope(playerDispatcher + SupervisorJob())
        }

        single<MpvPlayerAdapter> {
            MpvPlayerAdapter(
                coroutineScope = get(named(DESKTOP_PLAYER_SCOPE)),
                dataStoreManager = get(),
                streamRepository = get(),
            )
        }

        // ---- Active playback backend ----
        single<MediaPlayerInterface> {
            get<MpvPlayerAdapter>()
        }

        single<CacheRepository> {
            object : CacheRepository {
                override suspend fun getCacheSize(cacheName: String): Long = 0L

                override fun clearCache(cacheName: String) {}

                override suspend fun getAllCacheKeys(cacheName: String): List<String> = emptyList()

                // mpv streams straight from the network; Desktop keeps no song cache on disk.
                override suspend fun getFullyCachedSongIds(): List<String> = emptyList()

                override suspend fun removeCachedSong(videoId: String) {}
            }
        }
        single<DesktopNotificationManager> {
            NucleusDesktopNotificationManager(
                dataStoreManager = get(),
            )
        }
        single<DownloadHandler> {
            DownloadUtils(
                dataStoreManager = get(),
                streamRepository = get(),
                songRepository = get(),
                desktopNotificationManager = get(),
            )
        }
    }

fun loadDesktopPlayerModule() = loadKoinModules(desktopPlayerModule)
