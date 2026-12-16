package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.LocalResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class LocalPlaylistViewModelDeleteSyncIdTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin {
            modules(
                module {
                    single<MediaPlayerHandler> {
                        Proxy.newProxyInstance(
                            MediaPlayerHandler::class.java.classLoader,
                            arrayOf(MediaPlayerHandler::class.java),
                        ) { _, _, _ -> null } as MediaPlayerHandler
                    }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        stopKoin()
    }

    @Test
    fun resolveCloudDeleteSyncIdRejectsBlankAndLegacyDeterministicPrefix() {
        assertNull(resolveCloudDeleteSyncId(null))
        assertNull(resolveCloudDeleteSyncId(""))
        assertNull(resolveCloudDeleteSyncId("   "))
        assertNull(resolveCloudDeleteSyncId("00000000-0000-4000-8000-000000000001"))
        assertNull(resolveCloudDeleteSyncId("00000000-0000-4000-8000-000000000043"))
    }

    @Test
    fun resolveCloudDeleteSyncIdPreservesDurableUuid() {
        val uuid = "a1b2c3d4-e5f6-4789-8012-3456789abcde"
        assertEquals(uuid, resolveCloudDeleteSyncId(uuid))
        assertEquals(uuid, resolveCloudDeleteSyncId("  $uuid  "))
    }

    @Test
    fun deletePlaylistCompletesCleanlyWhenSyncIdIsMissingOrLegacyDeterministic() =
        runTest(testDispatcher) {
            var deletedLocalId: Long? = null
            val playlistRepo =
                Proxy.newProxyInstance(
                    LocalPlaylistRepository::class.java.classLoader,
                    arrayOf(LocalPlaylistRepository::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "getLocalPlaylist" ->
                            flowOf(
                                LocalResource.Success(
                                    LocalPlaylistEntity(
                                        id = 42L,
                                        title = "Offline Only",
                                        syncId = null,
                                    ),
                                ),
                            )
                        "deleteLocalPlaylist" -> {
                            deletedLocalId = args?.get(0) as? Long
                            flowOf(LocalResource.Success("Deleted"))
                        }
                        else -> flowOf<Any?>(null)
                    }
                } as LocalPlaylistRepository

            val dataStore =
                Proxy.newProxyInstance(
                    DataStoreManager::class.java.classLoader,
                    arrayOf(DataStoreManager::class.java),
                ) { _, method, _ ->
                    when (method.name) {
                        "getLocalPlaylistFilter", "localPlaylistFilter" -> MutableStateFlow("")
                        else -> flowOf<Any?>(null)
                    }
                } as DataStoreManager

            val songRepo =
                Proxy.newProxyInstance(
                    SongRepository::class.java.classLoader,
                    arrayOf(SongRepository::class.java),
                ) { _, _, _ -> flowOf<Any?>(null) } as SongRepository

            val vm =
                LocalPlaylistViewModel(
                    dataStoreManager = dataStore,
                    songRepository = songRepo,
                    localPlaylistRepository = playlistRepo,
                )

            vm.deletePlaylist(42L)
            advanceUntilIdle()
            withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    while (deletedLocalId == null) {
                        delay(10L)
                    }
                }
            }

            assertEquals(42L, deletedLocalId)
        }
}
