package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.window
import org.w3c.dom.events.Event

@Composable
actual fun rememberIsReducedMotionEnabled(): Boolean {
    val mediaQuery = remember {
        runCatching { window.matchMedia("(prefers-reduced-motion: reduce)") }.getOrNull()
    }
    var reduced by remember(mediaQuery) {
        mutableStateOf(mediaQuery?.matches ?: false)
    }
    DisposableEffect(mediaQuery) {
        if (mediaQuery == null) {
            onDispose {}
        } else {
            val listener: (Event) -> Unit = {
                reduced = mediaQuery.matches
            }
            mediaQuery.addEventListener("change", listener)
            onDispose {
                mediaQuery.removeEventListener("change", listener)
            }
        }
    }
    return reduced
}
