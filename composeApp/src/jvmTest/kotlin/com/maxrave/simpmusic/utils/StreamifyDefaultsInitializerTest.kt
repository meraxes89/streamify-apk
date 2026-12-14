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

        StreamifyDefaultsInitializer.initialize(ds, onResetBestPart = null)

        // No legacy provider key is written any more: the ladder is the path, and
        // the fake store's untouched value (SIMPMUSIC) is what remains stored.
        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.TRUE, state.strings["streamify_defaults_v2_applied"])
        assertEquals(DataStoreManager.TRUE, ds.enableLiquidGlass.first())
        assertEquals(DataStoreManager.TRUE, state.strings[StreamifyDefaultsInitializer.LIQUID_GLASS_DEFAULT_V1_KEY])
        assertEquals(DataStoreManager.TRUE, state.strings[com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController.PREF_KEY_SOVEREIGN_GRAPHICS_BETA])
        assertEquals(DataStoreManager.TRUE, state.jioSaavnEnabled)
        assertEquals(DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC, state.nowPlayingStyle)
        assertEquals(DataStoreManager.TRUE, state.strings[StreamifyDefaultsInitializer.DEFAULTS_V5_ALL_APPLIED_KEY])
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

        StreamifyDefaultsInitializer.initialize(ds, waitForInteractiveReady = false, onResetBestPart = null)

        assertEquals(DataStoreManager.THEME_COLOR_CUSTOM, ds.themeColorSource.first())
    }

    @Test
    fun existingExplicitLiquidGlassDisableSurvivesAfterV5Sentinel() = runBlocking {
        val state =
            FakePrefsState(
                enableLiquidGlass = DataStoreManager.FALSE,
                strings =
                    mutableMapOf(
                        "streamify_defaults_v2_applied" to DataStoreManager.TRUE,
                        StreamifyDefaultsInitializer.LIQUID_GLASS_DEFAULT_V1_KEY to DataStoreManager.TRUE,
                        StreamifyDefaultsInitializer.DEFAULTS_V5_ALL_APPLIED_KEY to DataStoreManager.TRUE,
                    ),
            )
        val ds = fakeDataStore(state)

        StreamifyDefaultsInitializer.initialize(ds, onResetBestPart = null)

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

        StreamifyDefaultsInitializer.initialize(ds, waitForInteractiveReady = false, onResetBestPart = null)

        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
    }

    @Test
    fun upgradeFromV3SentinelAppliesV200DefaultsOnce() = runBlocking {
        val state =
            FakePrefsState(
                lyricsProvider = DataStoreManager.SIMPMUSIC,
                enableLiquidGlass = DataStoreManager.FALSE,
                jioSaavnEnabled = DataStoreManager.FALSE,
                nowPlayingStyle = DataStoreManager.NOW_PLAYING_STYLE_SPOTIFY,
                strings = mutableMapOf(
                    "streamify_defaults_v3_all_applied" to DataStoreManager.TRUE,
                    com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController.PREF_KEY_SOVEREIGN_GRAPHICS_BETA to DataStoreManager.FALSE,
                ),
            )
        val ds = fakeDataStore(state)
        var bestPartResetCount = 0

        StreamifyDefaultsInitializer.initialize(
            ds,
            waitForInteractiveReady = false,
            onResetBestPart = { bestPartResetCount++ },
        )

        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.TRUE, ds.enableLiquidGlass.first())
        assertEquals(DataStoreManager.TRUE, state.jioSaavnEnabled)
        assertEquals(DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC, state.nowPlayingStyle)
        assertEquals(DataStoreManager.TRUE, state.strings[com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController.PREF_KEY_SOVEREIGN_GRAPHICS_BETA])
        assertEquals(1, bestPartResetCount)
        assertEquals(DataStoreManager.TRUE, state.strings[StreamifyDefaultsInitializer.DEFAULTS_V5_ALL_APPLIED_KEY])
    }

    @Test
    fun repeatLaunchWithV5SentinelPerformsZeroWrites() = runBlocking {
        val state =
            FakePrefsState(
                lyricsProvider = DataStoreManager.SIMPMUSIC,
                strings = mutableMapOf(StreamifyDefaultsInitializer.DEFAULTS_V5_ALL_APPLIED_KEY to DataStoreManager.TRUE),
            )
        val ds = fakeDataStore(state)
        var bestPartResetCount = 0

        StreamifyDefaultsInitializer.initialize(
            ds,
            waitForInteractiveReady = false,
            onResetBestPart = { bestPartResetCount++ },
        )

        assertEquals(DataStoreManager.SIMPMUSIC, ds.lyricsProvider.first())
        assertEquals(DataStoreManager.FALSE, ds.enableLiquidGlass.first())
        assertEquals(0, bestPartResetCount)
    }

    private class FakePrefsState(
        var lyricsProvider: String = DataStoreManager.SIMPMUSIC,
        var localTrackingEnabled: String = DataStoreManager.FALSE,
        var quality: String = QUALITY.items[0].toString(),
        var downloadQuality: String = QUALITY.items[0].toString(),
        var videoQuality: String = VIDEO_QUALITY.items[0].toString(),
        var enableLiquidGlass: String = DataStoreManager.FALSE,
        var jioSaavnEnabled: String = DataStoreManager.FALSE,
        var nowPlayingStyle: String = DataStoreManager.NOW_PLAYING_STYLE_SPOTIFY,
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
                "getJioSaavnEnabled" -> flowOf(state.jioSaavnEnabled)
                "setJioSaavnEnabled" -> {
                    state.jioSaavnEnabled =
                        if (args[0] as Boolean) DataStoreManager.TRUE else DataStoreManager.FALSE
                    Unit
                }
                "getNowPlayingStyle" -> flowOf(state.nowPlayingStyle)
                "setNowPlayingStyle" -> {
                    state.nowPlayingStyle = args[0] as String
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
                "setVideoDownloadQuality",
                "setLyricsStyle",
                "setAMAnimatedArtwork",
                "setLocation",
                "setChartKey",
                -> Unit
                else -> if (kotlinx.coroutines.flow.Flow::class.java.isAssignableFrom(method.returnType)) flowOf("") else Unit
            }
        } as DataStoreManager
}
