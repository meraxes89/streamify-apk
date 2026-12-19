package com.maxrave.media3.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel

/** Narrow seam for registering/unregistering `MediaLibrarySession` with `MediaSessionService`. */
internal interface SessionRegistryPort {
    fun addSession()

    fun removeSession()
}

/** Narrow teardown seam for `MediaLibrarySession`, keeping [DefaultPlaybackSession] pure-JVM testable. */
internal fun interface MediaSessionReleaser {
    fun release()
}

/** Narrow teardown seam for `ArtworkEnrichingPlayer`, keeping [DefaultPlaybackSession] pure-JVM testable. */
internal fun interface ArtworkPlayerReleaser {
    fun release()
}

/** Narrow lifecycle seam implemented by `CrossfadeExoPlayerAdapter` for session-generation binding. */
internal interface SessionAdapterLifecycle {
    fun bindSession(
        generation: Long,
        sessionScope: CoroutineScope,
    )

    fun beginRelease(generation: Long)

    fun finishRelease(generation: Long)
}

/**
 * Service-owned aggregate for one playback service generation.
 *
 * Teardown follows a strict 7-step synchronous order on Main Looper so snapshot reads
 * (`currentPosition`, `audioSessionId`) remain valid during host pre-teardown, every
 * resource release is fault-isolated, and [sessionScope] is cancelled last.
 */
internal interface PlaybackSession : PlaybackSessionHandle {
    /** Transitions `CREATED -> ACTIVE`, binds the adapter runtime, and attaches to the host. */
    fun start()

    /** Idempotent 7-step synchronous teardown on Main Looper. */
    fun release(reason: ReleaseReason)
}

internal class DefaultPlaybackSession(
    override val generation: Long,
    override val sessionScope: CoroutineScope,
    private val adapter: SessionAdapterLifecycle,
    private val host: PlaybackSessionHost,
    private val mediaSessionReleaser: MediaSessionReleaser,
    private val artworkPlayerReleaser: ArtworkPlayerReleaser,
    private val sessionRegistry: SessionRegistryPort? = null,
    override val notificationInvalidator: NotificationInvalidator? = null,
    private val mainThreadCheck: () -> Unit = {},
    private val onError: (step: String, error: Throwable) -> Unit = { _, _ -> },
) : PlaybackSession {
    @Volatile
    override var lifecycle: SessionLifecycle = SessionLifecycle.CREATED
        private set

    override fun start() {
        mainThreadCheck()
        if (lifecycle != SessionLifecycle.CREATED) return
        lifecycle = SessionLifecycle.ACTIVE
        sessionRegistry?.addSession()
        adapter.bindSession(generation, sessionScope)
        host.attachSession(this)
    }

    override fun release(reason: ReleaseReason) {
        // Step 1: Main-Looper guard & terminal latch (strictly idempotent).
        mainThreadCheck()
        if (lifecycle == SessionLifecycle.RELEASING || lifecycle == SessionLifecycle.RELEASED) {
            return
        }
        lifecycle = SessionLifecycle.RELEASING

        try {
            // Step 2: Freeze transport immediately while keeping read-only snapshot state alive.
            runCatching { adapter.beginRelease(generation) }
                .onFailure { onError("adapter.beginRelease", it) }

            // Step 3: Host pre-teardown (snapshot persistence on processScope, AudioEffects, cancel handler jobs).
            runCatching { host.onSessionReleasing(generation, reason) }
                .onFailure { onError("host.onSessionReleasing", it) }

            // Step 4: Unregister from MediaSessionService, then release MediaLibrarySession and ArtworkEnrichingPlayer.
            runCatching { sessionRegistry?.removeSession() }
                .onFailure { onError("sessionRegistry.removeSession", it) }
            runCatching { mediaSessionReleaser.release() }
                .onFailure { onError("mediaSession.release", it) }
            runCatching { artworkPlayerReleaser.release() }
                .onFailure { onError("artworkPlayer.release", it) }

            // Step 5: Fault-isolated ExoPlayer pool, audio focus, GainMixer, and sharedAudioSessionId teardown.
            runCatching { adapter.finishRelease(generation) }
                .onFailure { onError("adapter.finishRelease", it) }

            // Step 6: Generation-fenced host detach (CAS no-op if a newer generation already attached).
            runCatching { host.detachSession(expectedGeneration = generation) }
                .onFailure { onError("host.detachSession", it) }
        } finally {
            // Step 7: Cancel sessionScope last and seal terminal state.
            runCatching {
                sessionScope.cancel(
                    CancellationException("PlaybackSession#$generation released ($reason)"),
                )
            }.onFailure { onError("sessionScope.cancel", it) }
            lifecycle = SessionLifecycle.RELEASED
        }
    }
}
