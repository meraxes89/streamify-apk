package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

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
        if (url != null) {
            this.url = url
            this.bitmap = bitmap
        }
    }
}

val LocalPlayerArtworkHandoff = staticCompositionLocalOf<PlayerArtworkHandoff?> { null }
