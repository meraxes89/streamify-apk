package com.maxrave.simpmusic.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.rememberDynamicColorScheme
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.expect.ui.SystemBarAppearanceEffect
import com.maxrave.simpmusic.expect.ui.platformDynamicColorScheme
import com.maxrave.simpmusic.expect.ui.rememberIsReducedMotionEnabled

/**
 * Semantic colors that sit outside the Material 3 ColorScheme.
 * Read them via [LocalAppColors] inside composables.
 */
@Immutable
data class AppColors(
    val favorite: Color,
    val lyricActive: Color,
    val shimmerBackground: Color,
    val shimmerLine: Color,
    val overlay: Color,
    val overlayHeavy: Color,
    val brainAccentPalette: List<Color>,
)

private val DarkAppColors =
    AppColors(
        favorite = favoriteColor,
        lyricActive = lyricActiveColor,
        shimmerBackground = shimmerBackground,
        shimmerLine = shimmerLine,
        overlay = overlay,
        overlayHeavy = blackMoreOverlay,
        brainAccentPalette = brainAccentPaletteDark,
    )

// Overlays stay dark in both themes: they cover artwork, where content is always light.
private val LightAppColors =
    DarkAppColors.copy(
        shimmerBackground = shimmerBackgroundLight,
        shimmerLine = shimmerLineLight,
        brainAccentPalette = brainAccentPaletteLight,
    )

val LocalAppColors = staticCompositionLocalOf { DarkAppColors }

/** The one corner every rounded artwork takes — covers, thumbnails, sleeves — as Spotify's 4dp. */
val ArtworkShape = RoundedCornerShape(4.dp)

/** True in dark theme. Provided by [AppTheme] so platform glass (blur/tint) can adapt reliably. */
val LocalIsDarkTheme = staticCompositionLocalOf { true }

/** True when the host OS or browser prefers reduced motion. Provided by [AppTheme]. */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** Collapses [spec] to [snap] when [reduceMotion] is true. */
fun <T> resolveMotionSpec(
    reduceMotion: Boolean,
    spec: FiniteAnimationSpec<T>,
): FiniteAnimationSpec<T> = if (reduceMotion) snap() else spec

/** Collapses [spec] to [snap] when [LocalReduceMotion] is active. */
@Composable
fun <T> motionSpec(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
    resolveMotionSpec(LocalReduceMotion.current, spec)

/**
 * Whether liquid-glass surfaces may actually draw glass.
 *
 * Provided by [AppTheme] from the user's setting; the default is true so previews and anything
 * composed outside [AppTheme] keep today's look. The setting row is Android-only, so Desktop always
 * provides true — its capsule player and detail-screen buttons are glass by design, with no switch.
 */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { true }

/**
 * Whether the experimental Sovereign GPU Engine beta rendering path is active.
 *
 * Default is `false` so every surface renders identically to the existing
 * Kyant/Haze/Compose baseline unless the user explicitly enables the beta flag
 * and the remote kill-switch is inactive.
 */
val LocalSovereignGraphicsBeta = staticCompositionLocalOf { false }

/**
 * The dark scheme to use for immersive screens while the app itself is on the light theme.
 * Provided by [AppTheme], consumed by [ForceDarkContent]; null only outside of [AppTheme].
 */
val LocalForcedDarkColorScheme = compositionLocalOf<ColorScheme?> { null }

/** Parses "RRGGBB" or "AARRGGBB" (optionally "#"-prefixed) into a [Color]; null if malformed. */
fun parseThemeColorHex(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    val argb =
        when (clean.length) {
            6 -> "FF$clean"
            8 -> clean
            else -> return null
        }
    return argb.toLongOrNull(16)?.let { Color(it) }
}

/**
 * Neutral surfaces for the light theme, on a pure neutral-grey ramp (R=G=B, no seed tint);
 * primary/secondary/tertiary stay seed-derived. The page background is #FAFAFA (neutral tone 98,
 * the Material 3 stance) rather than pure white: a full-bleed #FFFFFF expanse glares on a large
 * desktop window, and even Apple — who pins systemBackground to white — puts #F2F2F7 behind
 * list pages. Pure white is kept for surfaceBright/surfaceContainerLowest so cards and sheets
 * still have a brighter-than-page tier to lift onto. Dark keeps the generated neutrals (a tone-6
 * page), not AMOLED pure black.
 */
private fun ColorScheme.withNeutralLightSurfaces(): ColorScheme =
    copy(
        background = Color(0xFFFAFAFA),
        onBackground = Color(0xFF1B1B1B),
        surface = Color(0xFFFAFAFA),
        onSurface = Color(0xFF1B1B1B),
        surfaceVariant = Color(0xFFE2E2E2),
        onSurfaceVariant = Color(0xFF474747),
        surfaceTint = primary,
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFDADADA),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF7F7F7),
        surfaceContainer = Color(0xFFF1F1F1),
        surfaceContainerHigh = Color(0xFFECECEC),
        surfaceContainerHighest = Color(0xFFE6E6E6),
        outline = Color(0xFF777777),
        outlineVariant = Color(0xFFC7C7C7),
        inverseSurface = Color(0xFF303030),
        inverseOnSurface = Color(0xFFF1F1F1),
    )

private const val MIN_TEXT_CONTRAST = 4.0
private const val MIN_CONTROL_CONTRAST = 2.5

private fun Color.isOpaqueAndFinite(): Boolean = alpha >= 1f && red.isFinite() && green.isFinite() && blue.isFinite()

private fun contrastRatio(
    first: Color,
    second: Color,
): Double {
    val a = first.luminance().toDouble()
    val b = second.luminance().toDouble()
    return (max(a, b) + 0.05) / (min(a, b) + 0.05)
}

internal fun ColorScheme.isLegible(isDark: Boolean): Boolean {
    if (
        !primary.isOpaqueAndFinite() ||
        !onPrimary.isOpaqueAndFinite() ||
        !primaryContainer.isOpaqueAndFinite() ||
        !onPrimaryContainer.isOpaqueAndFinite() ||
        !secondaryContainer.isOpaqueAndFinite() ||
        !onSecondaryContainer.isOpaqueAndFinite() ||
        !background.isOpaqueAndFinite() ||
        !onBackground.isOpaqueAndFinite() ||
        !surface.isOpaqueAndFinite() ||
        !onSurface.isOpaqueAndFinite() ||
        !onSurfaceVariant.isOpaqueAndFinite() ||
        !surfaceContainerHighest.isOpaqueAndFinite()
    ) {
        return false
    }
    return (surface.luminance() < onSurface.luminance()) == isDark &&
        contrastRatio(onSurface, surface) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onBackground, background) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onSurface, surfaceContainerHighest) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onPrimary, primary) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onPrimaryContainer, primaryContainer) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onSecondaryContainer, secondaryContainer) >= MIN_TEXT_CONTRAST &&
        contrastRatio(onSurfaceVariant, surface) >= MIN_CONTROL_CONTRAST &&
        contrastRatio(primary, surface) >= MIN_CONTROL_CONTRAST
}

private inline fun ColorScheme.orIfIllegible(
    isDark: Boolean,
    fallback: () -> ColorScheme,
): ColorScheme = if (isLegible(isDark)) this else fallback()

internal fun shouldKeepDynamicLightSurfaces(
    themeColorSource: String,
    artworkSeedColor: Color?,
): Boolean = themeColorSource == THEME_COLOR_ALBUM_ART && artworkSeedColor != null

internal fun shouldUseWallpaperFallback(
    themeColorSource: String,
    artworkSeedColor: Color?,
): Boolean =
    themeColorSource == DataStoreManager.THEME_COLOR_WALLPAPER ||
        (themeColorSource == THEME_COLOR_ALBUM_ART && artworkSeedColor == null)

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AppTheme(
    themeMode: String = DataStoreManager.THEME_MODE_SYSTEM,
    themeColorSource: String = DataStoreManager.THEME_COLOR_DEFAULT,
    customThemeColor: Color? = null,
    artworkSeedColor: Color? = null,
    liquidGlassEnabled: Boolean = true,
    sovereignGraphicsBeta: Boolean = false,
    content:
        @Composable()
        () -> Unit,
) {
    val isDark = isDarkTheme(themeMode)
    val reduceMotion = rememberIsReducedMotionEnabled()
    val useAlbumArtTheme = shouldKeepDynamicLightSurfaces(themeColorSource, artworkSeedColor)
    val wallpaperScheme =
        if (shouldUseWallpaperFallback(themeColorSource, artworkSeedColor)) {
            platformDynamicColorScheme(isDark)
        } else {
            null
        }
    val seedColor =
        resolveThemeSeedColor(
            themeColorSource = themeColorSource,
            customThemeColor = customThemeColor,
            artworkSeedColor = artworkSeedColor,
        )
    val paletteStyle =
        remember(useAlbumArtTheme, seedColor) {
            if (useAlbumArtTheme) resolveArtworkPaletteStyle(seedColor) else PaletteStyle.TonalSpot
        }
    val specVersion = if (useAlbumArtTheme) ColorSpec.SpecVersion.SPEC_2025 else ColorSpec.SpecVersion.SPEC_2021
    // Light pins the neutrals to a neutral-grey ramp for static presets, while album-art dynamic
    // theming keeps seed-tinted light surfaces so every Material token shifts with the playing song.
    val colorScheme =
        (wallpaperScheme
            ?: rememberDynamicColorScheme(
                seedColor = seedColor,
                isDark = isDark,
                style = paletteStyle,
                specVersion = specVersion,
                modifyColorScheme = { cs ->
                    if (isDark || useAlbumArtTheme) cs else cs.withNeutralLightSurfaces()
                },
            )).orIfIllegible(isDark) {
            if (isDark) darkColorScheme() else lightColorScheme()
        }
    // Immersive screens stay dark even at light theme (see [ForceDarkContent]). Resolve their scheme
    // once here instead of letting every such subtree build a palette of its own.
    val forcedDarkScheme =
        if (isDark) {
            colorScheme
        } else {
            rememberDynamicColorScheme(
                seedColor = seedColor,
                isDark = true,
                style = paletteStyle,
                specVersion = specVersion,
            ).orIfIllegible(isDark = true) {
                darkColorScheme()
            }
        }
    val (animatedColorScheme, animatedForcedDarkScheme) =
        animateColorSchemePair(
            primaryScheme = colorScheme,
            forcedDarkScheme = forcedDarkScheme,
            isDark = isDark,
            reduceMotion = reduceMotion,
        )
    SystemBarAppearanceEffect(isDark)
    val baseTypography = remember(colorScheme) { typo(colorScheme = colorScheme, forceDark = false) }
    val forcedDarkTypography = remember(colorScheme) { typo(colorScheme = colorScheme, forceDark = true) }
    MaterialExpressiveTheme(
        colorScheme = animatedColorScheme,
        content = {
            CompositionLocalProvider(
                LocalRippleConfiguration provides SoftRippleConfiguration,
                LocalContentColor provides animatedColorScheme.onSurfaceVariant,
                LocalAppColors provides if (isDark) DarkAppColors else LightAppColors,
                LocalIsDarkTheme provides isDark,
                LocalReduceMotion provides reduceMotion,
                LocalForcedDarkColorScheme provides animatedForcedDarkScheme,
                LocalAppTypography provides baseTypography,
                LocalForceDarkAppTypography provides forcedDarkTypography,
                LocalLiquidGlassEnabled provides liquidGlassEnabled,
                LocalSovereignGraphicsBeta provides sovereignGraphicsBeta,
                content = content,
            )
        },
        typography = baseTypography,
    )
}

/**
 * A quieter ripple than the Material default, applied app-wide.
 *
 * Material 3's own alphas are tuned for light surfaces; on the near-black background this app
 * uses they read as a grey flash rather than a touch response. Each value is roughly 40% of
 * the default — enough to register the touch, not enough to wash the surface.
 *
 * The colour is left unspecified on purpose, so the ripple keeps deriving from LocalContentColor
 * and stays correct inside [ForceDarkContent] subtrees, which run a different scheme.
 *
 * This reaches bare `Modifier.clickable` too, not just Material components: MaterialTheme
 * already provides `material3.ripple()` as LocalIndication, and that is the one indication that
 * reads this configuration. Nothing extra has to be provided for it.
 *
 * The (color, rippleAlpha) constructor is deprecated in favour of one that also takes a `focus`,
 * but that three-argument version is internal to material3, and the two public replacements —
 * (color) and (focus, color) — drop rippleAlpha entirely. Adjusting ripple alpha therefore has
 * no non-deprecated path in this version, so the warning is suppressed rather than designed
 * around. Revisit once material3 opens up the full constructor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("DEPRECATION")
private val SoftRippleConfiguration =
    RippleConfiguration(
        // Colour is deliberately left alone. Ripple derives it from LocalContentColor, which is
        // light on the dark theme and dark on the light one — always contrasting with what it
        // covers. Pinning a dark grey here instead made the ripple paint *darker* than the black
        // surface underneath, so a tap read as a sooty smudge rather than a highlight.
        // Alpha is the only lever that softens without changing which way the contrast runs.
        rippleAlpha =
            RippleAlpha(
                draggedAlpha = 0.06f,
                focusedAlpha = 0.04f,
                hoveredAlpha = 0.03f,
                pressedAlpha = 0.04f,
            ),
    )

/**
 * Wraps immersive screens — artist, album, playlist, local playlist, podcast and the players — which
 * always draw over dark artwork and must therefore render dark even on the light theme.
 *
 * [LocalForceDarkText] alone is not enough: it only recolors text through [typo]. Icons, buttons and
 * every other Material default read [LocalContentColor] and [MaterialTheme.colorScheme], which at
 * light theme resolve to dark-on-light and turn grey and unreadable over the artwork. Providing the
 * dark scheme here fixes the whole subtree in one place.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ForceDarkContent(content: @Composable () -> Unit) {
    val darkScheme = LocalForcedDarkColorScheme.current ?: MaterialTheme.colorScheme
    MaterialExpressiveTheme(
        colorScheme = darkScheme,
        content = {
            CompositionLocalProvider(
                LocalForceDarkText provides true,
                LocalIsDarkTheme provides true,
                LocalContentColor provides darkScheme.onSurfaceVariant,
                LocalAppColors provides DarkAppColors,
                content = content,
            )
        },
        typography = typo(darkScheme, forceDark = true),
    )
}

/**
 * Resolves the stored theme mode to a plain boolean.
 *
 * Pulled out of [AppTheme] so chrome living *outside* it can ask the same question — the desktop
 * title bar is drawn before AppTheme is entered, so it has no MaterialTheme to read and would
 * otherwise need its own copy of this `when`.
 */
@Composable
fun isDarkTheme(themeMode: String): Boolean =
    when (themeMode) {
        DataStoreManager.THEME_MODE_DARK -> true
        DataStoreManager.THEME_MODE_SYSTEM -> isSystemInDarkTheme()
        else -> false // Light mode is default
    }
