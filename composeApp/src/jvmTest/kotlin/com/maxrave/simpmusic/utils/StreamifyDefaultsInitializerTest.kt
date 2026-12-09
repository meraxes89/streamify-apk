package com.maxrave.simpmusic.utils

import com.maxrave.common.QUALITY
import com.maxrave.common.VIDEO_QUALITY
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamifyDefaultsInitializerTest {
    @Test
    fun freshInstallDoesNotWriteLegacyLyricsProvider() = runBlocking {
        val state = FakePrefsState()
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds)

        // No legacy provider key is written any more: the ladder is the path, and
        // the fake store's untouched value (SIMPMUSIC) is what remains stored.
        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.TRUE, state.strings["streamify_defaults_v2_applied"])
        assertEquals(DataStoreManager.TRUE, ds.enableLiquidGlass.first())
        assertEquals(DataStoreManager.TRUE, state.strings[StreamifyDefaultsInitializer.LIQUID_GLASS_DEFAULT_V1_KEY])
        assertEquals(com.maxrave.simpmusic.ui.theme.THEME_COLOR_ALBUM_ART, ds.themeColorSource.first())
        assertEquals(DataStoreManager.TRUE, state.strings[StreamifyDefaultsInitializer.ALBUM_ART_THEME_DEFAULT_V1_KEY])
    }

    @Test
    fun existingExplicitCustomThemeColorSurvivesInitialization() = runBlocking {
        val state =
            FakePrefsState(
                themeColorSource = DataStoreManager.THEME_COLOR_CUSTOM,
                strings = mutableMapOf("streamify_defaults_v3_all_applied" to DataStoreManager.TRUE),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds, waitForInteractiveReady = false)

        assertEquals(DataStoreManager.THEME_COLOR_CUSTOM, ds.themeColorSource.first())
    }

    @Test
    fun existingExplicitLiquidGlassDisableSurvivesInitialization() = runBlocking {
        val state =
            FakePrefsState(
                enableLiquidGlass = DataStoreManager.FALSE,
                strings =
                    mutableMapOf(
                        "streamify_defaults_v2_applied" to DataStoreManager.TRUE,
                        StreamifyDefaultsInitializer.LIQUID_GLASS_DEFAULT_V1_KEY to DataStoreManager.TRUE,
                    ),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds)

        assertEquals(DataStoreManager.FALSE, ds.enableLiquidGlass.first())
    }

    @Test
    fun existingExplicitLyricsProviderChoiceSurvivesInitialization() = runBlocking {
        val state =
            FakePrefsState(
                lyricsProvider = DataStoreManager.SIMPMUSIC,
                strings = mutableMapOf("streamify_defaults_v2_applied" to DataStoreManager.TRUE),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds, waitForInteractiveReady = false)

        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
    }

    @Test
    fun repeatLaunchWithV3SentinelPerformsZeroWrites() = runBlocking {
        val state =
            FakePrefsState(
                lyricsProvider = DataStoreManager.SIMPMUSIC,
                strings = mutableMapOf("streamify_defaults_v3_all_applied" to DataStoreManager.TRUE),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds, waitForInteractiveReady = false)

        // With the v3 sentinel set, none of the legacy keys or lyricsProvider are overwritten.
        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.FALSE, ds.enableLiquidGlass.first())
    }

    private class FakePrefsState(
        var lyricsProvider: String = DataStoreManager.SIMPMUSIC,
        var localTrackingEnabled: String = DataStoreManager.FALSE,
        var quality: String = QUALITY.items[0].toString(),
        var downloadQuality: String = QUALITY.items[0].toString(),
        var videoQuality: String = VIDEO_QUALITY.items[0].toString(),
        var enableLiquidGlass: String = DataStoreManager.FALSE,
        var themeColorSource: String = DataStoreManager.THEME_COLOR_DEFAULT,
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
                "getEnableLiquidGlass" -> flowOf(state.enableLiquidGlass)
                "setEnableLiquidGlass" -> {
                    state.enableLiquidGlass =
                        if (args[0] as Boolean) DataStoreManager.TRUE else DataStoreManager.FALSE
                    Unit
                }
                "getString" -> flowOf(state.strings[args[0] as String])
                "putString" -> {
                    state.strings[args[0] as String] = args[1] as String
                    Unit
                }
                "getThemeColorSource" -> flowOf(state.themeColorSource)
                "setThemeColorSource" -> {
                    state.themeColorSource = args[0] as String
                    Unit
                }
                "setThemeMode",
                "setNormalizeVolume",
                -> Unit
                else -> flowOf<Any?>(null)
            }
        } as DataStoreManager
}
