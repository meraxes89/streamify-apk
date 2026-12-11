package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter

/**
 * Shares the mini-player's already-decoded artwork [ImageBitmap] with the full-screen player
 * so expanding the sheet does not flash a placeholder or wait for a separate decode.
 */
@Stable
class PlayerArtworkHandoff {
    var url by mutableStateOf<String?>(null)
        private set
    var bitmap by mutableStateOf<ImageBitmap?>(null)
        private set

    fun expect(url: String?) {
        if (this.url != url) {
            this.url = url
            this.bitmap = null
        }
    }

    fun publish(
        url: String?,
        bitmap: ImageBitmap,
    ) {
        if (url == null) return
        // Retained-bitmap guardrail (#599): the handoff is the one bitmap held outside Coil's
        // bounded cache, so oversized publishes are dropped instead of pinned. Today's largest
        // publisher (displayed-size pre-decode) stays well under the cap; a dropped publish
        // keeps any prior (smaller) bitmap and expanded screens still memory-hit in Coil.
        if (!isPublishableHandoffSize(bitmap.width, bitmap.height)) return
        val current = this.bitmap
        if (this.url == url &&
            current != null &&
            bitmap.width.toLong() * bitmap.height.toLong() < current.width.toLong() * current.height.toLong()
        ) {
            return
        }
        this.url = url
        this.bitmap = bitmap
    }

    companion object {
        /** Estimated decoded-byte ceiling for a retained handoff bitmap (ARGB_8888 estimate). */
        const val MAX_HANDOFF_BITMAP_BYTES: Long = 16L * 1024 * 1024
    }
}

/** Pure publish gate for [PlayerArtworkHandoff]: estimated decoded bytes within the cap. */
internal fun isPublishableHandoffSize(
    widthPx: Int,
    heightPx: Int,
): Boolean =
    widthPx > 0 &&
        heightPx > 0 &&
        widthPx.toLong() * heightPx.toLong() * 4L <= PlayerArtworkHandoff.MAX_HANDOFF_BITMAP_BYTES

val LocalPlayerArtworkHandoff = staticCompositionLocalOf<PlayerArtworkHandoff?> { null }

/**
 * The handoff bitmap as a [BitmapPainter] when it matches [artworkUrl], else null. Expanded
 * Now Playing styles use it as their `AsyncImage` placeholder (#583): when the bitmap was
 * published from the displayed-size pre-decode it already carries the final pixels, so the
 * placeholder-to-image swap on morph-open is invisible.
 */
@Composable
fun rememberPlayerArtworkHandoffPainter(artworkUrl: String?): Painter? {
    val artworkHandoff = LocalPlayerArtworkHandoff.current
    return remember(artworkHandoff?.url, artworkHandoff?.bitmap, artworkUrl) {
        val bmp = artworkHandoff?.bitmap
        if (bmp != null && artworkHandoff.url == artworkUrl) {
            BitmapPainter(bmp)
        } else {
            null
        }
    }
}
