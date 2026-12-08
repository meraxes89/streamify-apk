package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import com.materialkolor.PaletteStyle
import com.materialkolor.hct.Hct
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.expect.ui.toImageBitmap

/**
 * Theme color source value for song-artwork-driven dynamic theming.
 * Stored in `DataStoreManager.themeColorSource` without modifying `core/`.
 */
const val THEME_COLOR_ALBUM_ART = "ALBUM_ART"

/**
 * Resolves the active Material 3 seed color for [AppTheme].
 */
fun resolveThemeSeedColor(
    themeColorSource: String,
    customThemeColor: Color?,
    artworkSeedColor: Color?,
    defaultSeed: Color = seed,
): Color =
    when (themeColorSource) {
        THEME_COLOR_ALBUM_ART -> artworkSeedColor ?: defaultSeed
        DataStoreManager.THEME_COLOR_CUSTOM -> customThemeColor ?: defaultSeed
        else -> defaultSeed
    }

/**
 * Adapts the MaterialKolor [PaletteStyle] to the artwork seed's HCT chroma so muted
 * covers stay tasteful while saturated covers remain vivid.
 */
fun resolveArtworkPaletteStyle(seedColor: Color): PaletteStyle {
    val chroma = Hct.fromInt(seedColor.toArgb()).chroma
    return when {
        chroma < 24.0 -> PaletteStyle.Neutral
        chroma < 48.0 -> PaletteStyle.TonalSpot
        else -> PaletteStyle.Vibrant
    }
}

/**
 * Extracts and caches a seed [Color] from [artworkUrl] using a normalized 128x128 Coil request
 * backed by [ArtworkPaletteCache.shared]. Returns `null` when [enabled] is false or [artworkUrl]
 * is blank.
 */
@Composable
fun rememberArtworkSeedColor(
    artworkUrl: String?,
    enabled: Boolean,
): Color? {
    val normalizedUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (!enabled || normalizedUrl == null) return null

    val platformContext = LocalPlatformContext.current
    var seedColor by remember(normalizedUrl) {
        mutableStateOf(ArtworkPaletteCache.shared.peek(normalizedUrl)?.dominantColor)
    }

    LaunchedEffect(normalizedUrl) {
        ArtworkPaletteCache.shared.peek(normalizedUrl)?.dominantColor?.let { cached ->
            seedColor = cached
            return@LaunchedEffect
        }
        val result =
            runCatching {
                val request =
                    ImageRequest
                        .Builder(platformContext)
                        .data(normalizedUrl)
                        .size(128, 128)
                        .precision(Precision.EXACT)
                        .memoryCacheKey("artwork-colors:$normalizedUrl")
                        .diskCacheKey(normalizedUrl)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .build()
                SingletonImageLoader.get(platformContext).execute(request) as? SuccessResult
            }.getOrNull()
        val bitmap = result?.image?.toImageBitmap() ?: return@LaunchedEffect
        seedColor = ArtworkPaletteCache.shared.getOrExtract(normalizedUrl, bitmap).dominantColor
    }

    return seedColor
}
