package com.maxrave.simpmusic.utils

import com.maxrave.common.QUALITY
import com.maxrave.common.VIDEO_QUALITY
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.expect.ui.isWallpaperDynamicColorSupported
import com.maxrave.simpmusic.startup.BootStage
import com.maxrave.simpmusic.startup.ColdStartGate
import kotlinx.coroutines.flow.first

/**
 * Initializes and enforces Streamify default preferences:
 * 1. System theme mode and Album Art dynamic color (with Wallpaper fallback when idle) by default (one-time).
 * 2. Volume normalization enabled by default (one-time).
 * 3. YouTube Music (SLYR) is the default main lyrics provider (one-time).
 * 4. Analytics page is default landing destination and local tracking is enabled.
 * 5. All sound and video qualities are maxed out by default (256kbps Opus/AAC, 1080p video).
 * 6. Liquid Glass effect enabled by default (one-time).
 */
object StreamifyDefaultsInitializer {

    private const val TAG = "StreamifyDefaults"
    private const val DEFAULTS_V2_KEY = "streamify_defaults_v2_applied"
    private const val DEFAULTS_V3_ALL_APPLIED_KEY = "streamify_defaults_v3_all_applied"
    private const val DEFAULTS_V4_ALL_APPLIED_KEY = "streamify_defaults_v4_all_applied"
    const val DEFAULTS_V5_ALL_APPLIED_KEY = "streamify_defaults_v5_all_applied"
    const val LIQUID_GLASS_DEFAULT_V1_KEY = "streamify_liquid_glass_default_v1_applied"
    const val ALBUM_ART_THEME_DEFAULT_V1_KEY = "streamify_album_art_theme_default_v1_applied"

    suspend fun initialize(
        dataStoreManager: DataStoreManager,
        waitForInteractiveReady: Boolean = true,
        onResetBestPart: (suspend () -> Unit)? = {
            com.maxrave.simpmusic.data.bestpart.BestPartRepository.shared.setShowPill(true)
        },
    ) {
        try {
            if (waitForInteractiveReady &&
                ColdStartGate.stage.value != BootStage.PRE_COMPOSE &&
                ColdStartGate.stage.value != BootStage.INTERACTIVE_READY
            ) {
                ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }
            }

            // Fast path: 1 read, 0 writes on every repeat launch after all defaults have been seeded.
            if (dataStoreManager.getString(DEFAULTS_V5_ALL_APPLIED_KEY).first() == DataStoreManager.TRUE) {
                return
            }

            if (dataStoreManager.getString(DEFAULTS_V4_ALL_APPLIED_KEY).first() == DataStoreManager.TRUE) {
                applyV200FeatureDefaults(dataStoreManager, onResetBestPart)
                return
            }

            if (dataStoreManager.getString(ALBUM_ART_THEME_DEFAULT_V1_KEY).first() != DataStoreManager.TRUE) {
                val currentSource = dataStoreManager.themeColorSource.first()
                if (currentSource == DataStoreManager.THEME_COLOR_DEFAULT ||
                    currentSource == DataStoreManager.THEME_COLOR_WALLPAPER ||
                    currentSource.isBlank()
                ) {
                    Logger.d("Streamify: Enabling Album Art dynamic theme by default", TAG)
                    dataStoreManager.setThemeColorSource(com.maxrave.simpmusic.ui.theme.THEME_COLOR_ALBUM_ART)
                }
                dataStoreManager.putString(ALBUM_ART_THEME_DEFAULT_V1_KEY, DataStoreManager.TRUE)
            }

            if (dataStoreManager.getString(DEFAULTS_V3_ALL_APPLIED_KEY).first() == DataStoreManager.TRUE) {
                dataStoreManager.putString(DEFAULTS_V4_ALL_APPLIED_KEY, DataStoreManager.TRUE)
                applyV200FeatureDefaults(dataStoreManager, onResetBestPart)
                return
            }

            // 0. One-time defaults: system theme, album art color, normalize volume on.
            // Guarded by a sentinel so explicit user overrides are preserved on subsequent launches.
            if (dataStoreManager.getString(DEFAULTS_V2_KEY).first() != DataStoreManager.TRUE) {
                Logger.d("Streamify: Applying one-time theme & audio normalization defaults", TAG)
                dataStoreManager.setThemeMode(DataStoreManager.THEME_MODE_SYSTEM)
                dataStoreManager.setThemeColorSource(com.maxrave.simpmusic.ui.theme.THEME_COLOR_ALBUM_ART)
                dataStoreManager.setNormalizeVolume(true)
                dataStoreManager.putString(DEFAULTS_V2_KEY, DataStoreManager.TRUE)
            }
            if (dataStoreManager.getString(LIQUID_GLASS_DEFAULT_V1_KEY).first() != DataStoreManager.TRUE) {
                Logger.d("Streamify: Enabling Liquid Glass by default", TAG)
                dataStoreManager.setEnableLiquidGlass(true)
                dataStoreManager.putString(LIQUID_GLASS_DEFAULT_V1_KEY, DataStoreManager.TRUE)
            }
            // 1. Enable local tracking so Analytics page and Wrapped function out-of-the-box
            val isTracking = dataStoreManager.localTrackingEnabled.first()
            if (isTracking != DataStoreManager.TRUE) {
                Logger.d("Streamify: Enabling local tracking for Analytics default", TAG)
                dataStoreManager.setLocalTrackingEnabled(true)
            }

            // 3. Max out all sound qualities by default
            val currentQuality = dataStoreManager.quality.first()
            if (currentQuality == QUALITY.items[0].toString() || currentQuality.isEmpty()) {
                Logger.d("Streamify: Maxing out audio streaming quality to High Opus/AAC", TAG)
                dataStoreManager.setQuality(QUALITY.items[2].toString())
            }

            val currentDownloadQuality = dataStoreManager.downloadQuality.first()
            if (currentDownloadQuality == QUALITY.items[0].toString() || currentDownloadQuality.isEmpty()) {
                Logger.d("Streamify: Maxing out download audio quality to High Opus/AAC", TAG)
                dataStoreManager.setDownloadQuality(QUALITY.items[2].toString())
            }

            val currentVideoQuality = dataStoreManager.videoQuality.first()
            if (currentVideoQuality != VIDEO_QUALITY.items[0].toString()) {
                Logger.d("Streamify: Maxing out video quality to 1080p", TAG)
                dataStoreManager.setVideoQuality(VIDEO_QUALITY.items[0].toString())
            }

            val currentVideoDownloadQuality = dataStoreManager.videoDownloadQuality.first()
            if (currentVideoDownloadQuality != VIDEO_QUALITY.items[0].toString()) {
                Logger.d("Streamify: Maxing out video download quality to 1080p", TAG)
                dataStoreManager.setVideoDownloadQuality(VIDEO_QUALITY.items[0].toString())
            }

            // 4. Classic lyrics style default for maximum performance
            val currentLyricsStyle = dataStoreManager.lyricsStyle.first()
            if (currentLyricsStyle == DataStoreManager.LYRICS_STYLE_APPLE_MUSIC || currentLyricsStyle.isEmpty()) {
                Logger.d("Streamify: Setting default lyrics style to CLASSIC for optimal performance", TAG)
                dataStoreManager.setLyricsStyle(DataStoreManager.LYRICS_STYLE_CLASSIC)
            }

            // 5. Apple Music Animated Artwork default enabled
            val currentAnimatedArtwork = dataStoreManager.amAnimatedArtwork.first()
            if (currentAnimatedArtwork != DataStoreManager.TRUE) {
                Logger.d("Streamify: Enabling Apple Music animated artwork by default", TAG)
                dataStoreManager.setAMAnimatedArtwork(true)
            }

            // 6. Default region & charts: India (IN)
            val currentLoc = dataStoreManager.location.first()
            if (currentLoc.isEmpty() || currentLoc == "US" || currentLoc == "VN") {
                Logger.d("Streamify: Setting default region and charts to India (IN)", TAG)
                dataStoreManager.setLocation("IN")
                dataStoreManager.setChartKey("IN")
            }

            dataStoreManager.putString(DEFAULTS_V3_ALL_APPLIED_KEY, DataStoreManager.TRUE)
            dataStoreManager.putString(DEFAULTS_V4_ALL_APPLIED_KEY, DataStoreManager.TRUE)
            applyV200FeatureDefaults(dataStoreManager, onResetBestPart)
        } catch (e: Exception) {
            Logger.e("Streamify: Failed to initialize defaults: ${e.message}", TAG)
        }
    }

    private suspend fun applyV200FeatureDefaults(
        dataStoreManager: DataStoreManager,
        onResetBestPart: (suspend () -> Unit)?,
    ) {
        Logger.d("Streamify: Applying v2.0.0 feature defaults (Apple Music, Liquid Glass, Sovereign GPU, JioSaavn, Best Part)", TAG)
        dataStoreManager.setNowPlayingStyle(DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC)
        dataStoreManager.setEnableLiquidGlass(true)
        dataStoreManager.putString(LIQUID_GLASS_DEFAULT_V1_KEY, DataStoreManager.TRUE)
        dataStoreManager.putString(
            com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController.PREF_KEY_SOVEREIGN_GRAPHICS_BETA,
            DataStoreManager.TRUE,
        )
        dataStoreManager.setJioSaavnEnabled(true)
        onResetBestPart?.invoke()
        dataStoreManager.putString(DEFAULTS_V5_ALL_APPLIED_KEY, DataStoreManager.TRUE)
    }
}
