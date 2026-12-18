package com.maxrave.media3.service

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.session.MediaController as PlatformMediaController
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.maxrave.common.MEDIA_NOTIFICATION
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.logger.Logger
import com.maxrave.media3.R
import com.maxrave.media3.extension.toCommandButton
import com.maxrave.media3.utils.CoilBitmapLoader
import com.maxrave.media3.utils.sizeLimitedForSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.system.exitProcess

@UnstableApi
internal class SimpleMediaService :
    MediaLibraryService(),
    KoinComponent {
    // Session-level player from DI: the ForwardingPlayer wrapped with Cast support in the
    // full build (plain ForwardingPlayer in the FOSS build).
    private val player: Player by inject<Player>(qualifier = named(com.maxrave.common.Config.MAIN_PLAYER))
    private val coilBitmapLoader: CoilBitmapLoader by inject<CoilBitmapLoader>()

    private var mediaSession: MediaLibrarySession? = null
    private var artworkEnrichingPlayer: ArtworkEnrichingPlayer? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null

    private val simpleMediaSessionCallback: MediaLibrarySession.Callback by inject<MediaLibrarySession.Callback>()

    private val simpleMediaServiceHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()

    private val binder = MusicBinder()

    inner class MusicBinder : Binder() {
        val service: SimpleMediaService
            get() = this@SimpleMediaService

        fun setActivitySession(
            context: Context,
            activity: Class<out Activity>,
        ) {
            mediaSession?.setSessionActivity(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, activity),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Logger.w("Service", "Simple Media Service Bound")
        return super.onBind(intent) ?: binder
    }

    @UnstableApi
    override fun onCreate() {
        super.onCreate()
        Logger.w("Service", "Simple Media Service Created")
        simpleMediaServiceHandler.onServiceCreated()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(
                this,
                { MEDIA_NOTIFICATION.NOTIFICATION_ID },
                MEDIA_NOTIFICATION.NOTIFICATION_CHANNEL_ID,
                R.string.notification_channel_name,
            ).apply {
                setSmallIcon(R.drawable.mono)
            },
        )

        if (mediaSession == null) {
            mediaSession =
                provideMediaLibrarySession(
                    this,
                    player,
                    simpleMediaSessionCallback,
                )
        }

        val sessionToken = SessionToken(this, ComponentName(this, SimpleMediaService::class.java))
        controllerFuture =
            MediaController.Builder(this, sessionToken).buildAsync().also { future ->
                future.addListener({ runCatching { future.get() } }, MoreExecutors.directExecutor())
            }

        simpleMediaServiceHandler.onUpdateNotification = { list ->
            val commandButtonList = list.map { it.toCommandButton(this) }
            mediaSession?.setMediaButtonPreferences(
                commandButtonList,
            )
        }
    }

    @UnstableApi
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        Logger.w("Service", "Simple Media Service Received Action: ${intent?.action}")
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    @UnstableApi
    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    @UnstableApi
    fun release() {
        if (mediaSession == null && artworkEnrichingPlayer == null) return
        Logger.w("Service", "Starting release process")
        try {
            mediaSession?.run {
                this.player.playWhenReady = false
                this.player.pause()
                this.release()
            }
            mediaSession = null
            simpleMediaServiceHandler.onServiceDestroyed()
            artworkEnrichingPlayer?.releaseArtworkLoader()
            artworkEnrichingPlayer = null
            Logger.w("Service", "Simple Media Service Released")
        } catch (e: Exception) {
            Logger.e("Service", "Error during release", e)
        }
    }

    @UnstableApi
    override fun onDestroy() {
        Logger.w("Service", "Simple Media Service Destroyed")
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        release()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        Logger.w("Service", "Simple Media Service Trim Memory Level: $level")
        simpleMediaServiceHandler.mayBeSaveRecentSong()
    }

    @UnstableApi
    override fun onTaskRemoved(rootIntent: Intent?) {
        Logger.w("Service", "Simple Media Service Task Removed")
        val decision =
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = simpleMediaServiceHandler.shouldKillServiceOnExit(),
                playWhenReady = mediaSession?.player?.playWhenReady == true,
                playbackState = mediaSession?.player?.playbackState ?: PlayerConstants.STATE_IDLE,
            )
        if (decision == TaskRemovedDecision.STOP_AND_RELEASE) {
            release()
            stopSelf()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    // Can't inject by Koin because it depend on service
    @UnstableApi
    private fun provideMediaLibrarySession(
        service: MediaLibraryService,
        player: Player,
        callback: MediaLibrarySession.Callback,
    ): MediaLibrarySession {
        val sessionBitmapLoader = sizeLimitedForSession(service, coilBitmapLoader)
        val sessionPlayer = ArtworkEnrichingPlayer(service, player, sessionBitmapLoader) { mediaSession }.also {
            artworkEnrichingPlayer = it
        }
        return MediaLibrarySession
            .Builder(
                service,
                sessionPlayer,
                callback,
            ).setId(this.javaClass.name)
            // Capped at the platform's own artwork limit so the framework never rescales the shared
            // bitmap in setMetadata — see sizeLimitedForSession (#2500). Falls back to the plain
            // loader if the limit cannot be read.
            .setBitmapLoader(sessionBitmapLoader)
            // Tapping the media notification opens whatever the session activity points at, and the
            // only other place that sets it is MainActivity's bind. A service started without that
            // bind — a headset/Bluetooth play, Android Auto, a widget, a restart after the process
            // was killed — would otherwise post a notification that opens nothing. The launcher
            // activity is resolved at runtime, so this module never has to name MainActivity.
            .apply {
                service.packageManager.getLaunchIntentForPackage(service.packageName)?.let { launch ->
                    setSessionActivity(
                        PendingIntent.getActivity(service, 0, launch, PendingIntent.FLAG_IMMUTABLE),
                    )
                }
            }
            .build()
    }

    @UnstableApi
    private class ArtworkEnrichingPlayer(
        private val context: Context,
        private val delegate: Player,
        private val bitmapLoader: BitmapLoader,
        private val sessionProvider: () -> MediaLibrarySession?,
    ) : ForwardingPlayer(delegate) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mainHandler = Handler(delegate.applicationLooper)
        private val listeners = CopyOnWriteArraySet<Player.Listener>()

        @Volatile
        private var cachedUri: Uri? = null

        @Volatile
        private var cachedBytes: ByteArray? = null

        @Volatile
        private var inFlightUri: Uri? = null

        private val delegateListener =
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) {
                    val uri = mediaItem?.mediaMetadata?.artworkUri ?: super@ArtworkEnrichingPlayer.getMediaMetadata().artworkUri
                    if (uri != null && uri != cachedUri) {
                        prefetchArtwork(uri)
                    }
                }

                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    val uri = mediaMetadata.artworkUri
                    if (mediaMetadata.artworkData == null && uri != null && uri != cachedUri) {
                        prefetchArtwork(uri)
                    }
                }
            }

        init {
            delegate.addListener(delegateListener)
        }

        override fun addListener(listener: Player.Listener) {
            listeners.add(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)
            super.removeListener(listener)
        }

        override fun getCurrentMediaItem(): MediaItem? {
            val item = super.getCurrentMediaItem() ?: return null
            val uri = item.mediaMetadata.artworkUri
            val bytes =
                if (item.mediaMetadata.artworkData == null && uri != null && uri == cachedUri) {
                    cachedBytes
                } else {
                    null
                }
            return if (bytes != null) {
                item
                    .buildUpon()
                    .setMediaMetadata(
                        item.mediaMetadata
                            .buildUpon()
                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build(),
                    ).build()
            } else {
                item
            }
        }

        override fun getMediaItemAt(index: Int): MediaItem {
            val item = super.getMediaItemAt(index)
            val uri = item.mediaMetadata.artworkUri
            val bytes =
                if (item.mediaMetadata.artworkData == null && uri != null && uri == cachedUri) {
                    cachedBytes
                } else {
                    null
                }
            return if (bytes != null) {
                item
                    .buildUpon()
                    .setMediaMetadata(
                        item.mediaMetadata
                            .buildUpon()
                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build(),
                    ).build()
            } else {
                item
            }
        }

        override fun getMediaMetadata(): MediaMetadata {
            val base = super.getMediaMetadata()
            val uri = base.artworkUri
            if (base.artworkData == null && uri != null) {
                val bytes = if (uri == cachedUri) cachedBytes else null
                if (bytes != null) {
                    return base.buildUpon()
                        .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        .build()
                }
                prefetchArtwork(uri)
            }
            return base
        }

        private fun toCompactOpaqueJpeg(source: Bitmap): ByteArray? {
            val maxDim = 512
            val w = source.width
            val h = source.height
            val scaled =
                if (w > maxDim || h > maxDim) {
                    val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
                    Bitmap.createScaledBitmap(
                        source,
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                        true,
                    )
                } else {
                    source
                }
            val opaque =
                if (scaled.config == Bitmap.Config.HARDWARE || scaled.hasAlpha()) {
                    Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888).also { outBmp ->
                        val canvas = Canvas(outBmp)
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(scaled, 0f, 0f, null)
                    }
                } else {
                    scaled
                }
            val out = ByteArrayOutputStream()
            opaque.compress(Bitmap.CompressFormat.JPEG, 85, out)
            if (opaque !== scaled && opaque !== source) opaque.recycle()
            if (scaled !== source) scaled.recycle()
            return out.toByteArray().takeIf { it.isNotEmpty() }
        }

        private fun prefetchArtwork(uri: Uri) {
            val uriStr = uri.toString()
            if (uriStr.isBlank() || uriStr == "null") return
            if (uri == inFlightUri || uri == cachedUri) return
            inFlightUri = uri
            scope.launch {
                val bytes =
                    try {
                        val bitmap = bitmapLoader.loadBitmap(uri).get()
                        toCompactOpaqueJpeg(bitmap)
                    } catch (e: Exception) {
                        Logger.w("ArtworkEnrichingPlayer", "Failed to load artwork for $uri: ${e.message}")
                        null
                    }

                mainHandler.post {
                    if (inFlightUri == uri) {
                        inFlightUri = null
                    }
                    if (bytes == null) return@post
                    val current = super.getMediaMetadata()
                    if (current.artworkUri != uri) return@post
                    cachedUri = uri
                    cachedBytes = bytes
                    val enriched = current.buildUpon()
                        .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        .build()
                    val events =
                        Player.Events(
                            FlagSet
                                .Builder()
                                .add(Player.EVENT_MEDIA_METADATA_CHANGED)
                                .build(),
                        )
                    listeners.forEach { listener ->
                        listener.onMediaMetadataChanged(enriched)
                        listener.onEvents(this@ArtworkEnrichingPlayer, events)
                    }
                    val platformKeys =
                        runCatching {
                            sessionProvider()?.platformToken?.let { token ->
                                PlatformMediaController(context, token).metadata?.keySet()?.sorted()?.joinToString(",")
                            }
                        }.getOrNull()
                    Logger.w(
                        "ArtworkEnrichingPlayer",
                        "Enriched $uri (${bytes.size}B, listeners=${listeners.size}, platformKeys=$platformKeys)",
                    )
                }
            }
        }

        fun releaseArtworkLoader() {
            delegate.removeListener(delegateListener)
            scope.cancel()
            listeners.clear()
        }
    }
}
