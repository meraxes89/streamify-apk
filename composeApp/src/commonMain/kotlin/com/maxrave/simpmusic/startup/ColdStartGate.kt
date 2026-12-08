package com.maxrave.simpmusic.startup

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.expect.ui.isWallpaperDynamicColorSupported
import dev.weft.boot.WeftBootGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monotonic cold-start lifecycle stages used to coordinate UI composition, GPU backdrop effects,
 * and background initialization without overlapping work during the splash entrance.
 */
enum class BootStage {
    /** System splash active; theme snapshot and auth session warming on IO. */
    PRE_COMPOSE,

    /** StreamifySplashScreen animating entrance. Heavy UI, haze, palette, and sync are held off. */
    SPLASH_ACTIVE,

    /** Splash primary morph settled; safe to pre-mount shell without haze, palette, or sync. */
    SPLASH_PREMOUNT_SHELL,

    /** Splash exit finished; full interactive mode with haze, palette, sync, and background jobs. */
    INTERACTIVE_READY,
}

/**
 * Single-owner monotonic coordinator for cold-start boot stages.
 */
object ColdStartGate {
    private val _stage = MutableStateFlow(BootStage.PRE_COMPOSE)
    val stage: StateFlow<BootStage> = _stage.asStateFlow()

    /**
     * Advances the boot stage monotonically toward [target]. Never regresses an already-reached stage.
     */
    fun advanceTo(target: BootStage) {
        while (true) {
            val current = _stage.value
            if (target.ordinal <= current.ordinal) return
            if (_stage.compareAndSet(current, target)) {
                when (target) {
                    BootStage.SPLASH_PREMOUNT_SHELL -> WeftBootGate.markFirstFrameDrawn()
                    BootStage.INTERACTIVE_READY -> WeftBootGate.markWarmed()
                    else -> Unit
                }
                return
            }
        }
    }

    /** Returns true once the gate has reached at least [target]. */
    fun isAtLeast(target: BootStage): Boolean = _stage.value.ordinal >= target.ordinal

    internal fun resetForTest(initial: BootStage = BootStage.PRE_COMPOSE) {
        _stage.value = initial
    }
}

/**
 * CompositionLocal indicating whether the cold-start entrance has finished and heavy GPU backdrop
 * layers (`hazeSource`, `layerBackdrop`) and artwork palette extraction may run.
 * Defaults to `true` so previews, tests, and secondary hosts behave normally.
 */
val LocalColdStartInteractiveReady = staticCompositionLocalOf { true }

/**
 * Pre-loaded theme preferences snapshot read before root Compose composition so [AppTheme]
 * composes once with the persisted theme instead of recomposing mid-splash.
 */
@Immutable
data class StartupThemeSnapshot(
    val themeMode: String,
    val themeColorSource: String,
    val customThemeColorHex: String,
    val enableLiquidGlass: String,
) {
    companion object {
        fun defaultForPlatform(): StartupThemeSnapshot =
            StartupThemeSnapshot(
                themeMode = DataStoreManager.THEME_MODE_SYSTEM,
                themeColorSource =
                    if (isWallpaperDynamicColorSupported()) {
                        DataStoreManager.THEME_COLOR_WALLPAPER
                    } else {
                        DataStoreManager.THEME_COLOR_DEFAULT
                    },
                customThemeColorHex = DataStoreManager.DEFAULT_THEME_COLOR_HEX,
                enableLiquidGlass = DataStoreManager.TRUE,
            )
    }
}
