package com.maxrave.simpmusic.expect.ui

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private fun readOrNullAnimatorScale(contentResolver: ContentResolver): Float? =
    runCatching {
        Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrNull()

@Composable
actual fun rememberIsReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    val contentResolver = context.contentResolver
    var reduceMotion by remember(contentResolver) {
        mutableStateOf(readOrNullAnimatorScale(contentResolver) == 0f)
    }
    DisposableEffect(contentResolver) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    reduceMotion = readOrNullAnimatorScale(contentResolver) == 0f
                }
            }
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { contentResolver.unregisterContentObserver(observer) }
    }
    return reduceMotion
}
