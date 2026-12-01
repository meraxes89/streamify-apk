package com.maxrave.simpmusic.utils

import com.maxrave.common.QUALITY
import com.maxrave.common.VIDEO_QUALITY
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.viewModel.YtAtvSlyrLyricsPipeline
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamifyDefaultsInitializerTest {
    @Test
    fun freshInstallSetsYtmAtvAsDefaultLyricsProvider() = runBlocking {
        val state = FakePrefsState()
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds)

        assertEquals(YtAtvSlyrLyricsPipeline.PROVIDER_KEY, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.TRUE, state.strings["streamify_defaults_v2_applied"])
    }

    @Test
    fun existingExplicitLyricsProviderChoiceSurvivesInitialization() = runBlocking {
        val state =
            FakePrefsState(
                lyricsProvider = DataStoreManager.SIMPMUSIC,
                strings = mutableMapOf("streamify_defaults_v2_applied" to DataStoreManager.TRUE),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds)

        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
    }

    private class FakePrefsState(
        var lyricsProvider: String = DataStoreManager.SIMPMUSIC,
        var localTrackingEnabled: String = DataStoreManager.FALSE,
        var quality: String = QUALITY.items[0].toString(),
        var downloadQuality: String = QUALITY.items[0].toString(),
        var videoQuality: String = VIDEO_QUALITY.items[0].toString(),
        val strings: MutableMap<String, String> = mutableMapOf(),
    )

    private fun fakeDataStore(state: FakePrefsState): DataStoreManager =
        Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getLyricsProvider" -> flowOf(state.lyricsProvider)
                "setLyricsProvider" -> {
                    state.lyricsProvider = args[0] as String
                    Unit
                }
                "getLocalTrackingEnabled" -> flowOf(state.localTrackingEnabled)
                "setLocalTrackingEnabled" -> {
                    state.localTrackingEnabled =
                        if (args[0] as Boolean) DataStoreManager.TRUE else DataStoreManager.FALSE
                    Unit
                }
                "getQuality" -> flowOf(state.quality)
                "setQuality" -> {
                    state.quality = args[0] as String
                    Unit
                }
                "getDownloadQuality" -> flowOf(state.downloadQuality)
                "setDownloadQuality" -> {
                    state.downloadQuality = args[0] as String
                    Unit
                }
                "getVideoQuality" -> flowOf(state.videoQuality)
                "setVideoQuality" -> {
                    state.videoQuality = args[0] as String
                    Unit
                }
                "getString" -> flowOf(state.strings[args[0] as String])
                "putString" -> {
                    state.strings[args[0] as String] = args[1] as String
                    Unit
                }
                "setThemeMode",
                "setThemeColorSource",
                "setNormalizeVolume",
                -> Unit
                else -> flowOf<Any?>(null)
            }
        } as DataStoreManager
}
