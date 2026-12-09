package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import com.materialkolor.PaletteStyle
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.themeColorOrNull
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.expect.ui.toReadableBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

private const val SEED_CACHE_CAPACITY = 128
private const val SEED_SAMPLE_PX = 64

internal object ArtworkThemeSeedCache {
    private val entries = LinkedHashMap<String, Color>()
    private val order = ArrayDeque<String>()

    fun peek(url: String?): Color? {
        val key = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return entries[key]
    }

    fun put(
        url: String,
        color: Color,
    ) {
        val key = url.trim()
        if (key.isEmpty()) return
        if (entries.containsKey(key)) {
            entries[key] = color
            order.remove(key)
            order.addLast(key)
            return
        }
        if (order.size >= SEED_CACHE_CAPACITY) {
            order.removeFirstOrNull()?.let { entries.remove(it) }
        }
        order.addLast(key)
        entries[key] = color
    }
}

/**
 * Extracts a Material You scored seed color from [bitmap] after converting it into a software
 * readable copy so Android `HARDWARE` bitmaps never fail pixel reads.
 */
internal fun extractThemeSeedColor(
    bitmap: ImageBitmap,
    sampleSize: Int = SEED_SAMPLE_PX,
): Color? =
    runCatching {
        bitmap.toReadableBitmap(sampleSize, sampleSize).themeColorOrNull()
    }.getOrNull()

/**
 * Extracts and caches a seed [Color] for [cacheKey] at [sampleSize], consulting
 * [ArtworkThemeSeedCache] with `"$cacheKey#$sampleSize"` so M3E / adjacent pager pages
 * do not re-run quantize + scoring on the same track.
 */
internal suspend fun getOrExtractSampledThemeSeedColor(
    cacheKey: String,
    bitmap: ImageBitmap,
    sampleSize: Int,
): Color? {
    val scopedKey = "$cacheKey#$sampleSize"
    ArtworkThemeSeedCache.peek(scopedKey)?.let { return it }
    val extracted =
        withContext(Dispatchers.Default) {
            extractThemeSeedColor(bitmap, sampleSize)
        }
    if (extracted != null) {
        ArtworkThemeSeedCache.put(scopedKey, extracted)
    }
    return extracted
}

private suspend fun extractAndCacheArtworkSeed(
    platformContext: PlatformContext,
    normalizedUrl: String,
): Color? {
    ArtworkThemeSeedCache.peek(normalizedUrl)?.let { return it }

    val imageLoader = SingletonImageLoader.get(platformContext)
    // Fast path: reuse an already-decoded bitmap from Coil's default memory cache
    // (populated by MiniPlayer / NowPlaying / Home) without triggering a second fetch.
    val cachedImage =
        imageLoader.memoryCache?.get(MemoryCache.Key("artwork-colors:$normalizedUrl"))?.image
            ?: imageLoader.memoryCache?.get(MemoryCache.Key(normalizedUrl))?.image
    val rawBitmap =
        cachedImage?.toImageBitmap()
            ?: run {
                val result =
                    runCatching {
                        val request =
                            ImageRequest
                                .Builder(platformContext)
                                .data(normalizedUrl)
                                .size(SEED_SAMPLE_PX, SEED_SAMPLE_PX)
                                .precision(Precision.EXACT)
                                .memoryCacheKey("artwork-colors:$normalizedUrl")
                                .diskCacheKey(normalizedUrl)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .build()
                        imageLoader.execute(request) as? SuccessResult
                    }.getOrNull()
                result?.image?.toImageBitmap()
            }
            ?: return null

    val extracted =
        withContext(Dispatchers.Default) {
            val readable = runCatching { rawBitmap.toReadableBitmap(SEED_SAMPLE_PX, SEED_SAMPLE_PX) }.getOrNull()
                ?: return@withContext null
            runCatching { readable.themeColorOrNull() }.getOrNull()
                ?: ArtworkPaletteCache.shared
                    .getOrExtract(normalizedUrl, readable)
                    .dominantColor
                    .takeIf { it.alpha > 0f && it != Color.Black }
        } ?: return null

    ArtworkThemeSeedCache.put(normalizedUrl, extracted)
    return extracted
}

/**
 * Extracts and caches a seed [Color] from [artworkUrl] using a 64x64 Coil request (with memory-cache
 * reuse) and optionally prefetches [nextArtworkUrl] into [ArtworkThemeSeedCache] for instant skips.
 * Returns `null` when [enabled] is false or [artworkUrl] is blank.
 */
@Composable
fun rememberArtworkSeedColor(
    artworkUrl: String?,
    enabled: Boolean,
    nextArtworkUrl: String? = null,
): Color? {
    val normalizedUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() }
    val nextNormalizedUrl = nextArtworkUrl?.trim()?.takeIf { it.isNotEmpty() && it != normalizedUrl }
    val platformContext = LocalPlatformContext.current
    // Retain the previous song's seed while extracting the next song's artwork so the app
    // transitions directly Song A -> Song B instead of flashing through the default theme.
    var seedColor by remember { mutableStateOf<Color?>(null) }
    val cachedSeed = if (enabled && normalizedUrl != null) ArtworkThemeSeedCache.peek(normalizedUrl) else null

    LaunchedEffect(enabled, normalizedUrl) {
        if (!enabled || normalizedUrl == null) {
            seedColor = null
            return@LaunchedEffect
        }
        extractAndCacheArtworkSeed(platformContext, normalizedUrl)?.let { extracted ->
            seedColor = extracted
        }
    }

    LaunchedEffect(enabled, nextNormalizedUrl) {
        if (!enabled || nextNormalizedUrl == null) return@LaunchedEffect
        extractAndCacheArtworkSeed(platformContext, nextNormalizedUrl)
    }

    return if (enabled && normalizedUrl != null) (cachedSeed ?: seedColor) else null
}
