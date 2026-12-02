package com.maxrave.simpmusic.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import com.kmpalette.PaletteState
import com.kmpalette.palette.graphics.Palette
import com.maxrave.simpmusic.extension.getColorFromPalette
import com.maxrave.simpmusic.extension.rgbFactor
import com.maxrave.simpmusic.extension.toImmersiveBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Extracted color tokens for an artwork URL, cached across navigation transitions
 * so returning screens (e.g. Home) hydrate their header tint synchronously on Frame 0.
 */
data class ExtractedArtworkPalette(
    val dominantColor: Color,
    val lightHeaderTint: Color,
    val darkHeaderTint: Color,
    val lightImmersiveBg: Color,
    val darkImmersiveBg: Color,
) {
    fun headerTint(isLightTheme: Boolean): Color = if (isLightTheme) lightHeaderTint else darkHeaderTint

    fun immersiveBackground(isDark: Boolean): Color = if (isDark) darkImmersiveBg else lightImmersiveBg
}

/**
 * Bounded LRU cache (capacity [DEFAULT_CAPACITY]) mapping artwork URLs to extracted
 * [ExtractedArtworkPalette] values. Reads/writes happen on the caller thread (Main),
 * while [Palette] quantization runs on [Dispatchers.Default].
 */
class ArtworkPaletteCache(
    private val maxEntries: Int = DEFAULT_CAPACITY,
) {
    private val entries = LinkedHashMap<String, ExtractedArtworkPalette>()
    private val order = ArrayDeque<String>()
    private val extractMutex = Mutex()

    /**
     * Pure read of the cached palette for [url] without mutating LRU order,
     * safe to call during composition.
     */
    fun peek(url: String?): ExtractedArtworkPalette? {
        val key = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return entries[key]
    }

    /**
     * Reads the cached palette for [url] and refreshes its LRU recency.
     */
    fun touch(url: String?): ExtractedArtworkPalette? {
        val key = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val existing = entries[key] ?: return null
        order.remove(key)
        order.addLast(key)
        return existing
    }

    fun put(
        url: String,
        palette: ExtractedArtworkPalette,
    ) {
        val key = url.trim()
        if (key.isEmpty()) return
        if (entries.containsKey(key)) {
            entries[key] = palette
            order.remove(key)
            order.addLast(key)
            return
        }
        if (order.size >= maxEntries) {
            val oldest = order.removeFirstOrNull()
            if (oldest != null) {
                entries.remove(oldest)
            }
        }
        order.addLast(key)
        entries[key] = palette
    }

    suspend fun getOrExtract(
        url: String,
        bitmap: ImageBitmap,
    ): ExtractedArtworkPalette {
        return extractMutex.withLock {
            touch(url)?.let { return@withLock it }
            val extracted = withContext(Dispatchers.Default) {
                val state = PaletteState()
                state.generate(bitmap)
                fromPalette(state.palette)
            }
            put(url, extracted)
            extracted
        }
    }

    fun size(): Int = entries.size

    fun clear() {
        entries.clear()
        order.clear()
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 128

        val shared: ArtworkPaletteCache = ArtworkPaletteCache()

        fun fromPalette(palette: Palette?): ExtractedArtworkPalette {
            val dominant = palette.getColorFromPalette()
            return ExtractedArtworkPalette(
                dominantColor = dominant,
                lightHeaderTint = lerp(dominant, Color.White, 0.85f),
                darkHeaderTint = dominant.rgbFactor(0.3f),
                lightImmersiveBg = palette.toImmersiveBackground(isDark = false),
                darkImmersiveBg = palette.toImmersiveBackground(isDark = true),
            )
        }
    }
}
