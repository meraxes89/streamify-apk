package com.maxrave.simpmusic.ui.widget

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.maxrave.logger.Logger

/** Transport actions triggered from Glance widget buttons. */
enum class WidgetTransportAction {
    PLAY_PAUSE,
    NEXT,
    PREVIOUS,
}

/**
 * Cold-start-safe transport dispatcher for Glance widgets.
 *
 * Uses a short-lived [MediaController] bound to `SimpleMediaService` so tapping Play
 * after task swipe-away wakes the service through Media3's standard IPC contract and
 * enters `PlaybackCommandArbiter(CommandSource.MEDIA_SESSION)`, then always releases
 * the controller future in `finally`.
 */
object WidgetMediaController {
    private const val TAG = "WidgetMediaController"
    private const val SERVICE_CLASS = "com.maxrave.media3.service.SimpleMediaService"

    fun send(
        context: Context,
        action: WidgetTransportAction,
    ) {
        val appContext = context.applicationContext
        val token = SessionToken(appContext, ComponentName(appContext, SERVICE_CLASS))
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener(
            {
                try {
                    val controller = future.get()
                    when (action) {
                        WidgetTransportAction.PLAY_PAUSE -> {
                            if (controller.isPlaying || controller.playWhenReady) {
                                controller.pause()
                            } else {
                                controller.play()
                            }
                        }
                        WidgetTransportAction.NEXT -> controller.seekToNext()
                        WidgetTransportAction.PREVIOUS -> controller.seekToPrevious()
                    }
                } catch (e: Exception) {
                    Logger.w(TAG, "Widget transport $action failed: ${e.message}")
                } finally {
                    MediaController.releaseFuture(future)
                }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }
}
