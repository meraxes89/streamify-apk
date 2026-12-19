package com.maxrave.media3.service

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.maxrave.common.MEDIA_NOTIFICATION
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.logger.Logger
import com.maxrave.media3.R
import com.maxrave.media3.exoplayer.CrossfadeExoPlayerAdapter
import com.maxrave.media3.extension.toCommandButton
import com.maxrave.media3.session.ArtworkPlayerReleaser
import com.maxrave.media3.session.DefaultPlaybackSession
import com.maxrave.media3.session.MediaSessionReleaser
import com.maxrave.media3.session.NotificationInvalidator
import com.maxrave.media3.session.PlaybackPreferencesCache
import com.maxrave.media3.session.PlaybackSessionHost
import com.maxrave.media3.session.ReleaseReason
import com.maxrave.media3.session.SessionLifecycle
import com.maxrave.media3.session.SessionRegistryPort
import com.maxrave.media3.utils.CoilBitmapLoader
import com.maxrave.media3.utils.sizeLimitedForSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

/** Builds a fresh [MediaLibraryService.MediaLibrarySession.Callback] scoped to one playback session generation. */
@UnstableApi
internal fun interface MediaSessionCallbackFactory {
    fun create(scope: CoroutineScope): MediaLibraryService.MediaLibrarySession.Callback
}

@UnstableApi
class SimpleMediaService :
    MediaLibraryService(),
    KoinComponent {
    // Session-level player from DI: the ForwardingPlayer wrapped with Cast support in the
    // full build (plain ForwardingPlayer in the FOSS build).
    private val player: Player by inject<Player>(qualifier = named(com.maxrave.common.Config.MAIN_PLAYER))
    private val mediaPlayerInterface: MediaPlayerInterface by inject<MediaPlayerInterface>()
    private val callbackFactory: MediaSessionCallbackFactory by inject<MediaSessionCallbackFactory>()
    private val sessionHost: PlaybackSessionHost by inject<PlaybackSessionHost>()
    private val preferencesCache: PlaybackPreferencesCache by inject<PlaybackPreferencesCache>()
    private val simpleMediaServiceHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()

    private var mediaSession: MediaLibrarySession? = null
    private var artworkEnrichingPlayer: ArtworkEnrichingPlayer? = null
    private var activeSession: DefaultPlaybackSession? = null

    private val binder = MusicBinder()

    inner class MusicBinder : Binder() {
        val service: SimpleMediaService
            get() = this@SimpleMediaService

        fun setActivitySession(
            context: Context,
            activity: Class<out Activity>,
        ) {
            if (Binder.getCallingUid() != Process.myUid()) {
                Logger.w("Service", "Rejected setActivitySession from foreign uid=${Binder.getCallingUid()}")
                return
            }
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

        // Defensively replace any prior session if onCreate() ever fires again on this instance.
        activeSession?.let { previous ->
            activeSession = null
            mediaSession = null
            artworkEnrichingPlayer = null
            previous.release(ReleaseReason.SESSION_REPLACED)
        }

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

        setListener(
            object : Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    Logger.e("Service", "FGS_START_NOT_ALLOWED: pausing playback gracefully")
                    runCatching {
                        mediaSession?.player?.let { sessionPlayer ->
                            sessionPlayer.playWhenReady = false
                            sessionPlayer.pause()
                        }
                    }
                }
            },
        )

        val generation = sessionGenerationCounter.incrementAndGet()
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val sessionIoScope = CoroutineScope(sessionScope.coroutineContext + Dispatchers.IO)
        val sessionBitmapLoader = sizeLimitedForSession(this, CoilBitmapLoader(this, sessionScope))
        val sessionArtworkPlayer = ArtworkEnrichingPlayer(player, sessionBitmapLoader, sessionIoScope)
        val sessionCallback = callbackFactory.create(sessionScope)
        val librarySession =
            provideMediaLibrarySession(
                service = this,
                sessionPlayer = sessionArtworkPlayer,
                sessionBitmapLoader = sessionBitmapLoader,
                callback = sessionCallback,
            )

        artworkEnrichingPlayer = sessionArtworkPlayer
        mediaSession = librarySession

        val adapterLifecycle = mediaPlayerInterface as CrossfadeExoPlayerAdapter
        val playbackSession =
            DefaultPlaybackSession(
                generation = generation,
                sessionScope = sessionScope,
                adapter = adapterLifecycle,
                host = sessionHost,
                mediaSessionReleaser = MediaSessionReleaser { librarySession.release() },
                artworkPlayerReleaser = ArtworkPlayerReleaser { sessionArtworkPlayer.releaseArtworkLoader() },
                sessionRegistry =
                    object : SessionRegistryPort {
                        override fun addSession() {
                            this@SimpleMediaService.addSession(librarySession)
                            check(this@SimpleMediaService.isSessionAdded(librarySession)) {
                                "MediaLibrarySession failed to register with MediaSessionService"
                            }
                        }

                        override fun removeSession() {
                            this@SimpleMediaService.removeSession(librarySession)
                        }
                    },
                notificationInvalidator =
                    NotificationInvalidator { list ->
                        val commandButtonList = list.map { it.toCommandButton(this) }
                        mediaSession?.setMediaButtonPreferences(commandButtonList)
                    },
                mainThreadCheck = {
                    check(Looper.myLooper() == Looper.getMainLooper()) {
                        "PlaybackSession lifecycle methods must run on Main Looper"
                    }
                },
                onError = { step, error ->
                    Logger.e("Service", "Error during $step (gen=$generation)", error)
                },
            )
        activeSession = playbackSession
        playbackSession.start()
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
    fun release(reason: ReleaseReason = ReleaseReason.SERVICE_DESTROYED) {
        val session = activeSession ?: return
        activeSession = null
        mediaSession = null
        artworkEnrichingPlayer = null
        Logger.w("Service", "Starting release process (gen=${session.generation}, reason=$reason)")
        session.release(reason)
        Logger.w("Service", "Simple Media Service Released (gen=${session.generation})")
    }

    @UnstableApi
    override fun onDestroy() {
        Logger.w("Service", "Simple Media Service Destroyed")
        release(ReleaseReason.SERVICE_DESTROYED)
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        Logger.w("Service", "Simple Media Service Trim Memory Level: $level")
        simpleMediaServiceHandler.mayBeSaveRecentSong()
    }

    @UnstableApi
    override fun onTaskRemoved(rootIntent: Intent?) {
        Logger.w("Service", "Simple Media Service Task Removed")
        val decision = decideOnTaskRemoved()
        logTaskRemovedDecision(decision, viaFallback = false, rootComponent = rootIntent?.component?.flattenToString())
        if (decision == TaskRemovedDecision.STOP_AND_RELEASE) {
            stopAndReleaseOnTaskRemoved()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    /**
     * OEM task-removed fallback, called by `MainActivity` 300 ms after a finishing destroy when
     * no task remains — only meaningful if the platform never delivered [onTaskRemoved] (stock
     * AOSP always does, for started services). Generation-fenced: a no-op when the captured
     * generation no longer matches the active session (already handled, or a new session has
     * since attached), and [release] is idempotent, so a late platform callback stays harmless.
     */
    @UnstableApi
    fun handleTaskRemovedFallback(expectedGeneration: Long) {
        val session = activeSession ?: return
        if (expectedGeneration != 0L && session.generation != expectedGeneration) {
            Logger.w(
                "Service",
                "TASK_REMOVED_FALLBACK_SKIP sessionGen=${session.generation} expected=$expectedGeneration",
            )
            return
        }
        val decision = decideOnTaskRemoved()
        logTaskRemovedDecision(decision, viaFallback = true, rootComponent = null)
        if (decision == TaskRemovedDecision.STOP_AND_RELEASE) {
            stopAndReleaseOnTaskRemoved()
        }
    }

    private fun decideOnTaskRemoved(): TaskRemovedDecision =
        PlaybackLifecyclePolicy.decideOnTaskRemoved(
            killServiceOnExit = preferencesCache.killServiceOnExit,
            playWhenReady = mediaSession?.player?.playWhenReady == true,
            playbackState = mediaSession?.player?.playbackState ?: PlayerConstants.STATE_IDLE,
        )

    /** Structured decision-boundary line: one swipe proves poisoned-pref vs OEM-drop vs handled. */
    private fun logTaskRemovedDecision(
        decision: TaskRemovedDecision,
        viaFallback: Boolean,
        rootComponent: String?,
    ) {
        Logger.w(
            "Service",
            "TASK_REMOVED_DECISION viaFallback=$viaFallback " +
                "killPref=${preferencesCache.killServiceOnExit} " +
                "prefOrigin=${preferencesCache.killServiceOnExitOrigin} " +
                "playWhenReady=${mediaSession?.player?.playWhenReady == true} " +
                "playbackState=${mediaSession?.player?.playbackState ?: PlayerConstants.STATE_IDLE} " +
                "sessionGen=${activeSession?.generation} decision=$decision rootComponent=$rootComponent",
        )
    }

    private fun stopAndReleaseOnTaskRemoved() {
        val session = activeSession
        val sessionPlayer = mediaSession?.player
        scheduleAudioSurvivedTripwire(session, sessionPlayer)
        release(ReleaseReason.TASK_REMOVED)
        stopSelf()
    }

    /**
     * Day-2 tripwire: half a second after a STOP_AND_RELEASE decision, the captured session must
     * be RELEASED and its player silent. Anything else means audio survived a swipe-away the
     * user (and the policy) expected to end playback — logged at error level so it lands in the
     * exported app/error logs instead of silently recurring.
     */
    private fun scheduleAudioSurvivedTripwire(
        session: DefaultPlaybackSession?,
        sessionPlayer: Player?,
    ) {
        val generation = session?.generation ?: -1L
        Handler(Looper.getMainLooper()).postDelayed(
            {
                val currentGeneration = activeSession?.generation
                val sameSessionUnhandled =
                    session != null && session.lifecycle != SessionLifecycle.RELEASED
                val sameGenerationActive = currentGeneration != null && currentGeneration == generation
                val stillPlaying =
                    runCatching { sessionPlayer?.isPlaying == true }.getOrDefault(false) &&
                        (currentGeneration == null || currentGeneration == generation)
                if (sameSessionUnhandled || sameGenerationActive || stillPlaying) {
                    Logger.e(
                        "Service",
                        "TASK_REMOVED_AUDIO_SURVIVED gen=$generation activeGen=$currentGeneration " +
                            "lifecycle=${session?.lifecycle} stillPlaying=$stillPlaying " +
                            "killPref=${preferencesCache.killServiceOnExit} " +
                            "prefOrigin=${preferencesCache.killServiceOnExitOrigin}",
                    )
                }
            },
            AUDIO_SURVIVED_TRIPWIRE_DELAY_MS,
        )
    }

    // Can't inject by Koin because it depends on service and session-scoped collaborators.
    @UnstableApi
    private fun provideMediaLibrarySession(
        service: MediaLibraryService,
        sessionPlayer: Player,
        sessionBitmapLoader: BitmapLoader,
        callback: MediaLibrarySession.Callback,
    ): MediaLibrarySession =
        MediaLibrarySession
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
            }.build()

    @UnstableApi
    private class ArtworkEnrichingPlayer(
        private val delegate: Player,
        private val bitmapLoader: BitmapLoader,
        private val sessionIoScope: CoroutineScope,
    ) : ForwardingPlayer(delegate) {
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
            sessionIoScope.launch {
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
                    val enriched =
                        current
                            .buildUpon()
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
                    Logger.w(
                        "ArtworkEnrichingPlayer",
                        "Enriched $uri (${bytes.size}B, listeners=${listeners.size})",
                    )
                }
            }
        }

        fun releaseArtworkLoader() {
            delegate.removeListener(delegateListener)
            listeners.clear()
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    companion object {
        private val sessionGenerationCounter = AtomicLong(0L)
        private const val AUDIO_SURVIVED_TRIPWIRE_DELAY_MS = 500L
    }
}
