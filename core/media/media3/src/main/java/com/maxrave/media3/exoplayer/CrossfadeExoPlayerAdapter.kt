package com.maxrave.media3.exoplayer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.maxrave.common.Config
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.MediaStreamKey
import com.maxrave.common.MediaVersion
import com.maxrave.common.StreamLeg
import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.domain.data.model.network.PassThroughNetworkArbitrator
import com.maxrave.domain.data.model.network.PlayerRole
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_FLOAT
import com.maxrave.domain.data.player.AudioEffects
import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioPipelineCollector
import com.maxrave.domain.data.player.AudioPipelineInfo
import com.maxrave.domain.data.player.EightDEffect
import com.maxrave.domain.data.player.EightDOrbit
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.domain.mediaservice.automix.TrackStructure
import com.maxrave.domain.mediaservice.automix.TransitionPlan
import com.maxrave.domain.mediaservice.automix.TransitionPlanner
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.data.player.PlayerError
import com.maxrave.domain.extension.isVideo
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.mediaservice.player.MediaPlayerListener
import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.ActivePlaybackQuality
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.QualityUpgradePhase
import com.maxrave.domain.repository.SaavnUpgradeBudgets
import com.maxrave.domain.repository.SaavnUpgradeEvent
import com.maxrave.domain.repository.SaavnUpgradeSettleResult
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.logger.Logger
import com.maxrave.media3.audio.BiquadFilter
import com.maxrave.media3.cast.CastHandoffSnapshot
import com.maxrave.media3.cast.CastPlaybackPort
import com.maxrave.media3.di.ActivePlaybackQualityState
import com.maxrave.media3.di.SaavnSessionPins
import com.maxrave.media3.di.SaavnSessionProvider
import com.maxrave.media3.waveform.WaveformReader
import com.maxrave.media3.audio.ConvolutionReverbAudioProcessor
import com.maxrave.media3.audio.CrossfadeFilterAudioProcessor
import com.maxrave.media3.audio.EchoAudioProcessor
import com.maxrave.media3.audio.EightDAudioProcessor
import com.maxrave.media3.audio.Float32HeadBridgeAudioProcessor
import com.maxrave.media3.audio.Float32TailBridgeAudioProcessor
import com.maxrave.media3.audio.LimiterAudioProcessor
import com.maxrave.media3.audio.EqualizerAudioProcessor
import com.maxrave.media3.audio.EqualizerCurve
import com.maxrave.media3.audio.SleepFadeAudioProcessor
import com.maxrave.media3.audio.StreamifyDspAudioSink
import com.maxrave.media3.audio.VolumeBoostAudioProcessor
import com.maxrave.media3.di.isOnlineNow
import com.maxrave.media3.di.isUnmeteredNetwork
import com.maxrave.media3.network.AdaptiveLoadControl
import com.maxrave.media3.network.NetworkTierClassifier
import com.maxrave.media3.service.mediasourcefactory.isLiveStreamDetected
import com.maxrave.media3.exoplayer.CrossfadeExoPlayerAdapter.Companion.SPEED_PITCH_STEP
import com.maxrave.media3.service.mediasourcefactory.MergingMediaSourceFactory
import com.maxrave.media3.session.GainMixer
import com.maxrave.media3.session.PendingLoadTargetTracker
import com.maxrave.media3.session.PlayerSlot
import com.maxrave.media3.session.SessionAdapterLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

private const val TAG = "CrossfadeExoPlayerAdapter"

/**
 * Raised inside the hot-swap coroutine when a guard re-check stops the swap
 * (#575). [prepareFailed] distinguishes a secondary-player prepare failure
 * (bounded retry, ADR-027) from an identity/transport stop (keep the pending
 * swap armed — the next level trigger re-evaluates it).
 */
private class SaavnHotSwapAbortedException(
    val prepareFailed: Boolean,
) : Exception()

/** Why a pending hot-swap cannot run *yet* but stays armed (ADR-027). */
internal enum class TransientHoldReason {
    PLAYER_NOT_READY,
    NOT_PLAYING,
    CROSSFADING,
    NOT_YET_CURRENT,
    SWAP_IN_PROGRESS,
}

/** Why a pending hot-swap is dropped for this playback instance (ADR-027). */
internal enum class TerminalAbortReason {
    CAST_ACTIVE,
    DOWNLOADED_TRACK,
    LIVE_OR_VIDEO,
    REMAINING_TOO_SHORT,
    PENDING_EXPIRED,
    MAX_PREPARE_RETRIES,
    ALREADY_SAAVN,
}

/** Level-triggered admission decision for a pending hot-swap (ADR-027). */
internal sealed interface SwapGuardDecision {
    data object Ready : SwapGuardDecision

    data class HoldTransient(
        val reason: TransientHoldReason,
    ) : SwapGuardDecision

    data class AbortTerminal(
        val reason: TerminalAbortReason,
    ) : SwapGuardDecision
}

/**
 * Pure admission guards for the JioSaavn mid-playback hot-swap (#575/ADR-027),
 * split out so the matrix is unit-testable without an ExoPlayer. Transient
 * ineligibility (buffering, paused, crossfading, not-yet-current) HOLDS the
 * pending swap armed for the next level trigger instead of dropping the win;
 * only terminal conditions abort it. The post-transition settle grace is NOT
 * an abort condition (review #576): `performSaavnHotSwap` waits it out.
 */
internal object SaavnHotSwapGuard {
    fun evaluate(
        isCurrentTrack: Boolean,
        isCastActive: Boolean,
        isCrossfading: Boolean,
        alreadySwapping: Boolean,
        remainingMs: Long,
        durationKnown: Boolean,
        alreadySaavnPinned: Boolean,
        isLive: Boolean,
        isVideo: Boolean,
        playWhenReady: Boolean,
        hasDownloadBytes: Boolean,
        playerReady: Boolean,
        minRemainingMs: Long = 10_000L,
    ): SwapGuardDecision =
        when {
            !isCurrentTrack ->
                SwapGuardDecision.HoldTransient(TransientHoldReason.NOT_YET_CURRENT)
            alreadySaavnPinned ->
                SwapGuardDecision.AbortTerminal(TerminalAbortReason.ALREADY_SAAVN)
            isCastActive ->
                SwapGuardDecision.AbortTerminal(TerminalAbortReason.CAST_ACTIVE)
            isLive || isVideo ->
                SwapGuardDecision.AbortTerminal(TerminalAbortReason.LIVE_OR_VIDEO)
            hasDownloadBytes ->
                SwapGuardDecision.AbortTerminal(TerminalAbortReason.DOWNLOADED_TRACK)
            alreadySwapping ->
                SwapGuardDecision.HoldTransient(TransientHoldReason.SWAP_IN_PROGRESS)
            // Crossfading holds BEFORE the remaining check (ADR-029 review):
            // mid-fade remaining/duration are read from the wrong player, so
            // a precached win must never terminally abort on the outgoing
            // track's tail. Unknown duration likewise skips the abort below.
            isCrossfading ->
                SwapGuardDecision.HoldTransient(TransientHoldReason.CROSSFADING)
            durationKnown && remainingMs < minRemainingMs ->
                SwapGuardDecision.AbortTerminal(TerminalAbortReason.REMAINING_TOO_SHORT)
            !playWhenReady ->
                SwapGuardDecision.HoldTransient(TransientHoldReason.NOT_PLAYING)
            !playerReady ->
                SwapGuardDecision.HoldTransient(TransientHoldReason.PLAYER_NOT_READY)
            else -> SwapGuardDecision.Ready
        }
}

/**
 * A won Saavn resolution parked for level-triggered execution (ADR-027): the
 * URL is already resolved, so holding costs zero network calls — executing
 * later (ready, playing, committed) reuses it verbatim until the 90 s TTL.
 */
internal data class PendingHotSwap(
    /** Bare YouTube videoId the win was proven for. */
    val videoId: String,
    val url: String,
    val claimedBitrateBps: Int?,
    val resolvedAtElapsedMs: Long,
    val prepareAttempts: Int = 0,
    val nextEligibleRetryMs: Long = 0L,
)

/**
 * At most two armed swaps — the playing track and the precached next track
 * (ADR-027): a crossfade commit must find the next track's win already
 * parked, not dropped as not-current. Eldest-first eviction on overflow;
 * the just-inserted entry is never the eldest while size > 1.
 */
internal class PendingHotSwapStore {
    private val pending = LinkedHashMap<String, PendingHotSwap>()

    /**
     * Parks [swap] as newest (re-upsert moves it to the tail). Overflow
     * evicts eldest-first but never [protectedVideoId] (the playing track)
     * or the just-inserted entry (ADR-029 review).
     */
    /** Returns evicted videoIds (ADR-030 review #16) so callers settle them. */
    @Synchronized
    fun upsert(
        swap: PendingHotSwap,
        protectedVideoId: String? = null,
    ): List<String> {
        val evicted = mutableListOf<String>()
        pending.remove(swap.videoId)
        pending[swap.videoId] = swap
        while (pending.size > MAX_ENTRIES) {
            val victim =
                pending.keys.firstOrNull { it != protectedVideoId && it != swap.videoId }
                    ?: pending.keys.first()
            pending.remove(victim)
            evicted.add(victim)
        }
        return evicted
    }

    @Synchronized
    fun get(videoId: String): PendingHotSwap? = pending[videoId]

    @Synchronized
    fun remove(videoId: String) {
        pending.remove(videoId)
    }

    companion object {
        const val MAX_ENTRIES = 2
    }
}

/**
 * Revalidation for the async download-check branch (ADR-030 review, issue
 * #578.1): every input is re-read after the suspending cache check — a
 * pause, crossfade, cast, track change, epoch roll or a newer ticket must
 * never let a stale Ready decision flip the pin and prepare a secondary.
 * Pure so the matrix is unit-testable without an ExoPlayer.
 */
internal fun shouldStartSwapAfterDownloadCheck(
    epochUnchanged: Boolean,
    playerUnchanged: Boolean,
    ticketStillArmed: Boolean,
    playWhenReady: Boolean,
    isCrossfading: Boolean,
    isCastActive: Boolean,
    playerReady: Boolean,
    alreadySwapping: Boolean,
): Boolean =
    epochUnchanged &&
        playerUnchanged &&
        ticketStillArmed &&
        playWhenReady &&
        !isCrossfading &&
        !isCastActive &&
        playerReady &&
        !alreadySwapping

/**
 * Whether [CrossfadeExoPlayerAdapter] should issue a pre-listener `seekTo(startPositionMs)`
 * when loading a track (#606): always when resuming at a non-zero offset, and on precache
 * promotion while an outgoing player was actively streaming so the promoted sink/AudioTrack
 * flushes cleanly before playback starts.
 */
internal fun shouldSeekOnTrackLoad(
    startPositionMs: Long,
    hasPrecachedEntry: Boolean,
    outgoingWasPlaying: Boolean,
): Boolean = startPositionMs > 0L || (hasPrecachedEntry && outgoingWasPlaying)

/** Maximum idle precached players held beside the active player (ADR-032). */
internal const val MAX_IDLE_PRECACHE_PLAYERS = 1

/**
 * Whether to issue a pre-listener `seekTo(startPositionMs)` during track load (ADR-032).
 * Only non-zero resume offsets need it; on-device logs (#606) proved `seekTo(0)` on precached
 * players never recreated `DefaultAudioSink`'s `AudioTrack`.
 */
internal fun shouldPreSeekOnTrackLoad(startPositionMs: Long): Boolean = startPositionMs > 0L

/**
 * ExoPlayer implementation of [MediaPlayerInterface] with crossfade support.
 *
 * Architecture mirrors [com.simpmusic.media_jvm.GstreamerPlayerAdapter]:
 * - Internal playlist management (not ExoPlayer's playlist)
 * - Multi-player instance model: each track gets its own ExoPlayer
 * - Precaching system for smooth transitions
 * - Crossfade with listener swap pattern
 * - [DelegatingForwardingPlayer] for MediaSession integration
 *
 * Key difference from GstreamerPlayerAdapter:
 * - Uses [MergingMediaSourceFactory] + ResolvingDataSource for URL resolution
 *   (instead of manually extracting URLs via StreamRepository)
 * - Each ExoPlayer gets a single [MediaItem] and auto-resolves the stream URL
 */
@SuppressLint("UnsafeOptInUsageError")
@OptIn(UnstableApi::class)
internal class CrossfadeExoPlayerAdapter(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val dataStoreManager: DataStoreManager,
    private val mediaSourceFactory: MergingMediaSourceFactory,
    private val audioAttributes: AudioAttributes,
    private val streamRepository: StreamRepository,
    private val waveformReader: WaveformReader,
    private val sessionPins: SaavnSessionPins? = null,
    private val cacheRepository: CacheRepository,
    private val commandArbiter: PlaybackCommandArbiter? = null,
    private val networkArbitrator: NetworkArbitrator = PassThroughNetworkArbitrator,
) : MediaPlayerInterface,
    SessionAdapterLifecycle,
    CastPlaybackPort {
    // ========== Internal State Enum (same as GstreamerPlayerAdapter) ==========

    private enum class InternalState {
        IDLE, // No media loaded
        PREPARING, // Loading media
        READY, // Ready to play/paused
        PLAYING, // Currently playing
        PAUSED,
        ENDED, // Playback ended
        ERROR, // Error state
    }

    private fun InternalState.isInReadyState(): Boolean = this == InternalState.READY || this == InternalState.PLAYING || this == InternalState.PAUSED

    // ========== Crossfade Settings (loaded from DataStore) ==========

    private data class CrossfadePrefsSnapshot(
        val crossfadeEnabled: Boolean,
        val crossfadeDurationMs: Int,
        val djCrossfadeEnabled: Boolean,
        val watchVideoEnabled: Boolean,
        val skipCrossfadeInAlbum: Boolean,
    )

    init {
        coroutineScope.launch {
            combine(
                dataStoreManager.crossfadeEnabled,
                dataStoreManager.crossfadeDuration,
                dataStoreManager.crossfadeDjMode,
                dataStoreManager.watchVideoInsteadOfPlayingAudio,
                dataStoreManager.crossfadeSkipAlbum,
            ) { enabled, duration, djMode, watchVideo, skipAlbum ->
                CrossfadePrefsSnapshot(
                    crossfadeEnabled = (enabled == DataStoreManager.TRUE),
                    crossfadeDurationMs = duration,
                    djCrossfadeEnabled = (djMode == DataStoreManager.TRUE),
                    watchVideoEnabled = (watchVideo == DataStoreManager.TRUE),
                    skipCrossfadeInAlbum = (skipAlbum == DataStoreManager.TRUE),
                )
            }.distinctUntilChanged()
                .flowOn(Dispatchers.IO)
                .collect { snap ->
                    crossfadeEnabled = snap.crossfadeEnabled
                    crossfadeDurationMs = snap.crossfadeDurationMs
                    djCrossfadeEnabled = snap.djCrossfadeEnabled
                    watchVideoEnabled = snap.watchVideoEnabled
                    skipCrossfadeInAlbum = snap.skipCrossfadeInAlbum
                    Logger.d(
                        TAG,
                        "Crossfade prefs updated: enabled=${snap.crossfadeEnabled}, duration=${snap.crossfadeDurationMs}ms, dj=${snap.djCrossfadeEnabled}, video=${snap.watchVideoEnabled}, skipAlbum=${snap.skipCrossfadeInAlbum}",
                    )
                }
        }
    }

    // ========== State Management ==========

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<MediaPlayerListener>()

    @Volatile
    private var currentPlayer: ExoPlayer? = null

    @Volatile
    private var internalState = InternalState.IDLE

    @Volatile
    private var internalPlayWhenReady = true

    @Volatile
    private var internalVolume = 1.0f

    // Single-writer multiplicative mixer for user volume, focus ducking, and crossfade/hot-swap
    // transition gains. `sleepFade` stays at 1.0f here while SleepFadeAudioProcessor applies
    // `internalSleepFadeFactor` per buffer inside the DSP chain (avoids double-attenuation).
    private val pendingLoadTracker = PendingLoadTargetTracker()

    // init-order-safe: deferred GainMixer callback, never invoked during <init>
    private val gainMixer: GainMixer =
        GainMixer { slot, volume ->
            when (slot) {
                PlayerSlot.PRIMARY -> currentPlayer?.volume = volume
                PlayerSlot.SECONDARY -> (secondaryPlayer ?: hotSwapPlayer)?.volume = volume
            }
        }

    // Monotonic fence bumped on every synchronous transport mutation (play/pause/stop/seek/release)
    // so stale fade/ramp/load coroutines drop work immediately.
    private val commandEpoch = AtomicLong(0L)

    @Volatile
    private var duckGain = 1.0f

    /**
     * Sleep-timer fade attenuation. Applied on a separate volume line — every player's
     * [SleepFadeAudioProcessor] reads this value straight out of here, so writing it once covers
     * both players of a crossfade and nothing on the `volume` line has to be touched.
     */
    @Volatile
    private var internalSleepFadeFactor = 1.0f

    /**
     * The equalizer curve in force. Read the same way as [internalSleepFadeFactor]: every player's
     * [EqualizerAudioProcessor] samples it on every buffer, so one write covers both players of a
     * crossfade and every precached one without any of them having to be found first.
     */
    @Volatile
    private var internalEqualizerCurve: EqualizerCurve = EqualizerCurve.FLAT

    /**
     * The delay and reverb settings in force. Read exactly like [internalEqualizerCurve]: every
     * player's [EchoAudioProcessor] and [ConvolutionReverbAudioProcessor] sample it on every
     * buffer, so one write covers both players of a crossfade and every precached one without any
     * of them having to be found first.
     */
    @Volatile
    private var internalAudioEffects: AudioEffects = AudioEffects.NONE

    @Volatile
    private var internalVolumeBoostGain: Float = 1.0f

    private val eightDOrbit = EightDOrbit()
    override val eightDAvailable: StateFlow<Boolean> = MutableStateFlow(true)

    @Volatile
    private var internalRepeatMode = PlayerConstants.REPEAT_MODE_OFF

    @Volatile
    private var internalShuffleModeEnabled = false

    @Volatile
    private var internalPlaybackSpeed = 1.0f

    @Volatile
    private var internalPlaybackPitch = 1.0f

    @Volatile
    private var internalSkipSilence = false

    // Position tracking - updated periodically, not on every query
    @Volatile
    private var cachedPosition = 0L

    @Volatile
    private var cachedDuration = 0L

    @Volatile
    private var cachedBufferedPosition = 0L

    @Volatile
    private var cachedIsLoading = false

    private var positionUpdateJob: Job? = null

    // Active Player.Listener (equivalent to BusListeners in GstreamerPlayerAdapter)
    // Only ONE listener instance, attached to ONE ExoPlayer at a time.
    // Swapped between players during crossfade.
    private var activePlayerListener: Player.Listener? = null

    // ========== Audio Focus (manual, session-scoped) — #2155 ==========
    // The multi-player swap model means audio focus must NOT be tied to any single
    // ExoPlayer: releasing the outgoing player would abandon focus, and the incoming
    // player (built with handleAudioFocus=false) never re-requests it — the root cause
    // of "music stops between tracks" (see androidx/media#2100). Instead we hold one
    // app-level AudioFocusRequest at the adapter level so focus survives every swap.

    private val mainLooper = Looper.getMainLooper()
    private val mainHandler = Handler(mainLooper)
    private val lifecycleLock = Any()

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() === mainLooper) {
            block()
        } else {
            val latch = CountDownLatch(1)
            var error: Throwable? = null
            val posted =
                mainHandler.post {
                    try {
                        block()
                    } catch (t: Throwable) {
                        error = t
                    } finally {
                        latch.countDown()
                    }
                }
            if (posted) {
                latch.await(2, TimeUnit.SECONDS)
                error?.let { throw it }
            }
        }
    }

    @Volatile
    private var isReleased = false

    @Volatile
    private var isReleasing = false

    @Volatile
    private var boundGeneration: Long = 0L

    @Volatile
    private var boundSessionScope: CoroutineScope? = null

    override val isSessionActive: Boolean
        get() = !isReleased && !isReleasing

    override val forwardingPlayerRef: Player
        get() = forwardingPlayer

    override fun captureHandoffSnapshot(): CastHandoffSnapshot? {
        if (!isSessionActive) return null
        return CastHandoffSnapshot(
            startIndex = currentMediaItemIndex,
            startPositionMs = currentPosition,
            playWhenReady = isPlaying || playWhenReady,
        )
    }

    override fun ensureSessionStarted() {
        ensureInitialized()
    }

    override fun resumeLocalFromCastHandoff(
        resumeIndex: Int,
        positionMs: Long,
    ) {
        if (resumeIndex >= 0 && isSessionActive) {
            seekTo(resumeIndex, positionMs)
        }
    }

    @Volatile
    private var sessionJob: CompletableJob = SupervisorJob(coroutineScope.coroutineContext[Job])

    @Volatile
    private var adapterScope: CoroutineScope = CoroutineScope(coroutineScope.coroutineContext + sessionJob)

    private fun activeSessionScopeOrNull(): CoroutineScope? =
        synchronized(lifecycleLock) {
            if (isReleasing || isReleased || !sessionJob.isActive) null else adapterScope
        }

    private val duckVolumeFactor = 0.2f

    private lateinit var audioFocusCoordinator: AudioFocusCoordinator

    // init-order-safe: deferred AudioManager focus callback, registered after <init>
    private val audioFocusListener =
        AudioManager.OnAudioFocusChangeListener { focusChange ->
            val action = audioFocusCoordinator.onFocusChange(focusChange, internalState == InternalState.PLAYING)
            when (action) {
                AudioFocusAction.GAIN_NO_RESUME -> {
                    duckGain = 1.0f
                    gainMixer.setDuck(1.0f)
                }

                AudioFocusAction.GAIN_AND_RESUME -> {
                    duckGain = 1.0f
                    gainMixer.setDuck(1.0f)
                    play()
                }

                AudioFocusAction.PAUSE_PERMANENT -> {
                    runOnMainSync { pauseInternal(abandonFocus = true) }
                }

                AudioFocusAction.PAUSE_TRANSIENT -> {
                    runOnMainSync { pauseInternal(abandonFocus = false) }
                }

                AudioFocusAction.DUCK -> {
                    duckGain = duckVolumeFactor
                    gainMixer.setDuck(duckVolumeFactor)
                }

                AudioFocusAction.NONE -> Unit
            }
        }

    init {
        audioFocusCoordinator =
            AudioFocusCoordinator(
                AndroidAudioFocusGate(context, audioFocusListener),
            )
    }

    /** Request app-level audio focus once; idempotent while focus is held. */
    private fun requestAudioFocusInternal(): Boolean = audioFocusCoordinator.onPlayRequested()

    private fun abandonAudioFocusInternal() {
        audioFocusCoordinator.onStopOrRelease()
    }

    // ========== Precaching System ==========

    private data class PrecachedPlayer(
        val player: ExoPlayer,
        val mediaItem: GenericMediaItem,
        val filter: CrossfadeFilterAudioProcessor? = null,
        /** Retries this player while it waits; taken off when it is promoted (see [precacheRetryListener]). */
        val retryListener: Player.Listener? = null,
    )

    // VideoId -> PrecachedPlayer
    private val precachedPlayers = ConcurrentHashMap<String, PrecachedPlayer>()

    // ========== Audio Output ==========

    /**
     * Where the sound leaves by — see [MediaPlayerInterface.audioOutputs]. The picked device goes to
     * every player this adapter runs, and [createExoPlayerInstance] gives it to each new one, so the
     * next track, a crossfade partner or a precached handle cannot slip back to the old output.
     * Declared ahead of the first player built below, which reads it.
     */
    // init-order-safe: deferred route-change callback, invoked only after construction
    private val outputRouter = AudioOutputRouter(context) { device -> applyPreferredAudioDevice(device) }

    override val audioOutputs: StateFlow<List<AudioOutput>>
        get() = outputRouter.outputs

    override fun selectAudioOutput(id: String?) = outputRouter.select(id)

    override suspend fun loadWaveform(
        mediaId: String,
        onProgress: (FloatArray) -> Unit,
    ): FloatArray? = waveformReader.read(mediaId, onProgress)

    override fun refreshAudioOutputs() = outputRouter.refresh()

    /**
     * Live signal-chain telemetry — see [MediaPlayerInterface.audioPipeline]. Every player
     * this adapter builds feeds the collector under its own identity; only the current
     * player's merged snapshot is published, and a promotion republishes that player's
     * already-recorded events. Declared with [outputRouter] ahead of the first player
     * built below, which attaches to it.
     */
    private val pipelineCollector = AudioPipelineCollector()

    private val bluetoothTracker = BluetoothCodecTracker(context)

    override val audioPipeline: StateFlow<AudioPipelineInfo?>
        get() = pipelineCollector.info

    /** The single badge authority (ADR-028): written by this adapter and the
     * resolver into [ActivePlaybackQualityState], never derived from Room. */
    override val activePlaybackQuality: StateFlow<ActivePlaybackQuality?>
        get() = ActivePlaybackQualityState.flow

    init {
        // Fill the output list synchronously so the first player built below already
        // resolves its float-track policy against a pre-connected device, instead of
        // waiting for the registration callback to land.
        outputRouter.refresh()
        bluetoothTracker.start()
        coroutineScope.launch {
            outputRouter.activeDeviceInfo.collect { device ->
                val active = outputRouter.outputs.value.firstOrNull { it.id == device?.id.toString() }
                pipelineCollector.onDeviceChanged(
                    deviceName = active?.name,
                    routeKind = active?.kind,
                    bluetoothProfile = bluetoothProfileOf(device),
                    sampleRatesHz = active?.sampleRatesHz.orEmpty(),
                    encodings = active?.encodings.orEmpty(),
                    systemMixerSampleRateHz = outputRouter.systemMixerSampleRateHz,
                )
            }
        }
        coroutineScope.launch {
            bluetoothTracker.codec.collect { codec ->
                pipelineCollector.onBluetoothChanged(
                    codecName = codec?.codecName,
                    sampleRateHz = codec?.sampleRateHz,
                    bitDepth = codec?.bitDepth,
                    bitrateKbps = codec?.bitrateKbps,
                )
            }
        }
    }

    /**
     * Bluetooth transport name for [device], or null off Bluetooth. The route kind alone
     * cannot tell classic A2DP from LE Audio (the router maps both families onto
     * `AudioOutputKind.BLUETOOTH`), and the pipeline dialog must not label LE Audio
     * earbuds as A2DP.
     */
    private fun bluetoothProfileOf(device: AudioDeviceInfo?): String? =
        when (device?.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> "LE Audio"
            else -> null
        }

    private fun applyPreferredAudioDevice(device: AudioDeviceInfo?) {
        coroutineScope.launch {
            currentPlayer?.setPreferredAudioDevice(device)
            secondaryPlayer?.setPreferredAudioDevice(device)
            hotSwapPlayer?.setPreferredAudioDevice(device)
            precachedPlayers.values.forEach { it.player.setPreferredAudioDevice(device) }
        }
    }
    private var precacheEnabled = true
    private val maxPrecacheCount = MAX_IDLE_PRECACHE_PLAYERS
    private var precacheJob: Job? = null
    private var saavnPrefetchJob: Job? = null
    private var saavnPrefetchRetriggerJob: Job? = null
    private var saavnScanJob: Job? = null

    // -1 = never scanned (elapsedRealtime is ms-since-boot; 0 would suppress
    // the first sweep whenever the device booted <5 minutes ago).
    @Volatile private var lastSaavnScanMs: Long = -1L

    // ========== Crossfade System ==========

    @Volatile
    private var crossfadeEnabled = false

    /** See MediaPlayerInterface.crossfadeSuppressed — set while in a Listen Together room. */
    override var crossfadeSuppressed: Boolean = false

    @Volatile
    private var crossfadeDurationMs = 5000

    @Volatile
    private var djCrossfadeEnabled = true

    // Whether video content plays as video (watch-video setting) — the same condition
    // MergingMediaSourceFactory uses to build a merged audio+video source.
    @Volatile
    private var watchVideoEnabled = false

    @Volatile
    private var videoRenderingEnabled = true

    private val videoLegFallbackTracker = VideoLegFallbackTracker()

    /** User setting: leave transitions inside an album alone. */
    @Volatile
    private var skipCrossfadeInAlbum = false

    /** Set by the handler when an album is loaded; empty for every other kind of queue. */
    @Volatile
    private var internalAlbumTrackIds: Set<String> = emptySet()

    @Volatile
    private var secondaryPlayer: ExoPlayer? = null

    @Volatile
    private var crossfadeJob: Job? = null

    @Volatile
    private var isCrossfading = false

    // Per-player filter references for DJ-style crossfade
    @Volatile
    private var currentPlayerFilter: CrossfadeFilterAudioProcessor? = null

    @Volatile
    private var secondaryPlayerFilter: CrossfadeFilterAudioProcessor? = null

    // ========== JioSaavn Mid-Playback Hot-Swap (#575) ==========

    @Volatile
    private var hotSwapJob: Job? = null

    @Volatile
    private var hotSwapPlayer: ExoPlayer? = null

    @Volatile
    private var hotSwapFilter: CrossfadeFilterAudioProcessor? = null

    /** Outgoing YouTube player retained paused through the watch window for instant revert. */
    @Volatile
    private var hotSwapOldPlayer: ExoPlayer? = null

    @Volatile
    private var hotSwapOldFilter: CrossfadeFilterAudioProcessor? = null

    @Volatile
    private var hotSwapWatchJob: Job? = null

    @Volatile
    private var hotSwapWatchUntilMs: Long = 0L

    @Volatile
    private var hotSwapPromoted = false

    /**
     * True only while an unpromoted swap owns the pin flip it performed
     * (#576): cancel/restore paths may force the pin back to YouTube solely
     * for a flip this swap made — never for tracks that started on JioSaavn.
     */
    @Volatile
    private var hotSwapPinFlipped = false

    private var saavnHotSwapCollectJob: Job? = null

    /**
     * Monotonic playback-instance counter (ADR-027): bumped at every fresh
     * load, crossfade commit, repeat-one restart and replay-after-end, so
     * pending swaps, holds and (Phase 3) the quality badge are scoped to the
     * instance actually playing — never to a bare videoId reused across plays.
     */
    @Volatile
    private var activePlaybackEpoch: Long = 0L

    /**
     * MediaId of the last load/commit instance (ADR-029 review): callers
     * pre-set the playlist index before loading, so `currentMediaItem` cannot
     * distinguish a fresh load from a same-load re-open — this can.
     */
    @Volatile
    private var loadedMediaId: String? = null

    /** Armed detached wins awaiting a level trigger (ADR-027); see [PendingHotSwapStore]. */
    private val pendingSwaps = PendingHotSwapStore()

    /** Scheduled re-evaluation (seek debounce / prepare-retry backoff, ADR-027). */
    private var pendingSwapEvalJob: Job? = null

    /** Dedupes hold logging to once per (videoId, reason, epoch). */
    private var lastHoldLogKey: String? = null

    /** Bitrate read from the secondary player's selected audio track at the
     * last successful swap commit (ADR-027); Phase 3's badge source. */
    @Volatile
    private var lastHotSwapBitrateBps: Int? = null

    /** elapsedRealtime of the last track transition (load promote / crossfade finalize / commit). */
    @Volatile
    private var lastTransitionMs: Long = 0L

    private val isHotSwapping: Boolean
        get() = hotSwapJob?.isActive == true || hotSwapPlayer != null

    /** Index we're crossfading from; used when cancelling to revert localCurrentMediaItemIndex. */
    @Volatile
    private var crossfadeFromIndex = -1

    // ========== Retry on Source Error ==========
    // Track retry attempts per media item to avoid infinite retry loops
    private var retryCount = 0
    private var retryVideoId: String? = null
    private val maxRetryCount = 2

    // ========== AutoMix Metadata Cache ==========
    // videoId -> audio analysis data from Tidal (populated externally when 320kbps stream is fetched)
    private val audioMetaCache = ConcurrentHashMap<String, SongAudioMeta>()

    // AutoMix structure: tempo, bars, drop and key measured from each track's own audio, and the
    // transition placed by them (TransitionPlanner). Both fill in while the track plays.
    private val trackStructures = ConcurrentHashMap<String, TrackStructure>()
    private val structureAttempts = ConcurrentHashMap<String, Int>()
    private val structureRetryAt = ConcurrentHashMap<String, Long>()
    private var structureJob: Job? = null
    private val transitionPlans = ConcurrentHashMap<String, TransitionPlan>()
    private val pairsWithoutPlan: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Update crossfade state and notify listeners when it changes.
     */
    private fun setCrossfading(value: Boolean) {
        if (isCrossfading != value) {
            isCrossfading = value
            listeners.forEach { it.onCrossfadeStateChanged(value) }
        }
    }

    // ========== Playlist Management ==========

    private val playlist = mutableListOf<GenericMediaItem>()
    private var localCurrentMediaItemIndex = -1

    // Shuffle management
    private var shuffleIndices = mutableListOf<Int>()
    private var shuffleOrder = mutableListOf<Int>()

    /**
     * Tracks that keep their place right after the current one when a track is appended under
     * shuffle: one put there with Play next, and the one a crossfade has picked. Held by identity,
     * since a queue can hold the same song twice.
     */
    private val pinnedNextItems: MutableSet<GenericMediaItem> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<GenericMediaItem, Boolean>()))

    // Loading management
    private var currentLoadJob: Job? = null
    private var crossfadeMessage: PlayerMessage? = null
    private val autoAdvance = AutoAdvanceCoordinator(clockMs = { SystemClock.elapsedRealtime() })

    // ========== ForwardingPlayer for MediaSession ==========

    private val audioManager: AudioManager? by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private fun allocateAudioSessionId(): Int =
        audioManager
            ?.generateAudioSessionId()
            ?.takeIf { it != AudioManager.ERROR && it > 0 }
            ?: 0

    // Single audio session shared across all players this adapter builds (#606): prevents
    // per-track AudioFlinger/HAL session churn and keeps LoudnessEnhancer/OEM effects stable.
    // Reallocated on a fresh session generation after teardown releases the previous id.
    @Volatile
    private var sharedAudioSessionId: Int = allocateAudioSessionId()

    // Rebuffer timestamp read eagerly by AdaptiveLoadControl's tierProvider during
    // createExoPlayerInstance(); must be initialized before initialPlayerWithFilter.
    private val lastRebufferElapsedMs = java.util.concurrent.atomic.AtomicLong(-1L)

    // Create an initial idle ExoPlayer for MediaSession to hold
    private val initialPlayerWithFilter = createExoPlayerInstance()

    /**
     * Stable [Player] reference for MediaSession.
     * Delegates all calls to the currently active [ExoPlayer] instance.
     * Updated via [DelegatingForwardingPlayer.swapDelegate] when the active player changes.
     */
    val forwardingPlayer: DelegatingForwardingPlayer = DelegatingForwardingPlayer(initialPlayerWithFilter.player)

    private var saavnRaceCollectJob: Job? = null

    private fun startSessionCollectors() {
        // Detached JioSaavn wins (#575): the one subscription that may move the
        // playing track's provider mid-playback. Lives here (not the session
        // service) because the adapter owns the pins, players and scope that
        // the swap needs; release() cancels it with the rest of the session scope.
        saavnHotSwapCollectJob?.cancel()
        saavnHotSwapCollectJob =
            activeSessionScopeOrNull()?.launch {
                streamRepository.saavnUpgradeEvents.collect { event ->
                    handleSaavnUpgradeEvent(event)
                }
            }

        // ADR-029 review: a *lost* detached race emits no event, so nothing
        // else terminates the RESOLVING badge phase. The racing set is the
        // settlement signal: when it no longer holds the current track and
        // no pending ticket exists (a win would have parked one), publish
        // the honest IDLE provenance instead of spinning for the whole track.
        saavnRaceCollectJob?.cancel()
        saavnRaceCollectJob =
            activeSessionScopeOrNull()?.launch {
                streamRepository.racingVideoIds.collect { racing ->
                    settleResolvingBadgeIfRaceLost(racing)
                }
            }
    }

    init {
        currentPlayer = initialPlayerWithFilter.player
        currentPlayerFilter = initialPlayerWithFilter.filter
        pipelineCollector.promote(currentPlayer)
        startSessionCollectors()

        // Wire up playlist navigation so ForwardingPlayer (and thus MediaSession)
        // can see the full playlist state instead of the single-item ExoPlayer state.
        // Only navigation commands are overridden — NOT getMediaItemCount/getCurrentMediaItemIndex
        // which must stay consistent with ExoPlayer's internal Timeline to avoid crashes.
        forwardingPlayer.playlistNavigationProvider =
            object : DelegatingForwardingPlayer.PlaylistNavigationProvider {
                private fun dispatchMediaSession(
                    command: PlaybackCommand,
                    block: () -> Unit,
                ) {
                    val arbiter = commandArbiter
                    if (arbiter == null) {
                        block()
                    } else {
                        arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, command), block)
                    }
                }

                override fun hasNextMediaItem(): Boolean = this@CrossfadeExoPlayerAdapter.hasNextMediaItem()

                override fun hasPreviousMediaItem(): Boolean = this@CrossfadeExoPlayerAdapter.hasPreviousMediaItem()

                override fun seekToNext(): Unit = dispatchMediaSession(PlaybackCommand.SkipNext) { this@CrossfadeExoPlayerAdapter.seekToNext() }

                override fun seekToPrevious(): Unit = dispatchMediaSession(PlaybackCommand.SkipPrevious) { this@CrossfadeExoPlayerAdapter.seekToPrevious() }

                override fun seekToPreviousMediaItem(): Unit = dispatchMediaSession(PlaybackCommand.SkipPrevious) { this@CrossfadeExoPlayerAdapter.seekToPreviousMediaItem() }

                override fun play(): Unit = dispatchMediaSession(PlaybackCommand.Play) { this@CrossfadeExoPlayerAdapter.play() }

                override fun pause(): Unit = dispatchMediaSession(PlaybackCommand.Pause) { this@CrossfadeExoPlayerAdapter.pause() }

                override fun setPlayWhenReady(playWhenReady: Boolean) {
                    val cmd = if (playWhenReady) PlaybackCommand.Play else PlaybackCommand.Pause
                    dispatchMediaSession(cmd) {
                        this@CrossfadeExoPlayerAdapter.playWhenReady = playWhenReady
                    }
                }

                override fun stop(): Unit = dispatchMediaSession(PlaybackCommand.Stop) { this@CrossfadeExoPlayerAdapter.stop() }

                override fun seekTo(positionMs: Long): Unit =
                    dispatchMediaSession(PlaybackCommand.SeekTo(positionMs)) {
                        this@CrossfadeExoPlayerAdapter.seekTo(positionMs)
                    }

                override fun setRepeatMode(repeatMode: Int): Unit =
                    dispatchMediaSession(PlaybackCommand.SetRepeatMode(repeatMode)) {
                        this@CrossfadeExoPlayerAdapter.repeatMode = repeatMode
                    }

                override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean): Unit =
                    dispatchMediaSession(PlaybackCommand.SetShuffleMode(shuffleModeEnabled)) {
                        this@CrossfadeExoPlayerAdapter.shuffleModeEnabled = shuffleModeEnabled
                    }
            }
    }

    // ========== Cast Remote Routing ==========

    /**
     * While a Cast session is active this holds the session-level [Player] (the unified
     * CastPlayer wrapping [forwardingPlayer]): transport calls and position/state getters
     * are routed to it, and playback-start requests are handed to [castPlaybackRouter]
     * instead of the local ExoPlayer machinery. The playlist itself stays local — the
     * receiver only ever sees a small resolved-URL window of it.
     */
    @Volatile
    private var castRemotePlayer: Player? = null

    internal val isCastActive: Boolean
        get() = castRemotePlayer != null

    /** Set by CastHandoffManager: (playlistIndex, startPositionMs, playWhenReady) -> load on receiver. */
    override var castPlaybackRouter: ((Int, Long, Boolean) -> Unit)? = null

    override fun setCastActive(
        remotePlayer: Player?,
        deviceName: String?,
    ) {
        if (remotePlayer != null) {
            if (castRemotePlayer === remotePlayer) return
            castRemotePlayer = remotePlayer
            Logger.w(TAG, "Cast session active on ${deviceName ?: "unknown device"} — local playback suspended")
            activeSessionScopeOrNull()?.launch {
                cancelSaavnHotSwap()
                // Kill anything that makes local noise or wastes battery while remote.
                crossfadeJob?.cancel()
                crossfadeJob = null
                currentPlayerFilter?.enabled = false
                secondaryPlayerFilter?.enabled = false
                secondaryPlayer?.release()
                secondaryPlayer = null
                secondaryPlayerFilter = null
                setCrossfading(false)
                cancelPrecaching()
                clearAllPrecacheInternal()
                currentPlayer?.pause()
                pipelineCollector.clearPublished()
                stopPositionUpdates()
                abandonAudioFocusInternal()
                notifyEqualizerIntent(false)
            }
            listeners.forEach { it.onCastStateChanged(GenericCastState(isRemote = true, deviceName = deviceName)) }
        } else {
            if (castRemotePlayer == null) return
            castRemotePlayer = null
            pipelineCollector.promote(currentPlayer)
            Logger.w(TAG, "Cast session ended — back to local playback")
            listeners.forEach { it.onCastStateChanged(GenericCastState.NOT_CASTING) }
        }
    }

    /** Remote queue advanced — keep the local playlist pointer and UI in sync. */
    override fun notifyRemoteTransition(playlistIndex: Int) {
        if (!isCastActive || playlistIndex !in playlist.indices) return
        if (playlistIndex == localCurrentMediaItemIndex) return
        localCurrentMediaItemIndex = playlistIndex
        unpinCurrent()
        val item = playlist[playlistIndex]
        listeners.forEach {
            it.onMediaItemTransition(item, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
    }

    override fun notifyRemoteIsPlaying(isPlaying: Boolean) {
        if (!isCastActive) return
        internalPlayWhenReady = isPlaying
        listeners.forEach { it.onIsPlayingChanged(isPlaying) }
    }

    override fun notifyRemotePlaybackState(playbackState: Int) {
        if (!isCastActive) return
        listeners.forEach { it.onPlaybackStateChanged(playbackState) }
    }

    // ========== ExoPlayer Instance Factory ==========

    /**
     * Result of creating an ExoPlayer instance, bundled with its per-player crossfade filter.
     */
    private data class PlayerWithFilter(
        val player: ExoPlayer,
        val filter: CrossfadeFilterAudioProcessor,
    )

    /**
     * Whether any stage of [crossfadeFilter]'s player chain is altering samples right now.
     * The tail bridge samples this per buffer to decide whether its output needs TPDF
     * dither (#547): dither on an untouched signal would only add noise to a path that
     * should stay bit-identical.
     */
    private fun isAnyDspActive(crossfadeFilter: CrossfadeFilterAudioProcessor): Boolean =
        !internalEqualizerCurve.isFlat ||
            internalAudioEffects != AudioEffects.NONE ||
            eightDOrbit.snapshot().effect != null ||
            internalVolumeBoostGain != 1.0f ||
            internalSleepFadeFactor < 1.0f ||
            internalPlaybackSpeed != 1.0f ||
            internalPlaybackPitch != 1.0f ||
            crossfadeFilter.enabled

    /**
     * Create a new ExoPlayer instance with a per-player [CrossfadeFilterAudioProcessor].
     *
     * Each player gets its own filter instance so the fade-out player can have
     * an independent low-pass filter while the fade-in player has a high-pass filter.
     *
     * Audio focus is NOT handled per-player: it is managed once at the adapter level
     * (see the Audio Focus section) so it survives every player swap (#2155).
     */
    private fun createExoPlayerInstance(
        mediaId: String? = null,
        ownsSession: Boolean = true,
        role: PlayerRole = PlayerRole.ACTIVE,
    ): PlayerWithFilter {
        val crossfadeFilter = CrossfadeFilterAudioProcessor()
        val sleepFade = SleepFadeAudioProcessor { internalSleepFadeFactor }
        val equalizer = EqualizerAudioProcessor { internalEqualizerCurve }
        val volumeBoost = VolumeBoostAudioProcessor { internalVolumeBoostGain }
        val echo = EchoAudioProcessor { internalAudioEffects }
        val reverb = ConvolutionReverbAudioProcessor { internalAudioEffects }
        val eightD = EightDAudioProcessor(eightDOrbit)
        // Float32 bridges bracket the chain (#547): the head un-quantizes PCM16 to Float32
        // so no stage clips another at ±1, the tail re-quantizes once (TPDF only while a
        // stage above it is altering samples). The sink stays on its PCM16 branch — its
        // float branch would drop this whole chain — so the bridges are where float lives.
        val headBridge = Float32HeadBridgeAudioProcessor()
        // Float-track decision for this player (#547 Phase 3), evaluated once at build:
        // a route change mid-track takes effect on the next built player. The tail
        // bridge emits Float32 identity when set, and the sink's output provider opens
        // the AudioTrack at that pipeline output encoding — the sink itself never
        // leaves its PCM16 branch, so the whole chain keeps running either way.
        val activeOutput = outputRouter.outputs.value.firstOrNull { it.isActive }
        // ADR-032: output goes into a stock PCM16 DefaultAudioSink (enableFloatOutput=false), so
        // the tail bridge always re-quantizes once to PCM16 here instead of letting Media3 prepend
        // ToInt16PcmAudioProcessor downstream. All internal DSP still runs in Float32.
        val tailBridge =
            Float32TailBridgeAudioProcessor(
                ditherEnabled = { isAnyDspActive(crossfadeFilter) },
                outputFloat = false,
            )
        // End-of-chain envelope peak limiter (#547 Phase 2), after VolumeBoost and before
        // the tail bridge's single quantization: catches whatever EQ/effects/boost summed
        // past full scale, parks byte-identical while no upstream stage is shaping.
        val peakLimiter = LimiterAudioProcessor { isAnyDspActive(crossfadeFilter) }

        val silenceSkipping =
            SilenceSkippingAudioProcessor(
                2_000_000,
                (20_000 / 2_000_000).toFloat(),
                2_000_000,
                0,
                256,
            )
        val sonic = SonicAudioProcessor()
        AudioOutputPolicy.preferredBluetoothSampleRateHz(activeOutput?.kind)?.let { targetRateHz ->
            sonic.setOutputSampleRateHz(targetRateHz)
        }
        var playerRef: ExoPlayer? = null
        val dspProcessors: Array<AudioProcessor> =
            arrayOf(
                headBridge,
                equalizer,
                echo,
                reverb,
                crossfadeFilter,
                sleepFade,
                eightD,
                volumeBoost,
                peakLimiter,
                tailBridge,
            )

        val perPlayerRenderers =
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink {
                    // Stock DefaultAudioSink processor chain (ADR-032, mirrors BitChord's
                    // PrecisionAudioSink): SilenceSkipping and Sonic stay inside Media3,
                    // while Streamify's custom DSP runs upstream in StreamifyDspAudioSink.
                    val defaultSink =
                        DefaultAudioSink
                            .Builder(context)
                            .setEnableFloatOutput(enableFloatOutput)
                            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                            .setAudioProcessorChain(
                                DefaultAudioSink.DefaultAudioProcessorChain(
                                    emptyArray<AudioProcessor>(),
                                    silenceSkipping,
                                    sonic,
                                ),
                            ).build()
                    val dspSink =
                        StreamifyDspAudioSink(
                            delegate = defaultSink,
                            processors = dspProcessors,
                            isAudible = {
                                val p = playerRef
                                p != null && p === currentPlayer
                            },
                            onOutputFormatConfigured = { fmt ->
                                Logger.i(
                                    TAG,
                                    "Switch#606 dspSinkFormat: id=$mediaId " +
                                        "sr=${fmt.sampleRate} ch=${fmt.channelCount} enc=${fmt.pcmEncoding}",
                                )
                            },
                        )
                    return waveformReader.playbackSink(dspSink, mediaId)
                }
            }

        val bandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(context)
        val loadControl =
            AdaptiveLoadControl(
                role = role,
                tierProvider = {
                    val lastRebuffer = lastRebufferElapsedMs.get()
                    val rebufferedRecently =
                        lastRebuffer >= 0L &&
                            (SystemClock.elapsedRealtime() - lastRebuffer) in 0L..NetworkTierClassifier.RECENT_REBUFFER_WINDOW_MS
                    val estimatedBitrateBps = bandwidthMeter.bitrateEstimate.takeIf { it > 0L } ?: 0L
                    NetworkTierClassifier.classify(
                        isUnmetered = isUnmeteredNetwork(context),
                        estimatedBitrateBps = estimatedBitrateBps,
                        rebufferedWithin90s = rebufferedRecently,
                    )
                },
                nowMs = { SystemClock.elapsedRealtime() },
            )
        val player =
            ExoPlayer
                .Builder(context)
                .setAudioAttributes(audioAttributes, false)
                .setBandwidthMeter(bandwidthMeter)
                .setLoadControl(loadControl)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setHandleAudioBecomingNoisy(ownsSession)
                .setSeekForwardIncrementMs(5000)
                .setSeekBackIncrementMs(5000)
                .setMediaSourceFactory(mediaSourceFactory)
                .setRenderersFactory(perPlayerRenderers)
                .build()
        playerRef = player

        // The output the user picked, if any: a player built for the next track, a crossfade or a
        // precache starts where the others are playing rather than back on the system's choice.
        outputRouter.preferredDevice?.let { player.setPreferredAudioDevice(it) }
        if (ownsSession && sharedAudioSessionId > 0) {
            player.audioSessionId = sharedAudioSessionId
        }
        Logger.i(
            TAG,
            "Switch#606 buildPlayer: id=$mediaId ownsSession=$ownsSession route=${activeOutput?.kind} " +
                "floatTrack=false btBitDepth=${bluetoothTracker.codec.value?.bitDepth} " +
                "session=${player.audioSessionId} shared=$sharedAudioSessionId",
        )

        // Every way a player starts (play(), a precache promoted, a crossfade's incoming player)
        // goes through playWhenReady, so 8D learns it here without being threaded through them all.
        player.addListener(
            object : Player.Listener {
                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) {
                    if (playWhenReady) eightD.markStarted()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player === currentPlayer) {
                        val isRebuffering = playbackState == Player.STATE_BUFFERING
                        if (isRebuffering) {
                            lastRebufferElapsedMs.set(SystemClock.elapsedRealtime())
                            loadControl.recordRebuffer()
                        } else if (playbackState == Player.STATE_READY) {
                            loadControl.recordCleanPlaybackTick()
                        }
                        networkArbitrator.reportActivePlayback(
                            bufferedMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L),
                            isPlaying = player.playWhenReady && playbackState == Player.STATE_READY,
                            isRebuffering = isRebuffering,
                            nowMs = SystemClock.elapsedRealtime(),
                        )
                    }
                }
            },
        )

        // Signal-chain telemetry: recorded against this player whatever becomes of it, and
        // published only while it is the current one (see pipelineCollector).
        pipelineCollector.attach(player, AUDIO_ENCODING_PCM_FLOAT)
        player.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    Logger.i(
                        TAG,
                        "Switch#606 audioInputFormat: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "mime=${format.sampleMimeType} container=${format.containerMimeType} " +
                            "codecs=${format.codecs} sr=${format.sampleRate} ch=${format.channelCount} " +
                            "bitrate=${format.bitrate} session=${player.audioSessionId}",
                    )
                    pipelineCollector.onInputFormat(
                        token = player,
                        mimeType = format.sampleMimeType,
                        containerMimeType = format.containerMimeType,
                        codecs = format.codecs,
                        bitrateBps = format.bitrate.takeIf { it > 0 },
                        sampleRateHz = format.sampleRate.takeIf { it > 0 },
                        channelCount = format.channelCount.takeIf { it > 0 },
                    )
                }

                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    Logger.i(
                        TAG,
                        "Switch#606 audioDecoderInit: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "decoder=$decoderName initMs=$initializationDurationMs session=${player.audioSessionId}",
                    )
                    pipelineCollector.onDecoderInitialized(player, decoderName)
                }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    Logger.i(
                        TAG,
                        "Switch#606 audioTrackInit: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "enc=${audioTrackConfig.encoding} sr=${audioTrackConfig.sampleRate} " +
                            "chCfg=${audioTrackConfig.channelConfig} offload=${audioTrackConfig.offload} " +
                            "tunnel=${audioTrackConfig.tunneling} buf=${audioTrackConfig.bufferSize} " +
                            "session=${player.audioSessionId}",
                    )
                    pipelineCollector.onAudioTrackInitialized(
                        token = player,
                        encoding = audioTrackConfig.encoding,
                        sampleRateHz = audioTrackConfig.sampleRate.takeIf { it > 0 },
                        bufferSizeBytes = audioTrackConfig.bufferSize.takeIf { it > 0 },
                    )
                }

                override fun onAudioTrackReleased(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    Logger.i(
                        TAG,
                        "Switch#606 audioTrackReleased: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "enc=${audioTrackConfig.encoding} sr=${audioTrackConfig.sampleRate} " +
                            "chCfg=${audioTrackConfig.channelConfig} buf=${audioTrackConfig.bufferSize} " +
                            "session=${player.audioSessionId}",
                    )
                }

                override fun onAudioUnderrun(
                    eventTime: AnalyticsListener.EventTime,
                    bufferSize: Int,
                    bufferSizeMs: Long,
                    elapsedSinceLastFeedMs: Long,
                ) {
                    Logger.w(
                        TAG,
                        "Switch#606 audioUnderrun: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "buf=$bufferSize bufMs=$bufferSizeMs elapsedMs=$elapsedSinceLastFeedMs " +
                            "session=${player.audioSessionId}",
                    )
                }

                override fun onAudioSinkError(
                    eventTime: AnalyticsListener.EventTime,
                    audioSinkError: Exception,
                ) {
                    Logger.e(
                        TAG,
                        "Switch#606 audioSinkError: id=$mediaId isCurrent=${player === currentPlayer} " +
                            "err=${audioSinkError.message} session=${player.audioSessionId}",
                    )
                }
            },
        )

        return PlayerWithFilter(player, crossfadeFilter)
    }

    // ========== Playback Control ==========

    override fun play() {
        Logger.d(TAG, "play() called (state: $internalState, playWhenReady: $internalPlayWhenReady, released: $isReleased, releasing: $isReleasing)")
        if (isReleasing) return
        ensureInitialized()
        runOnMainSync { playInternal() }
    }

    private fun playInternal() {
        if (isReleasing || isReleased) return
        val capturedEpoch = commandEpoch.incrementAndGet()
        castRemotePlayer?.let { remote ->
            internalPlayWhenReady = true
            pendingLoadTracker.updatePlayWhenReady(true)
            remote.play()
            return
        }
        internalPlayWhenReady = true
        pendingLoadTracker.updatePlayWhenReady(true)
        when (internalState) {
            InternalState.IDLE -> {
                if (playlist.isNotEmpty() && localCurrentMediaItemIndex >= 0) {
                    if (!requestAudioFocusInternal()) {
                        Logger.w(TAG, "Play: Audio focus denied; keeping playWhenReady=false")
                        internalPlayWhenReady = false
                    } else if (currentLoadJob?.isActive != true) {
                        val targetIndex = localCurrentMediaItemIndex
                        activeSessionScopeOrNull()?.launch {
                            if (commandEpoch.get() == capturedEpoch) {
                                loadAndPlayTrackInternal(targetIndex, 0L, true)
                            }
                        }
                    }
                } else {
                    Logger.w(TAG, "Play: Called in IDLE with empty playlist")
                }
            }

            InternalState.READY, InternalState.ENDED, InternalState.PAUSED -> {
                currentPlayer?.let { player ->
                    if (!requestAudioFocusInternal()) {
                        Logger.w(TAG, "Play: Audio focus denied; skipping player.play()")
                        internalPlayWhenReady = false
                        return
                    }
                    // At the end of the queue `play()` only sets playWhenReady, which does
                    // nothing while the player sits in STATE_ENDED — the press would look
                    // ignored. Rewind first so the last track replays.
                    if (internalState == InternalState.ENDED) {
                        Logger.d(TAG, "Play: replaying from the start after end of queue")
                        // ADR-027: replay-after-end is a new playback instance
                        // of the same song — fresh pin epoch, parked wins
                        // re-arm under the new epoch.
                        currentMediaItem?.mediaId?.let {
                            onNewPlaybackInstance(it, "replay_after_end", evaluatePending = false)
                        }
                        player.seekTo(0L)
                    }
                    player.play()
                    transitionToState(InternalState.PLAYING)
                } ?: Logger.w(TAG, "Play called but currentPlayer is null")
            }

            InternalState.PREPARING -> {
                if (!requestAudioFocusInternal()) {
                    Logger.w(TAG, "Play: Audio focus denied during PREPARING")
                    internalPlayWhenReady = false
                } else {
                    Logger.d(TAG, "Play: During PREPARING - will auto-play when ready")
                }
            }

            InternalState.PLAYING -> {
                cachedIsLoading = false
            }

            else -> {
                Logger.w(TAG, "Play: Called in invalid state: $internalState")
            }
        }
        // ADR-027 level trigger: a swap held while paused executes now
        // that play was requested (guard re-checks readiness inside).
        if (internalPlayWhenReady) {
            evaluatePendingSwap("play_when_ready")
        }
    }

    override fun pause() {
        Logger.d(TAG, "pause() called (state: $internalState, playWhenReady: $internalPlayWhenReady)")
        if (isReleasing || isReleased) return
        runOnMainSync { pauseInternal(abandonFocus = true) }
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        if (isReleasing || isReleased) return
        commandEpoch.incrementAndGet()
        pendingLoadTracker.updatePlayWhenReady(false)
        autoAdvance.clearAll()
        castRemotePlayer?.let { remote ->
            internalPlayWhenReady = false
            remote.pause()
            if (abandonFocus) {
                audioFocusCoordinator.onUserPause()
            }
            internalSleepFadeFactor = 1f
            return
        }
        try {
            cancelSaavnHotSwap()
            forwardingPlayer.suppressPlaybackEnded = false
            if (isCrossfading) {
                Logger.d(TAG, "Pause: committing incoming (A+1) and pausing in place")
                commitIncomingAsCurrentInternal()
            }

            when (internalState) {
                InternalState.PLAYING, InternalState.READY -> {
                    currentPlayer?.let { player ->
                        player.playWhenReady = false
                        player.pause()
                        transitionToState(InternalState.PAUSED)
                        internalPlayWhenReady = false
                    }
                }

                InternalState.PREPARING -> {
                    internalPlayWhenReady = false
                    currentPlayer?.let { player ->
                        player.playWhenReady = false
                        player.pause()
                    }
                    secondaryPlayer?.let { player ->
                        player.playWhenReady = false
                        player.pause()
                    }
                }

                else -> {
                    Logger.w(TAG, "Pause: Called in invalid state: $internalState")
                }
            }
            if (abandonFocus) {
                audioFocusCoordinator.onUserPause()
            }
            evaluatePendingSwap("pause")
        } finally {
            internalSleepFadeFactor = 1f
        }
    }

    override fun stop() {
        if (isReleasing || isReleased) return
        runOnMainSync { stopInternal() }
    }

    private fun stopInternal() {
        if (isReleasing || isReleased) return
        commandEpoch.incrementAndGet()
        castRemotePlayer?.let { remote ->
            remote.stop()
            audioFocusCoordinator.onStopOrRelease()
            return
        }
        cancelSaavnHotSwap()
        publishIdleForCurrent()
        autoAdvance.clearAll()
        cancelCrossfadeMessage()
        forwardingPlayer.suppressPlaybackEnded = false
        currentPlayer?.let { player ->
            Logger.d(TAG, "Stop called")
            player.playWhenReady = false
            player.stop()
        }
        secondaryPlayer?.let { player ->
            player.playWhenReady = false
            player.stop()
        }
        gainMixer.resetForStop()
        transitionToState(InternalState.IDLE)
        stopPositionUpdates()
        audioFocusCoordinator.onStopOrRelease()
        notifyEqualizerIntent(false)
    }

    override fun seekTo(positionMs: Long) {
        if (isReleasing || isReleased) return
        // A live broadcast is followed at its live edge: its seek bar shows LIVE, not a length.
        if (isCurrentTrackLive()) return
        castRemotePlayer?.let { remote ->
            remote.seekTo(positionMs)
            cachedPosition = positionMs
            return
        }
        // Reflected immediately so the progress bar does not snap back.
        cachedPosition = positionMs
        pendingLoadTracker.updateStartPosition(positionMs)
        runOnMainSync { seekToInternal(positionMs) }
    }

    private fun seekToInternal(positionMs: Long) {
        if (isReleasing || isReleased) return
        commandEpoch.incrementAndGet()
        autoAdvance.clearAll()
        // ADR-030 review #7: seek-to-start is a new playback instance —
        // roll the epoch (drops the stale YOUTUBE pin) before seeking.
        if (positionMs == 0L) {
            currentMediaItem?.mediaId?.let {
                onNewPlaybackInstance(it, "seek_to_start", evaluatePending = false)
            }
        }
        cancelSaavnHotSwap()
        // Seeking mid-crossfade: commit the incoming track (A+1) as current first, the same way
        // pause() does. The progress bar the user just dragged belongs to A+1 — that is the
        // track the UI shows and the one position updates are read from during a crossfade.
        // Without this the seek lands on the *outgoing* track while the crossfade carries on,
        // so the old song keeps playing underneath and the seek appears to do nothing.
        if (isCrossfading) {
            Logger.d(TAG, "seekTo: committing incoming (A+1) before seeking")
            commitIncomingAsCurrentInternal()
        }
        currentPlayer?.let { player ->
            try {
                player.seekTo(positionMs)
            } catch (e: Exception) {
                Logger.e(TAG, "Seek exception: ${e.message}", e)
            }
        }
        // ADR-027: the seek cancelled any in-flight prepare (pending stays
        // armed); re-evaluate once the seek settles, debounced so scrub
        // drag ticks don't churn secondary players.
        scheduleEvaluatePendingSwap(SAAVN_SEEK_EVAL_DEBOUNCE_MS, "seek_settled")
    }

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {
        if (isReleasing || isReleased) return
        if (mediaItemIndex !in playlist.indices) return
        runOnMainSync { seekToIndexInternal(mediaItemIndex, positionMs) }
    }

    private fun seekToIndexInternal(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {
        if (isReleasing || isReleased) return
        val capturedEpoch = commandEpoch.incrementAndGet()
        // ADR-030 review #7: same-item restart at 0 is a new instance
        // (the load path's funnel only fires for different items).
        if (positionMs == 0L && mediaItemIndex == localCurrentMediaItemIndex) {
            playlist.getOrNull(mediaItemIndex)?.mediaId?.let {
                onNewPlaybackInstance(it, "seek_to_start", evaluatePending = false)
            }
        }
        cancelSaavnHotSwap()
        autoAdvance.clearAll()
        cancelCrossfadeMessage()
        val shouldPlay = internalPlayWhenReady

        // Cancel any ongoing crossfade
        if (isCrossfading) {
            Logger.d(TAG, "seekTo: Cancelling crossfade")
            crossfadeJob?.cancel()
            crossfadeJob = null
            currentPlayerFilter?.enabled = false
            secondaryPlayerFilter?.enabled = false
            secondaryPlayer?.release()
            secondaryPlayer = null
            secondaryPlayerFilter = null
            setCrossfading(false)
            gainMixer.resetForStop()
        }

        // Cancel any ongoing load
        currentLoadJob?.cancel()

        // Load the new track
        localCurrentMediaItemIndex = mediaItemIndex
        unpinCurrent()
        activeSessionScopeOrNull()?.launch {
            if (commandEpoch.get() == capturedEpoch) {
                loadAndPlayTrackInternal(mediaItemIndex, positionMs, shouldPlay)
            }
        }
    }

    override fun seekBack() {
        val newPosition = (currentPosition - 5000).coerceAtLeast(0)
        seekTo(newPosition)
    }

    override fun seekForward() {
        val end = duration.takeIf { it > 0 } ?: cachedDuration
        val newPosition = (currentPosition + 5000).coerceAtMost(end)
        seekTo(newPosition)
    }

    override fun seekToNext() {
        activeSessionScopeOrNull()?.launch {
            // During crossfade A→A+1, "next" commits A+1 as current (Direction 1: the UI already
            // shows A+1) and then advances to A+2. Outside crossfade it advances normally.
            val wasCrossfading = isCrossfading
            if (wasCrossfading) {
                Logger.d(TAG, "seekToNext: committing incoming (A+1), then advancing to A+2")
                commitIncomingAsCurrentInternal()
            }
            if (hasNextMediaItem()) {
                seekTo(getNextMediaItemIndex(), 0)
            } else if (wasCrossfading) {
                // A+1 was the last track — stay on it (already promoted), just refresh metadata.
                forwardingPlayer.notifyMediaItemChanged()
            }
        }
    }

    override fun seekToPrevious() {
        activeSessionScopeOrNull()?.launch {
            // During a crossfade, commit the incoming track (A+1) as current FIRST, so the
            // 3-second rule below evaluates against A+1's position/index (Direction 1).
            if (isCrossfading) {
                Logger.d(TAG, "seekToPrevious: committing incoming (A+1) first")
                commitIncomingAsCurrentInternal()
            }

            // Standard music player behavior:
            // - Position > 3s  → seek to start of current track
            // - Position <= 3s → go to previous track
            val positionThresholdMs = 3000L
            val position = currentPosition
            // A live broadcast has no start to go back to, so Previous always means the previous track.
            if (position > positionThresholdMs && !isCurrentTrackLive()) {
                Logger.d(TAG, "seekToPrevious: pos=${position}ms > ${positionThresholdMs}ms — seeking to start")
                seekTo(0)
            } else if (hasPreviousMediaItem()) {
                Logger.d(TAG, "seekToPrevious: pos=${position}ms <= ${positionThresholdMs}ms — going to previous track")
                val prevIndex = getPreviousMediaItemIndex()
                seekTo(prevIndex, 0)
            } else if (!isCurrentTrackLive()) {
                Logger.d(TAG, "seekToPrevious: No previous item, seeking to start")
                seekTo(0)
            }
        }
    }

    override fun seekToPreviousMediaItem() {
        activeSessionScopeOrNull()?.launch {
            // Mirror seekToPrevious(): commit the incoming track (A+1) as current first.
            if (isCrossfading) {
                Logger.d(TAG, "seekToPreviousMediaItem: committing incoming (A+1) first")
                commitIncomingAsCurrentInternal()
            }

            // Always advance to the previous track regardless of `cachedPosition` —
            // skips the 3-second "seek to start" rule used by seekToPrevious().
            if (hasPreviousMediaItem()) {
                val prevIndex = getPreviousMediaItemIndex()
                Logger.d(TAG, "seekToPreviousMediaItem: jumping to previous index=$prevIndex")
                seekTo(prevIndex, 0)
            } else {
                Logger.d(TAG, "seekToPreviousMediaItem: No previous item — no-op")
            }
        }
    }

    /**
     * An empty playlist that gains an item points at it, as ExoPlayer's own does. clearMediaItems()
     * leaves the index at -1 and nothing else moves it, so prepare() below loaded nothing and Add to
     * queue with nothing loaded (fresh start, or after closing the mini player) never played.
     */
    private fun pointAtFirstItemIfUnset() {
        if (localCurrentMediaItemIndex < 0 && playlist.isNotEmpty()) localCurrentMediaItemIndex = 0
    }

    override fun prepare() {
        ensureInitialized()
        activeSessionScopeOrNull()?.launch {
            if (playlist.isNotEmpty() && localCurrentMediaItemIndex >= 0 && currentLoadJob?.isActive != true) {
                loadAndPlayTrackInternal(localCurrentMediaItemIndex, 0, internalPlayWhenReady)
            }
        }
    }

    // ========== Media Item Management ==========

    override fun setMediaItem(mediaItem: GenericMediaItem) {
        setMediaItem(mediaItem, startPositionMs = 0L, playWhenReady = internalPlayWhenReady)
    }

    override fun setMediaItem(
        mediaItem: GenericMediaItem,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        ensureInitialized()
        internalPlayWhenReady = playWhenReady
        val loadEpoch = pendingLoadTracker.begin(startPositionMs, playWhenReady)
        activeSessionScopeOrNull()?.launch {
            val target = pendingLoadTracker.peekIfCurrent(loadEpoch) ?: return@launch
            try {
                cancelSaavnHotSwap()
                autoAdvance.clearAll()
                cancelCrossfadeMessage()
                // Cancel ongoing operations
                currentLoadJob?.cancel()
                cancelPrecaching()

                playlist.clear()
                clearAllPrecacheInternal()
                playlist.add(mediaItem)
                localCurrentMediaItemIndex = 0

                if (internalShuffleModeEnabled) {
                    createShuffleOrder()
                }

                notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
                val latest = pendingLoadTracker.peekIfCurrent(loadEpoch) ?: target
                loadAndPlayTrackInternal(0, latest.startPositionMs, latest.playWhenReady)
            } finally {
                pendingLoadTracker.clearIfCurrent(loadEpoch)
            }
        }
    }

    override fun replaceCurrentMediaItem(
        mediaItem: GenericMediaItem,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        ensureInitialized()
        if (playlist.isEmpty()) {
            setMediaItem(mediaItem, startPositionMs, playWhenReady)
            return
        }
        val activeIndex = localCurrentMediaItemIndex.coerceIn(0, playlist.lastIndex)
        internalPlayWhenReady = playWhenReady
        val loadEpoch = pendingLoadTracker.begin(startPositionMs, playWhenReady)
        activeSessionScopeOrNull()?.launch {
            val target = pendingLoadTracker.peekIfCurrent(loadEpoch) ?: return@launch
            try {
                cancelSaavnHotSwap()
                autoAdvance.clearAll()
                cancelCrossfadeMessage()
                currentLoadJob?.cancel()
                playlist[activeIndex] = mediaItem
                localCurrentMediaItemIndex = activeIndex
                notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
                val latest = pendingLoadTracker.peekIfCurrent(loadEpoch) ?: target
                loadAndPlayTrackInternal(activeIndex, latest.startPositionMs, latest.playWhenReady)
            } finally {
                pendingLoadTracker.clearIfCurrent(loadEpoch)
            }
        }
    }

    override fun setVideoRenderingEnabled(enabled: Boolean) {
        videoRenderingEnabled = enabled
        if (!isSessionActive) return
        mainHandler.post {
            val player = currentPlayer ?: return@post
            player.trackSelectionParameters =
                player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
                    .build()
        }
    }

    override fun addMediaItem(mediaItem: GenericMediaItem) {
        val previousSize = playlist.size
        playlist.add(mediaItem)
        pointAtFirstItemIfUnset()

        if (internalShuffleModeEnabled) {
            insertAppendedIntoShuffleOrder()
        }

        notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
        if (checkAutoAdvanceOnAppend(previousSize)) return

        // Re-precache only when the appended track is one of the next ones Next plays. Under shuffle that
        // is its distance in the shuffled order, not in the playlist; re-triggering on every append of a
        // batch would cancel an in-flight extraction each time. The trigger keeps the precaches Next still
        // reaches and releases the rest, so it needs no clear first (that threw away the next player).
        val landsInPrecache =
            if (internalShuffleModeEnabled) {
                val gap =
                    (shuffleIndices.getOrNull(playlist.lastIndex) ?: -1) -
                        (shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: -1)
                gap in 1..maxPrecacheCount
            } else {
                playlist.size - 1 - currentMediaItemIndex <= maxPrecacheCount
            }
        if (landsInPrecache) {
            activeSessionScopeOrNull()?.launch { triggerPrecachingInternal() }
        }
    }

    override fun addMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        if (index in 0..playlist.size) {
            val previousSize = playlist.size
            val currentIndexBeforeInsert = localCurrentMediaItemIndex

            playlist.add(index, mediaItem)

            // Adjust current index if needed
            if (index <= localCurrentMediaItemIndex) {
                localCurrentMediaItemIndex++
            }
            pointAtFirstItemIfUnset()

            // Update shuffle order if enabled
            if (internalShuffleModeEnabled) {
                if (currentIndexBeforeInsert >= 0 && index == currentIndexBeforeInsert + 1) {
                    val currentShufflePos = shuffleIndices.getOrNull(currentIndexBeforeInsert) ?: 0
                    insertIntoShuffleOrder(index, currentShufflePos)
                    pinnedNextItems.add(mediaItem)
                } else {
                    createShuffleOrder()
                }
            }

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
            if (checkAutoAdvanceOnAppend(previousSize)) return

            // Same as the append above: under shuffle the insert may reorder what Next plays.
            if (internalShuffleModeEnabled || index - 1 - currentMediaItemIndex <= maxPrecacheCount) {
                activeSessionScopeOrNull()?.launch { triggerPrecachingInternal() }
            }
        }
    }

    override fun removeMediaItem(index: Int) {
        activeSessionScopeOrNull()?.launch {
            // Bounds checked INSIDE the launch, on the same queue as removeAt: a removal queued
            // earlier (a radio trimming its history) can shrink the playlist between an outside check
            // and this body — issue #2156's crash shape, fixed the same way in MpvPlayerAdapter.
            if (index !in playlist.indices) return@launch
            cancelSaavnHotSwap()
            // Where the track sat in the shuffled order, read before the order loses it.
            val shuffledPos = if (internalShuffleModeEnabled) shuffleIndices.getOrNull(index) ?: -1 else -1
            val track = playlist.removeAt(index)
            // Only this track leaves the shuffled order, before anything below reads the order.
            // Rebuilding it here (createShuffleOrder) reshuffled the whole queue every time one track
            // was removed with shuffle on.
            if (internalShuffleModeEnabled) removeFromShuffleOrder(index)
            pinnedNextItems.remove(track)

            // Remove from precache
            precachedPlayers.remove(track.mediaId)?.let { cached ->
                cleanupPlayerInternal(cached.player)
            }

            when {
                index < localCurrentMediaItemIndex -> {
                    localCurrentMediaItemIndex--
                    clearPrecacheExceptCurrentInternal()
                    triggerPrecachingInternal()
                }

                index == localCurrentMediaItemIndex -> {
                    if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                        // The track after it in the shuffled order takes over, not the next one in
                        // the playlist: the removal shifted that track into the removed one's slot.
                        localCurrentMediaItemIndex = shuffleOrder[shuffledPos.coerceIn(0, shuffleOrder.lastIndex)]
                    } else if (localCurrentMediaItemIndex >= playlist.size) {
                        localCurrentMediaItemIndex = playlist.size - 1
                    }
                    unpinCurrent()
                    if (localCurrentMediaItemIndex >= 0) {
                        loadAndPlayTrackInternal(localCurrentMediaItemIndex, 0, internalPlayWhenReady)
                    } else {
                        cleanupCurrentPlayerInternal()
                    }
                }

                else -> {
                    clearPrecacheExceptCurrentInternal()
                    triggerPrecachingInternal()
                }
            }

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
        }
    }

    /**
     * Drops `[fromIndex, toIndex)` of already-played tracks in one pass: one precache pass, one
     * timeline notification, instead of repeating both per removed track (the cost shape of #2504).
     *
     * Indices count the UNSHUFFLED playlist, like [removeMediaItem] and [currentMediaItemIndex].
     * Only a range strictly BELOW the current track is accepted; anything else is refused rather
     * than guessed at, since getting it wrong stops playback. [onRemoved] hears back exactly once
     * either way, from inside this block — see [MediaPlayerInterface.removeMediaItems] for why.
     */
    override fun removeMediaItems(
        fromIndex: Int,
        toIndex: Int,
        onRemoved: (removedIds: List<String>) -> Unit,
    ) {
        activeSessionScopeOrNull()?.launch {
            // Everything is re-checked INSIDE the launch, on the same queue as the mutation: another
            // queued op (clearMediaItems / setMediaItem) can change the playlist between a
            // caller-thread check and this body, which is issue #2156's crash shape.
            val refused =
                fromIndex < 0 ||
                    toIndex <= fromIndex ||
                    toIndex > playlist.size ||
                    toIndex > localCurrentMediaItemIndex ||
                    // crossfadeFromIndex is a position in this same playlist and is NOT shifted here;
                    // a cancelled fade would revert to a track ~toIndex positions away.
                    isCrossfading ||
                    // With shuffle on, the tracks before the current one in this unshuffled list are
                    // not the played ones — they are part of what is still to come.
                    internalShuffleModeEnabled ||
                    // The receiver's queue window is mapped by absolute playlist positions
                    // (CastHandoffManager.remoteToPlaylist); shifting them sends it the wrong tracks.
                    isCastActive
            if (refused) {
                onRemoved(emptyList())
                return@launch
            }

            val removed = playlist.subList(fromIndex, toIndex).toList()
            playlist.subList(fromIndex, toIndex).clear()
            localCurrentMediaItemIndex -= removed.size
            // Before anything else can run, so the caller cuts its copy of the queue in this same step.
            onRemoved(removed.map { it.mediaId })

            removed.forEach { track ->
                precachedPlayers.remove(track.mediaId)?.let { cached ->
                    cleanupPlayerInternal(cached.player)
                }
            }
            // Everything removed sits behind the current track and precache is keyed by mediaId,
            // so the window ahead needs no rebuild — clearing it here would throw away the handle
            // the next crossfade is about to use. This only tops it back up, which also restores
            // any handle an id repeated in the dropped history took with it.
            triggerPrecachingInternal()

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
        }
    }

    override fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        activeSessionScopeOrNull()?.launch {
            // Same reason as removeMediaItem (issue #2156).
            if (fromIndex !in playlist.indices || toIndex !in playlist.indices) return@launch
            cancelSaavnHotSwap()
            val item = playlist.removeAt(fromIndex)
            playlist.add(toIndex, item)

            // Update current index
            localCurrentMediaItemIndex =
                when {
                    localCurrentMediaItemIndex == fromIndex -> {
                        toIndex
                    }
                    fromIndex < localCurrentMediaItemIndex && toIndex >= localCurrentMediaItemIndex -> {
                        localCurrentMediaItemIndex - 1
                    }
                    fromIndex > localCurrentMediaItemIndex && toIndex <= localCurrentMediaItemIndex -> {
                        localCurrentMediaItemIndex + 1
                    }
                    else -> {
                        localCurrentMediaItemIndex
                    }
                }

            if (internalShuffleModeEnabled) {
                createShuffleOrder()
            }

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")

            clearPrecacheExceptCurrentInternal()
            triggerPrecachingInternal()
        }
    }

    override fun moveShuffledItem(
        fromShuffledIndex: Int,
        toShuffledIndex: Int,
    ) {
        activeSessionScopeOrNull()?.launch {
            // Same reason as removeMediaItem (issue #2156): checked against the order as it is now.
            if (!internalShuffleModeEnabled) return@launch
            if (fromShuffledIndex !in shuffleOrder.indices || toShuffledIndex !in shuffleOrder.indices) return@launch
            // Only the play order moves. Playlist indices stay where they were, and with them the
            // current index and the position a running crossfade would revert to.
            shuffleOrder.add(toShuffledIndex, shuffleOrder.removeAt(fromShuffledIndex))
            rebuildShuffleIndices()
            // Put right after the current track (Move to play next, or a drag), it keeps that slot
            // the way a Play next track does; moved anywhere else, it no longer holds one.
            playlist.getOrNull(shuffleOrder[toShuffledIndex])?.let { moved ->
                if (toShuffledIndex == (shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: -1) + 1) {
                    pinnedNextItems.add(moved)
                } else {
                    pinnedNextItems.remove(moved)
                }
            }

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")

            // What plays next may have changed.
            clearPrecacheExceptCurrentInternal()
            triggerPrecachingInternal()
        }
    }

    override fun clearMediaItems() {
        activeSessionScopeOrNull()?.launch {
            cancelSaavnHotSwap()
            autoAdvance.clearAll()
            cancelCrossfadeMessage()
            playlist.clear()
            localCurrentMediaItemIndex = -1
            clearShuffleOrder()
            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")
            cleanupCurrentPlayerInternal()
            clearAllPrecacheInternal()
        }
    }

    override fun replaceMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        activeSessionScopeOrNull()?.launch {
            // Same reason as removeMediaItem (issue #2156).
            if (index !in playlist.indices) return@launch
            cancelSaavnHotSwap()
            playlist[index] = mediaItem

            precachedPlayers.remove(mediaItem.mediaId)?.let { cached ->
                cleanupPlayerInternal(cached.player)
            }

            if (internalShuffleModeEnabled) {
                createShuffleOrder()
            }

            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")

            if (index == localCurrentMediaItemIndex) {
                loadAndPlayTrackInternal(index, 0, internalPlayWhenReady)
            } else {
                triggerPrecachingInternal()
            }
        }
    }

    override fun getMediaItemAt(index: Int): GenericMediaItem? = playlist.getOrNull(index)

    override fun getCurrentMediaTimeLine(): List<GenericMediaItem> =
        if (internalShuffleModeEnabled) {
            shuffleOrder.mapNotNull { shuffledIndex -> playlist.getOrNull(shuffledIndex) }
        } else {
            playlist.toList()
        }

    override fun getUnshuffledIndex(shuffledIndex: Int): Int =
        if (internalShuffleModeEnabled) {
            shuffleOrder.getOrNull(shuffledIndex) ?: -1
        } else {
            shuffledIndex
        }

    // ========== Playback State Properties ==========

    override val isPlaying: Boolean
        get() = castRemotePlayer?.isPlaying ?: (internalState == InternalState.PLAYING)

    /** Player whose timeline the UI follows: the incoming one while crossfading. */
    private fun timelinePlayer(): ExoPlayer? = if (isCrossfading) secondaryPlayer ?: currentPlayer else currentPlayer

    // Seek paths (seekBack/Forward, the 3s previous-track rule) aim from this
    // getter, so on the player application thread it reads the timeline player
    // live instead of whichever value the 50ms poll last wrote (#569). ExoPlayer
    // getters must stay on the application looper (#573 review), so off-thread
    // callers (handler ticker, IO coroutines) keep the poll-cached value.
    override val currentPosition: Long
        get() =
            castRemotePlayer?.currentPosition
                ?: timelinePlayer()?.takeIf { Looper.myLooper() === it.applicationLooper }?.currentPosition?.takeIf { it >= 0L }
                ?: cachedPosition

    override val duration: Long
        get() {
            castRemotePlayer?.let { remote ->
                return remote.duration.takeIf { it > 0 } ?: 0L
            }
            // Timeline player, matching currentPosition during crossfade (#573 review), and
            // looper-guarded like it: off-thread callers (Dispatchers.Default/IO collectors)
            // keep the poll-cached duration instead of tripping ExoPlayer's thread check
            // ("Player is accessed on the wrong thread").
            return timelinePlayer()?.takeIf { Looper.myLooper() === it.applicationLooper }?.duration?.takeIf { it > 0 }
                ?: cachedDuration
        }

    override val bufferedPosition: Long
        get() = castRemotePlayer?.bufferedPosition ?: cachedBufferedPosition

    override val bufferedPercentage: Int
        get() {
            val dur = duration
            if (dur <= 0) return 0
            return ((bufferedPosition * 100) / dur).toInt().coerceIn(0, 100)
        }

    override val currentMediaItem: GenericMediaItem?
        get() = playlist.getOrNull(localCurrentMediaItemIndex)

    override val currentMediaItemIndex: Int
        get() = localCurrentMediaItemIndex

    override val mediaItemCount: Int
        get() = playlist.size

    override val contentPosition: Long
        get() = castRemotePlayer?.contentPosition ?: cachedPosition

    override val playbackState: Int
        get() {
            // Media3 Player.STATE_* values match PlayerConstants 1:1.
            castRemotePlayer?.let { return it.playbackState }
            return when (internalState) {
                InternalState.IDLE -> PlayerConstants.STATE_IDLE
                InternalState.PREPARING -> PlayerConstants.STATE_BUFFERING
                InternalState.READY -> PlayerConstants.STATE_READY
                InternalState.PLAYING -> PlayerConstants.STATE_READY
                InternalState.ENDED -> PlayerConstants.STATE_ENDED
                InternalState.ERROR -> PlayerConstants.STATE_IDLE
                InternalState.PAUSED -> PlayerConstants.STATE_READY
            }
        }

    // ========== Navigation ==========

    // Repeat One only loops a track that ends on its own (handleTrackEndInternal);
    // Next and Previous move through the queue as they do with repeat off.
    override fun hasNextMediaItem(): Boolean =
        when (internalRepeatMode) {
            PlayerConstants.REPEAT_MODE_ALL -> true
            else ->
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos =
                        shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: -1
                    currentShufflePos >= 0 && currentShufflePos < shuffleOrder.lastIndex
                } else {
                    localCurrentMediaItemIndex < playlist.size - 1
                }
        }

    override fun hasPreviousMediaItem(): Boolean =
        when (internalRepeatMode) {
            PlayerConstants.REPEAT_MODE_ALL -> true
            else ->
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos =
                        shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: -1
                    currentShufflePos > 0
                } else {
                    localCurrentMediaItemIndex > 0
                }
        }

    /** The index Next plays after [from]; [from] itself when nothing follows it. [from] defaults to the
     *  current track, and precaching walks it forward to reach the track after next. */
    private fun getNextMediaItemIndex(from: Int = localCurrentMediaItemIndex): Int =
        when (internalRepeatMode) {
            PlayerConstants.REPEAT_MODE_ALL -> {
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos = shuffleIndices.getOrNull(from) ?: 0
                    val nextShufflePos = (currentShufflePos + 1) % shuffleOrder.size
                    shuffleOrder.getOrNull(nextShufflePos) ?: from
                } else {
                    if (from < playlist.size - 1) {
                        from + 1
                    } else {
                        0
                    }
                }
            }
            else -> {
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos = shuffleIndices.getOrNull(from) ?: 0
                    val nextShufflePos = currentShufflePos + 1
                    if (nextShufflePos < shuffleOrder.size) {
                        shuffleOrder.getOrNull(nextShufflePos) ?: from
                    } else {
                        from
                    }
                } else {
                    (from + 1).coerceAtMost(playlist.size - 1)
                }
            }
        }

    private fun getPreviousMediaItemIndex(): Int =
        when (internalRepeatMode) {
            PlayerConstants.REPEAT_MODE_ALL -> {
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos = shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: 0
                    val prevShufflePos =
                        if (currentShufflePos > 0) {
                            currentShufflePos - 1
                        } else {
                            shuffleOrder.size - 1
                        }
                    shuffleOrder.getOrNull(prevShufflePos) ?: localCurrentMediaItemIndex
                } else {
                    if (localCurrentMediaItemIndex > 0) {
                        localCurrentMediaItemIndex - 1
                    } else {
                        playlist.size - 1
                    }
                }
            }
            else -> {
                if (internalShuffleModeEnabled && shuffleOrder.isNotEmpty()) {
                    val currentShufflePos = shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: 0
                    val prevShufflePos = currentShufflePos - 1
                    if (prevShufflePos >= 0) {
                        shuffleOrder.getOrNull(prevShufflePos) ?: localCurrentMediaItemIndex
                    } else {
                        localCurrentMediaItemIndex
                    }
                } else {
                    (localCurrentMediaItemIndex - 1).coerceAtLeast(0)
                }
            }
        }

    // ========== Playback Modes ==========

    override var shuffleModeEnabled: Boolean
        get() = internalShuffleModeEnabled
        set(value) {
            if (internalShuffleModeEnabled == value) return

            internalShuffleModeEnabled = value

            if (value) {
                createShuffleOrder()
            } else {
                clearShuffleOrder()
            }

            val mediaItemList = getShuffledMediaItemList()
            listeners.forEach { it.onShuffleModeEnabledChanged(value, mediaItemList) }
            notifyTimelineChanged("TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED")

            Logger.d(TAG, "Shuffle mode ${if (value) "enabled" else "disabled"}")
        }

    override var repeatMode: Int
        get() = internalRepeatMode
        set(value) {
            if (internalRepeatMode == value) return
            internalRepeatMode = value
            listeners.forEach { it.onRepeatModeChanged(value) }
        }

    override var playWhenReady: Boolean
        get() = internalPlayWhenReady
        set(value) {
            internalPlayWhenReady = value
            if (value) play() else pause()
        }

    override var playbackParameters: GenericPlaybackParameters
        get() = GenericPlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
        set(value) {
            internalPlaybackSpeed = value.speed
            internalPlaybackPitch = value.pitch
            val params = PlaybackParameters(value.speed, value.pitch)
            currentPlayer?.playbackParameters = params
            // Also apply to secondary player during crossfade
            secondaryPlayer?.playbackParameters = params
            hotSwapPlayer?.playbackParameters = params
            // Receiver support varies (speed only, no pitch) — best-effort while casting.
            castRemotePlayer?.let { remote ->
                runCatching { remote.playbackParameters = params }
            }
        }

    // ========== Audio Settings ==========

    override val audioSessionId: Int
        get() = currentPlayer?.audioSessionId ?: 0

    override var volume: Float
        get() = internalVolume
        set(value) {
            Logger.w(TAG, "Setting volume to $value")
            internalVolume = value.coerceIn(0f, 1f)
            castRemotePlayer?.volume = internalVolume
            gainMixer.setMaster(internalVolume)
            listeners.forEach { it.onVolumeChanged(internalVolume) }
        }

    override fun muteForHandoff(handoffEpoch: Long) {
        gainMixer.muteForHandoff(handoffEpoch)
    }

    override fun releaseHandoffMute(expectedEpoch: Long?) {
        gainMixer.releaseHandoffMute(expectedEpoch)
    }

    override var albumTrackIds: Set<String>
        get() = internalAlbumTrackIds
        set(value) {
            internalAlbumTrackIds = value
        }

    override var sleepFadeFactor: Float
        get() = internalSleepFadeFactor
        set(value) {
            // Nothing to push: each player's SleepFadeAudioProcessor samples this on every buffer.
            // That is the whole point of keeping it off the `volume` line, which the crossfade ramp
            // owns and rewrites fifty times per transition.
            //
            // Deliberately not forwarded to castRemotePlayer, unlike `volume` above. While casting
            // the local pipeline produces no audio, so the processor never sees data and the fade
            // would have to be rebuilt as a volume ramp on the receiver. Decided against: the sleep
            // timer simply stops the cast device without fading.
            internalSleepFadeFactor = value.coerceIn(0f, 1f)
        }

    /**
     * Hand the equalizer a new curve.
     *
     * Nothing is pushed anywhere, for the same reason the sleep fade pushes nothing: the value is
     * sampled per buffer. A fresh [EqualizerCurve] is allocated on every call precisely so each
     * processor can decide whether to rebuild its coefficients with one reference comparison,
     * rather than diffing eleven floats on every buffer for the whole of playback.
     *
     * Not forwarded to `castRemotePlayer`: while casting, the audio is decoded on the receiver and
     * never passes through this pipeline at all, which is why the settings screen greys the
     * equalizer out for the duration.
     */
    override fun setEqualizer(
        bandsDb: List<Float>,
        preampDb: Float,
    ) {
        internalEqualizerCurve = EqualizerCurve(bandsDb, preampDb)
    }

    /**
     * Hand the delay and the reverb a new setting.
     *
     * Nothing is pushed anywhere, for the reason [setEqualizer] pushes nothing: the value is
     * sampled per buffer. A fresh [AudioEffects] is allocated on every call precisely so each
     * processor can decide whether to re-derive its taps — or rebuild its partitioned impulse
     * response — with one reference comparison, rather than diffing the whole setting on every
     * buffer for the whole of playback.
     *
     * Not forwarded to `castRemotePlayer`, again like the equalizer: while casting, the audio is
     * decoded on the receiver and never passes through this pipeline at all.
     */
    override fun setAudioEffects(effects: AudioEffects) {
        internalAudioEffects = effects
    }

    override fun setEightD(effect: EightDEffect?) {
        eightDOrbit.setEffect(effect)
    }

    override fun setVolumeBoost(gainMultiplier: Float) {
        internalVolumeBoostGain = gainMultiplier.coerceIn(1.0f, 3.0f)
    }

    override var skipSilenceEnabled: Boolean
        get() = internalSkipSilence
        set(value) {
            internalSkipSilence = value
            currentPlayer?.skipSilenceEnabled = value
            // Also apply to secondary player during crossfade
            secondaryPlayer?.skipSilenceEnabled = value
            hotSwapPlayer?.skipSilenceEnabled = value
        }

    // ========== Listener Management ==========

    override fun addListener(listener: MediaPlayerListener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: MediaPlayerListener) {
        listeners.remove(listener)
    }

    // ========== Release Resources ==========

    override fun ensureInitialized() {
        if (!isReleased || isReleasing) return
        runOnMainSync { ensureInitializedInternal() }
    }

    private fun ensureInitializedInternal() {
        synchronized(lifecycleLock) {
            if (!isReleased || isReleasing) return
            Logger.w(TAG, "ensureInitialized: recreating session epoch and primary ExoPlayer")
            val parentScope = boundSessionScope ?: coroutineScope
            sessionJob = SupervisorJob(parentScope.coroutineContext[Job])
            adapterScope = CoroutineScope(parentScope.coroutineContext + sessionJob)
            if (sharedAudioSessionId == 0) {
                sharedAudioSessionId = allocateAudioSessionId()
            }
            val fresh = createExoPlayerInstance(ownsSession = true)
            currentPlayer = fresh.player
            currentPlayerFilter = fresh.filter
            forwardingPlayer.swapDelegate(fresh.player)
            pipelineCollector.promote(fresh.player)
            isReleased = false
            startSessionCollectors()
        }
    }

    override fun bindSession(
        generation: Long,
        sessionScope: CoroutineScope,
    ) {
        runOnMainSync {
            synchronized(lifecycleLock) {
                boundGeneration = generation
                boundSessionScope = sessionScope
                isReleasing = false
                if (isReleased || currentPlayer == null) {
                    isReleased = true
                    ensureInitializedInternal()
                } else {
                    // Preserve a live player primed right before onCreate(); re-parent only the
                    // session collectors onto the new generation's scope without duplicating jobs.
                    sessionJob.cancel()
                    sessionJob = SupervisorJob(sessionScope.coroutineContext[Job])
                    adapterScope = CoroutineScope(sessionScope.coroutineContext + sessionJob)
                    startSessionCollectors()
                }
                Logger.w(TAG, "bindSession: gen=$generation active=$isSessionActive sharedSession=$sharedAudioSessionId")
            }
        }
    }

    override fun beginRelease(generation: Long) {
        runOnMainSync {
            synchronized(lifecycleLock) {
                if (isReleased || isReleasing) return@synchronized
                if (boundGeneration != 0L && boundGeneration != generation) return@synchronized
                isReleasing = true
                commandEpoch.incrementAndGet()
                internalSleepFadeFactor = 1f
                internalPlayWhenReady = false
                eightDOrbit.setPlaying(false)
                // Cancel active work synchronously and halt audio output immediately, while
                // keeping ExoPlayers and sharedAudioSessionId alive for Step 3 snapshot reads.
                currentLoadJob?.cancel()
                precacheJob?.cancel()
                positionUpdateJob?.cancel()
                saavnHotSwapCollectJob?.cancel()
                saavnRaceCollectJob?.cancel()
                crossfadeJob?.cancel()
                hotSwapJob?.cancel()
                currentPlayer?.let {
                    runCatching {
                        it.playWhenReady = false
                        it.pause()
                    }
                }
                secondaryPlayer?.let {
                    runCatching {
                        it.playWhenReady = false
                        it.pause()
                    }
                }
                hotSwapPlayer?.let {
                    runCatching {
                        it.playWhenReady = false
                        it.pause()
                    }
                }
                Logger.w(TAG, "beginRelease: gen=$generation transport frozen")
            }
        }
    }

    override fun finishRelease(generation: Long) {
        runOnMainSync {
            synchronized(lifecycleLock) {
                if (isReleased) return@synchronized
                if (boundGeneration != 0L && boundGeneration != generation) return@synchronized
                releaseInternalLocked()
            }
        }
    }

    override fun release() {
        if (isReleased) return
        runOnMainSync { releaseInternal() }
    }

    private fun releaseInternal() {
        synchronized(lifecycleLock) {
            if (isReleased) return
            releaseInternalLocked()
        }
    }

    private fun releaseInternalLocked() {
        isReleased = true
        isReleasing = false
        boundGeneration = 0L
        boundSessionScope = null
        commandEpoch.incrementAndGet()
        internalSleepFadeFactor = 1f
        Logger.w(TAG, "releaseInternal: tearing down players, session jobs, and audio focus")
        eightDOrbit.setPlaying(false)
        // Cancel all ongoing session jobs (never cancel process-level coroutineScope)
        currentLoadJob?.cancel()
        precacheJob?.cancel()
        positionUpdateJob?.cancel()
        saavnHotSwapCollectJob?.cancel()
        saavnRaceCollectJob?.cancel()

        // Cancel crossfade
        crossfadeJob?.cancel()
        secondaryPlayer?.let {
            runCatching {
                it.playWhenReady = false
                it.stop()
                it.release()
            }
        }
        secondaryPlayer = null
        secondaryPlayerFilter = null
        currentPlayerFilter = null
        isCrossfading = false

        // Cancel JioSaavn hot-swap (#575): collector, in-flight prepare, watch
        // job and both retained players — nothing may outlive release().
        hotSwapJob?.cancel()
        hotSwapPlayer?.let { runCatching { cleanupPlayerInternal(it) } }
        hotSwapPlayer = null
        hotSwapFilter = null
        runCatching { releaseRetainedHotSwapOldPlayer() }

        duckGain = 1.0f
        gainMixer.setDuck(1.0f)
        gainMixer.resetForStop()
        runCatching { audioFocusCoordinator.onStopOrRelease() }
        sessionJob.cancel()
        runCatching { cleanupCurrentPlayerInternal(resetStateToIdle = true) }
        runCatching { clearAllPrecacheInternal() }
        sharedAudioSessionId = 0
    }

    // ========== Internal: State Transition ==========

    /**
     * State transition helper - mirrors GstreamerPlayerAdapter.transitionToState()
     */
    private fun propagatePlayerError(error: PlaybackException) {
        val genericError =
            PlayerError(
                errorCode =
                    when (error.errorCode) {
                        PlaybackException.ERROR_CODE_TIMEOUT -> PlayerConstants.ERROR_CODE_TIMEOUT
                        else -> error.errorCode
                    },
                errorCodeName = error.errorCodeName,
                message = error.message,
            )
        Logger.e(TAG, "Playback error: ${error.message}")
        listeners.forEach { it.onPlayerError(genericError) }
        transitionToState(InternalState.ERROR)
    }

    private fun transitionToState(newState: InternalState) {
        if (internalState == newState) {
            Logger.d(TAG, "State transition ignored: already in $newState")
            return
        }

        val oldState = internalState
        internalState = newState
        eightDOrbit.setPlaying(newState == InternalState.PLAYING)

        Logger.d(TAG, "State: $oldState -> $newState (playWhenReady=$internalPlayWhenReady)")

        // Update cached duration from player
        currentPlayer?.let {
            val dur = it.duration
            if (dur > 0L) {
                cachedDuration = dur
            }
        }

        // Notify listeners
        when (newState) {
            InternalState.PAUSED -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_READY) }
                listeners.forEach { it.onIsPlayingChanged(false) }
            }

            InternalState.IDLE -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_IDLE) }
                listeners.forEach { it.onIsPlayingChanged(false) }
            }

            InternalState.PREPARING -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING) }
            }

            InternalState.READY -> {
                if (internalPlayWhenReady) {
                    play()
                } else {
                    listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_READY) }
                    listeners.forEach { it.onIsPlayingChanged(false) }
                }
            }

            InternalState.PLAYING -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_READY) }
                listeners.forEach { it.onIsLoadingChanged(false) }
                listeners.forEach { it.onIsPlayingChanged(true) }
            }

            InternalState.ENDED -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_ENDED) }
                listeners.forEach { it.onIsPlayingChanged(false) }
            }

            InternalState.ERROR -> {
                listeners.forEach { it.onPlaybackStateChanged(PlayerConstants.STATE_IDLE) }
                listeners.forEach { it.onIsPlayingChanged(false) }
                listeners.forEach {
                    it.onPlayerError(
                        PlayerError(
                            errorCode = 403,
                            errorCodeName = "ERROR_UNKNOWN",
                            message = "Can not extract playable URL or playback error",
                        ),
                    )
                }
            }
        }
    }

    // ========== Internal: Load and Play Track ==========

    /**
     * Load and play track - mirrors GstreamerPlayerAdapter.loadAndPlayTrackInternal()
     *
     * Key difference: instead of extracting URL + creating PlayBin,
     * we create an ExoPlayer, set a MediaItem, and let MediaSourceFactory resolve the URL.
     */
    private fun GenericMediaItem.withResolvedMediaVersion(): GenericMediaItem {
        val cleanId =
            mediaId.takeIf { it.isNotBlank() }?.let { MediaStreamKey.parse(it).cleanId }
        if (cleanId != null && videoLegFallbackTracker.isUnreachable(cleanId)) {
            return copy(mediaVersion = MediaVersion.AUDIO_ONLY)
        }
        if (mediaVersion != null) return this
        val defaultVersion =
            if (watchVideoEnabled && metadata.description?.contains(MERGING_DATA_TYPE.VIDEO) == true) {
                MediaVersion.AUDIO_VIDEO
            } else {
                MediaVersion.AUDIO_ONLY
            }
        return copy(mediaVersion = defaultVersion)
    }

    private fun loadAndPlayTrackInternal(
        index: Int,
        startPositionMs: Long,
        shouldPlay: Boolean,
    ) {
        if (index !in playlist.indices) return

        cancelSaavnHotSwap()
        val mediaItem = playlist[index]
        val videoId = mediaItem.mediaId

        // Fresh-load session boundary (#573 review, ADR-027 epoch): a load starting
        // at 0 re-decides the Saavn provider instead of inheriting a previous play's
        // pin, so an earlier YouTube fallback cannot lock this play out of a landed
        // Saavn row. Reloads of the currently loaded item keep their pin (same-load
        // re-opens must not flip mid-stream); resume loads at a position keep it too.
        // Stop→replay (IDLE/ENDED same-item loads) also starts a new instance —
        // repeat-one bumps explicitly in handleTrackEndInternal before seekTo.
        if (
            startPositionMs == 0L &&
            (
                mediaItem.mediaId != loadedMediaId ||
                    internalState == InternalState.IDLE ||
                    internalState == InternalState.ENDED
                ) &&
            // ADR-030 review #15: a precached entry already rolled this
            // mediaId's pin epoch at precache creation — don't roll twice.
            !precachedPlayers.containsKey(videoId)
        ) {
            onNewPlaybackInstance(videoId, "fresh_load", bumpPinEpoch = true, evaluatePending = false)
        }
        loadedMediaId = videoId

        // While casting, playback starts on the receiver — never on a local ExoPlayer.
        castPlaybackRouter?.takeIf { isCastActive }?.let { router ->
            currentLoadJob?.cancel()
            listeners.forEach {
                it.onMediaItemTransition(mediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
            }
            router(index, startPositionMs, shouldPlay)
            return
        }

        // Cancel previous load
        currentLoadJob?.cancel()

        currentLoadJob =
            activeSessionScopeOrNull()?.launch {
                try {
                    transitionToState(InternalState.PREPARING)

                    // 1. Quiesce and detach the outgoing player before creating/promoting the
                    // incoming player so its AudioTrack stops feeding before the new one starts (#606).
                    cleanupPlayerListenerInternal()
                    stopPositionUpdates()
                    cancelCrossfadeMessage()
                    autoAdvance.resetStallWatchdog()
                    crossfadeJob?.cancel()
                    crossfadeJob = null
                    setCrossfading(false)

                    val oldPlayer = currentPlayer
                    val oldPlayerWasPlaying =
                        oldPlayer?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED } == true
                    val oldSessionId = oldPlayer?.audioSessionId ?: -1
                    val oldPlaybackState = oldPlayer?.playbackState ?: -1
                    if (oldPlayer != null) {
                        try {
                            oldPlayer.pause()
                            oldPlayer.stop()
                        } catch (e: Exception) {
                            Logger.w(TAG, "Error stopping old player: ${e.message}")
                        }
                    }

                    // Use precached player if available — unless it already failed. A precache that
                    // ran into a live broadcast holds nothing playable (its progressive source threw
                    // LiveStreamDetectedException while nobody was listening), so it is dropped and
                    // the track is built afresh, which now gives it an HLS source.
                    val cachedPlayerEntry =
                        if (mediaItem.mediaVersion != null) {
                            null
                        } else {
                            precachedPlayers.remove(videoId)?.let { cached ->
                                cached.retryListener?.let { cached.player.removeListener(it) }
                                if (cached.player.playerError == null) {
                                    cached
                                } else {
                                    cached.player.release()
                                    null
                                }
                            }
                        }
                    val player: ExoPlayer
                    val playerFilter: CrossfadeFilterAudioProcessor?
                    if (cachedPlayerEntry?.player != null) {
                        Logger.d(TAG, "Using precached player for $videoId")
                        player = cachedPlayerEntry.player
                        playerFilter = cachedPlayerEntry.filter
                        if (sharedAudioSessionId > 0 && player.audioSessionId != sharedAudioSessionId) {
                            player.audioSessionId = sharedAudioSessionId
                        }
                        player.setHandleAudioBecomingNoisy(true)
                    } else {
                        Logger.d(TAG, "Creating new player for $videoId")
                        val pwf = createExoPlayerInstance(mediaItem.mediaId)
                        player = pwf.player
                        playerFilter = pwf.filter
                        player.setMediaItem(mediaItem.withResolvedMediaVersion().toMedia3MediaItem())
                        player.trackSelectionParameters =
                            player.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !videoRenderingEnabled)
                                .build()
                        player.prepare()
                    }

                    // === CAREFUL ORDER for ForwardingPlayer integration ===

                    // 2. Set new player as current
                    currentPlayer = player
                    currentPlayerFilter = playerFilter
                    pipelineCollector.promote(player)

                    // 3. Swap ForwardingPlayer delegate (moves MediaSession's listeners from old to new)
                    forwardingPlayer.swapDelegate(player)

                    // 4. NOW release old player (it has no listeners anymore)
                    if (oldPlayer != null && oldPlayer !== player) {
                        pipelineCollector.detach(oldPlayer)
                        try {
                            oldPlayer.release()
                            Logger.i(
                                TAG,
                                "Switch#606 oldReleased: oldState=$oldPlaybackState " +
                                    "oldSession=$oldSessionId oldWasPlaying=$oldPlayerWasPlaying",
                            )
                        } catch (e: Exception) {
                            Logger.w(TAG, "Error releasing old player: ${e.message}")
                        }
                    }

                    Logger.i(
                        TAG,
                        "Switch#606 load: id=$videoId cached=${cachedPlayerEntry != null} " +
                            "oldWasPlaying=$oldPlayerWasPlaying oldSession=$oldSessionId " +
                            "newSession=${player.audioSessionId} shared=$sharedAudioSessionId " +
                            "startPos=$startPositionMs shouldPlay=$shouldPlay " +
                            "preSeek=${shouldPreSeekOnTrackLoad(startPositionMs)}",
                    )

                    // 5. Seek before attaching active listener only for non-zero resume offsets (ADR-032).
                    if (shouldPreSeekOnTrackLoad(startPositionMs)) {
                        player.seekTo(startPositionMs)
                        cachedPosition = startPositionMs
                    }

                    // 6. Setup our listener on new player
                    setupPlayerListenerInternal(player)

                    // ADR-029/030 review: a reused precached player is already
                    // READY — no STATE_READY will ever fire for this load.
                    // Publish provenance now, but evaluate via the scheduler
                    // (0ms): this load is still PREPARING at this point, so a
                    // direct evaluate would hold PLAYER_NOT_READY and strand
                    // the ticket; the scheduled run lands after PLAYING.
                    if (cachedPlayerEntry != null) {
                        onNewPlaybackInstance(videoId, "precached_promotion", bumpPinEpoch = false, evaluatePending = false)
                        publishIdleForCurrent()
                        scheduleEvaluatePendingSwap(0L, "precached_promotion")
                    }

                    // 6b. Notify MediaSession and adapter listeners AFTER currentPlayer is updated,
                    // so MediaServiceHandlerImpl.mayBeNormalizeVolume() binds to the new session (#606).
                    forwardingPlayer.notifyMediaItemChanged()
                    listeners.forEach {
                        it.onMediaItemTransition(
                            mediaItem,
                            PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                        )
                    }

                    // Auto-play if requested
                    if (shouldPlay) {
                        requestAudioFocusInternal()
                        player.play()
                        transitionToState(InternalState.PLAYING)
                    } else {
                        player.pause()
                        transitionToState(InternalState.READY)
                    }

                    forwardingPlayer.suppressPlaybackEnded = false

                    // Start position updates
                    startPositionUpdates()
                    lastTransitionMs = SystemClock.elapsedRealtime()

                    // Eagerly load audio metadata for auto crossfade calculations
                    // so it's available when position updates check the trigger threshold
                    if (crossfadeEnabled && crossfadeDurationMs == DataStoreManager.CROSSFADE_DURATION_AUTO) {
                        loadAudioMetaIfNeeded(videoId)
                    }

                    // Trigger precaching
                    triggerPrecachingInternal()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Logger.e(TAG, "Load track error: ${e.message}", e)
                    forwardingPlayer.suppressPlaybackEnded = false
                    transitionToState(InternalState.ERROR)
                }
            }
    }

    // ========== Internal: Player Listener Management ==========
    // Equivalent to setupPlayerListenersInternal / cleanupBusListenersInternal

    /**
     * Setup Player.Listener on the given player.
     * First removes any existing listener from the old player (like cleanupBusListenersInternal),
     * then creates and attaches a new listener to the given player.
     *
     * This is the KEY crossfade mechanism:
     * When crossfade starts, the listener is moved from old player to new player.
     * The old player's STATE_ENDED event is then ignored (no listener to handle it).
     */
    private fun setupPlayerListenerInternal(player: ExoPlayer) {
        // Clean up old listener first
        cleanupPlayerListenerInternal()

        val listener =
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player != currentPlayer) {
                        Logger.d(TAG, "Ignoring onPlaybackStateChanged from non-current player")
                        return
                    }
                    when (playbackState) {
                        Player.STATE_ENDED -> {
                            cancelCrossfadeMessage()
                            logAutoAdvanceSnapshot("STATE_ENDED", player)
                            Logger.d(TAG, "End of stream reached")
                            // Repeat One replays this track, so its end is not the end of playback.
                            if (hasNextMediaItem() || internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE) {
                                autoAdvance.clearLatch()
                                forwardingPlayer.suppressPlaybackEnded = true
                                transitionToState(InternalState.PREPARING)
                            } else {
                                autoAdvance.armLatchIfEligible(
                                    playWhenReady = internalPlayWhenReady && player.playWhenReady,
                                    hasNext = false,
                                    isRepeatOne = false,
                                )
                                transitionToState(InternalState.ENDED)
                            }
                            handleTrackEndInternal()
                        }

                        Player.STATE_READY -> {
                            // Always clear loading state when ExoPlayer is ready
                            // (handles both initial load AND mid-playback rebuffer)
                            if (cachedIsLoading) {
                                cachedIsLoading = false
                                listeners.forEach { it.onIsLoadingChanged(false) }
                            }
                            // Duration should be available now
                            val dur = player.duration
                            if (dur > 0) {
                                cachedDuration = dur
                                scheduleCrossfadeMessage(player, dur)
                            }
                            // Reset retry counter on successful playback
                            retryCount = 0
                            retryVideoId = null
                            // ADR-028 provenance: first READY of this instance
                            // publishes the honest initial quality (pin source +
                            // selected-track bitrate); later readies only update
                            // provenance in place so a RESOLVING/PREPARING phase
                            // published by the resolver/swap is never clobbered.
                            val readyBareId = currentMediaItem?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)
                            if (readyBareId != null) {
                                val published = ActivePlaybackQualityState.flow.value
                                if (
                                    published == null ||
                                    published.mediaId != readyBareId ||
                                    published.playbackEpoch != activePlaybackEpoch
                                ) {
                                    publishIdleForCurrent(bitrateBps = verifiedBitrateOf(player))
                                } else {
                                    ActivePlaybackQualityState.updateProvenance(
                                        readyBareId,
                                        pinnedAudioSource(),
                                        verifiedBitrateOf(player),
                                    )
                                }
                            }
                            // ADR-027 level trigger: a pending Saavn swap held
                            // while buffering executes the moment we are ready.
                            evaluatePendingSwap("state_ready")
                        }

                        Player.STATE_BUFFERING -> {
                            // Playback is stalled waiting for data — report buffering
                        }
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player != currentPlayer) {
                        Logger.d(TAG, "Ignoring onPlaybackStateChanged from non-current player")
                        return
                    }
                    Logger.i(
                        TAG,
                        "Switch#606 isPlaying=$isPlaying state=${player.playbackState} " +
                            "pos=${player.currentPosition} session=${player.audioSessionId}",
                    )
                    if (isPlaying) {
                        if (internalState != InternalState.PLAYING) {
                            transitionToState(InternalState.PLAYING)
                            notifyEqualizerIntent(true)
                        }
                    } else {
                        if (internalState == InternalState.PLAYING) {
                            if (!player.playWhenReady) {
                                transitionToState(InternalState.PAUSED)
                                notifyEqualizerIntent(false)
                            }
                        }
                    }
                }

                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (player != currentPlayer) return
                    Logger.i(
                        TAG,
                        "Switch#606 onAudioSessionIdChanged: session=$audioSessionId shared=$sharedAudioSessionId",
                    )
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (player != currentPlayer) {
                        if (isCrossfading && player === secondaryPlayer) {
                            Logger.w(TAG, "Secondary player errored during crossfade: ${error.errorCodeName}")
                            logAutoAdvanceSnapshot("CROSSFADE_FAIL", player)
                            activeSessionScopeOrNull()?.launch {
                                resetCrossfadeStateInternal()
                                val cur = currentPlayer
                                if (cur != null && cur.playbackState != Player.STATE_ENDED) {
                                    setupPlayerListenerInternal(cur)
                                    forwardingPlayer.swapDelegate(cur)
                                } else if (hasNextMediaItem()) {
                                    seekToNext()
                                }
                            }
                        } else {
                            Logger.d(TAG, "Ignoring onPlayerError from non-current player")
                        }
                        return
                    }

                    // Watch-window revert (#575): an error on the just-promoted Saavn
                    // player restores the retained YouTube player instead of the
                    // generic retry below (which would reload under the Saavn pin).
                    if (
                        hotSwapOldPlayer != null &&
                        SystemClock.elapsedRealtime() < hotSwapWatchUntilMs
                    ) {
                        Logger.w(TAG, "Saavn hot-swapped player errored inside watch window: ${error.errorCodeName}")
                        activeSessionScopeOrNull()?.launch { revertSaavnHotSwap(player) }
                        return
                    }

                    // Retry for source errors (expired/invalid stream URL)
                    // ERROR_CODE_PARSING_CONTAINER_MALFORMED (3001) = server returned non-media response (e.g. HTML error page)
                    // ERROR_CODE_IO_BAD_HTTP_STATUS (2004) = HTTP 403/410 from expired URL
                    // ERROR_CODE_IO_NETWORK_CONNECTION_FAILED (2001) = connection refused
                    // ERROR_CODE_IO_FILE_NOT_FOUND (2005) = the resolver served a cache hit as a bare
                    //   media id and the cached spans were evicted (or cleared) mid-read, so
                    //   DefaultDataSource fell through to FileDataSource on a scheme-less URI. Media3
                    //   lists FileNotFoundException as non-retriable, so this layer is the only chance
                    //   to recover; reloading re-runs the resolver, which now sees an incomplete cache
                    //   and resolves a real URL.
                    val isRetryableSourceError = error.isRetryableSourceError()

                    val currentVideoId = playlist.getOrNull(localCurrentMediaItemIndex)?.mediaId
                    // The progressive resolver found this track to be a live broadcast. Loading it
                    // again builds an HLS source instead — see LiveStreamDetectedException. Not a
                    // retry, and not counted as one: it is a different source, not the same one again.
                    if (error.isLiveStreamDetected() && currentVideoId != null) {
                        Logger.w(TAG, "$currentVideoId is a live stream; loading it again as HLS")
                        activeSessionScopeOrNull()?.launch {
                            precachedPlayers.remove(currentVideoId)?.player?.release()
                            loadAndPlayTrackInternal(localCurrentMediaItemIndex, 0L, shouldPlay = true)
                        }
                        return
                    }
                    val activeItem = playlist.getOrNull(localCurrentMediaItemIndex)
                    val activeResolvedVersion = activeItem?.withResolvedMediaVersion()?.mediaVersion
                    if (activeItem != null && activeResolvedVersion == MediaVersion.AUDIO_VIDEO && currentVideoId != null) {
                        val cleanId = MediaStreamKey.parse(currentVideoId).cleanId
                        if (!videoLegFallbackTracker.isUnreachable(cleanId)) {
                            val resumePos = player.currentPosition.takeIf { it >= 0L } ?: cachedPosition
                            val wasPlaying = internalPlayWhenReady
                            val audioKey = MediaStreamKey.forLeg(cleanId, StreamLeg.AUDIO)
                            Logger.w(TAG, "Video leg failed for $cleanId (${error.errorCodeName}); falling back to AUDIO_ONLY at ${resumePos}ms")
                            videoLegFallbackTracker.markUnreachable(cleanId)
                            val fallbackItem =
                                activeItem.copy(
                                    mediaId = audioKey.cleanId,
                                    uri = audioKey.streamUri,
                                    customCacheKey = audioKey.cacheKey,
                                    metadata = activeItem.metadata.copy(description = MERGING_DATA_TYPE.SONG),
                                    mediaVersion = MediaVersion.AUDIO_ONLY,
                                )
                            replaceCurrentMediaItem(fallbackItem, resumePos, wasPlaying)
                            return
                        }
                    }
                    val errDur = player.duration.takeIf { it > 0L } ?: cachedDuration
                    val errPos = player.currentPosition.takeIf { it >= 0L } ?: cachedPosition
                    if (autoAdvance.shouldTreatErrorAsEos(
                            durationMs = errDur,
                            positionMs = errPos,
                            playWhenReady = internalPlayWhenReady && player.playWhenReady,
                            hasNext = hasNextMediaItem(),
                            isRepeatOne = internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE,
                        )
                    ) {
                        Logger.w(TAG, "Near-EOS error (${error.errorCodeName}) at $errPos/$errDur — advancing")
                        handleSyntheticTrackEnd(player)
                        return
                    }
                    if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) {
                        // Without this the crash report is a bare FileDataSourceException with
                        // nothing tying it back to a cache decision made three layers up.
                        Logger.w(
                            TAG,
                            "Cache disappeared mid-read for $currentVideoId — the resolver had served it " +
                                "as a fully cached bare media id. Retrying to resolve a real URL.",
                        )
                    }
                    if (isRetryableSourceError && currentVideoId != null) {
                        // Reset retry count if this is a different track
                        if (retryVideoId != currentVideoId) {
                            retryVideoId = currentVideoId
                            retryCount = 0
                        }
                        if (retryCount < maxRetryCount) {
                            retryCount++
                            Logger.w(TAG, "Retryable source error (attempt $retryCount/$maxRetryCount) for $currentVideoId: ${error.errorCodeName}")
                            // Snapshot the current position so the retry resumes where playback
                            // failed instead of restarting the track from the beginning.
                            val resumePositionMs = cachedPosition.coerceAtLeast(0L)
                            activeSessionScopeOrNull()?.launch {
                                try {
                                    // Invalidate cached format so ResolvingDataSource fetches a fresh URL
                                    streamRepository.invalidateFormat(currentVideoId)
                                    streamRepository.invalidateFormat("${com.maxrave.common.MERGING_DATA_TYPE.VIDEO}$currentVideoId")
                                    // Evict from precache (it may hold a stale player)
                                    precachedPlayers.remove(currentVideoId)?.player?.release()
                                    // Reload the track at the saved position
                                    loadAndPlayTrackInternal(localCurrentMediaItemIndex, resumePositionMs, shouldPlay = true)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    Logger.e(TAG, "Retry failed: ${e.message}", e)
                                    propagatePlayerError(error)
                                }
                            }
                            return
                        }
                        Logger.e(TAG, "Max retries ($maxRetryCount) exhausted for $currentVideoId")
                    }

                    propagatePlayerError(error)
                }

                override fun onIsLoadingChanged(isLoading: Boolean) {
                    // ExoPlayer reports isLoading=true during normal background buffer refill,
                    // not just when playback is stalled. Only propagate loading=true when
                    // playback is actually stalled (STATE_BUFFERING) AND the player intends
                    // to play. Ignore buffering events while paused to avoid showing
                    // a loading spinner when the user has explicitly paused.
                    val isPlaybackStalled = isLoading && player.playbackState == Player.STATE_BUFFERING && player.playWhenReady
                    val isCurrentPlayer = player == currentPlayer
                    Logger.d(TAG, "onIsLoadingChanged: isLoading=$isLoading, isPlaybackStalled=$isPlaybackStalled, isCurrentPlayer=$isCurrentPlayer")
                    if (cachedIsLoading != isPlaybackStalled && isCurrentPlayer) {
                        cachedIsLoading = isPlaybackStalled
                        // A stall stops the audio but not the PLAYING state; the orbit must stop
                        // with the audio, or the next player joins ahead of what was heard.
                        eightDOrbit.setPlaying(internalState == InternalState.PLAYING && !isPlaybackStalled)
                        listeners.forEach { it.onIsLoadingChanged(isPlaybackStalled) }
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    if (player != currentPlayer) {
                        Logger.d(TAG, "Ignoring onPlaybackStateChanged from non-current player")
                        return
                    }
                    val genericTracks = tracks.toGenericTracks()
                    listeners.forEach { it.onTracksChanged(genericTracks) }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (player != currentPlayer) return
                    // Fires for both in-app seeks and MediaSession/notification seeks — both land on the
                    // raw ExoPlayer. seekTo() does no manual notification, so this is the single source.
                    if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                        Logger.i(
                            TAG,
                            "Switch#606 seekDiscontinuity: reason=$reason " +
                                "${oldPosition.positionMs}->${newPosition.positionMs}ms session=${player.audioSessionId}",
                        )
                        autoAdvance.resetStallWatchdog()
                        val dur = player.duration
                        if (dur > 0) scheduleCrossfadeMessage(player, dur)
                        listeners.forEach { it.onSeeked(newPosition.positionMs) }
                        // ADR-029 review: MediaSession/raw-delegate seeks bypass
                        // the adapter seekTo() cancel+debounce — cover them here
                        // (idempotent for adapter-path seeks, which also fire this).
                        cancelSaavnHotSwap()
                        scheduleEvaluatePendingSwap(SAAVN_SEEK_EVAL_DEBOUNCE_MS, "raw_seek_settled")
                    }
                }

                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    if (player != currentPlayer) {
                        Logger.d(TAG, "Ignoring onPlaybackStateChanged from non-current player")
                        return
                    }
                    val shouldBePlaying =
                        !(player.playbackState == Player.STATE_ENDED || !player.playWhenReady)
                    if (events.containsAny(
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED,
                            Player.EVENT_POSITION_DISCONTINUITY,
                        )
                    ) {
                        if (shouldBePlaying) {
                            listeners.forEach { it.shouldOpenOrCloseEqualizerIntent(true) }
                        } else {
                            listeners.forEach { it.shouldOpenOrCloseEqualizerIntent(false) }
                        }
                    }
                }
            }

        player.addListener(listener)
        activePlayerListener = listener
    }

    /**
     * Clean up active player listener from whichever player has it.
     * During crossfade the listener is on secondaryPlayer, not currentPlayer.
     */
    private fun cleanupPlayerListenerInternal() {
        activePlayerListener?.let { listener ->
            currentPlayer?.removeListener(listener)
            secondaryPlayer?.removeListener(listener)
            hotSwapPlayer?.removeListener(listener)
        }
        activePlayerListener = null
    }

    // ========== Internal: Player Cleanup ==========

    private fun cleanupPlayerInternal(player: ExoPlayer) {
        pipelineCollector.detach(player)
        try {
            player.stop()
            player.release()
        } catch (e: Exception) {
            Logger.w(TAG, "Error cleaning up player: ${e.message}")
        }
    }

    private fun cleanupCurrentPlayerInternal(resetStateToIdle: Boolean = true) {
        stopPositionUpdates()
        cleanupPlayerListenerInternal()
        cancelSaavnHotSwap()

        // Cancel any ongoing crossfade
        crossfadeJob?.cancel()
        crossfadeJob = null
        setCrossfading(false)

        currentPlayer?.let { cleanupPlayerInternal(it) }
        currentPlayer = null
        if (resetStateToIdle) {
            transitionToState(InternalState.IDLE)
        }
    }

    /**
     * Abort an in-progress crossfade by committing the INCOMING track (A+1) as the new
     * current player — the mid-fade counterpart of [finalizeCrossfade]. Invoked when the
     * user interacts during a crossfade (next/prev/pause). Direction: "crossfade means we
     * have moved to A+1", so we keep A+1 and drop A.
     *
     * Mirrors [finalizeCrossfade]'s player swap: release the outgoing player (A), promote
     * the secondary player (A+1) to current. The active listener and the ForwardingPlayer
     * delegate are intentionally NOT touched — both already point at A+1 (set in
     * [triggerCrossfadeTransition]); touching them would lose the listener / detach
     * MediaSession. [localCurrentMediaItemIndex] already equals A+1, so it is kept.
     *
     * Does NOT change [internalState], restart position updates, or seek — the caller
     * decides what to do next (pause in place, advance to A+2, go to previous, ...).
     */
    private fun commitIncomingAsCurrentInternal() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        stopPositionUpdates()

        // Release the outgoing player (A). Do NOT remove listeners — the active listener
        // is on the incoming player (A+1), which we are keeping (same as finalizeCrossfade).
        currentPlayer?.let { cleanupPlayerInternal(it) }

        // Promote incoming (A+1) to current.
        currentPlayer = secondaryPlayer
        currentPlayerFilter = secondaryPlayerFilter
        secondaryPlayer = null
        secondaryPlayerFilter = null
        pipelineCollector.promote(currentPlayer)

        // The incoming player was fading in: reduced volume + DJ filter on (and the
        // outgoing one carried any tempo/pitch match). Restore normal playback on A+1.
        currentPlayerFilter?.enabled = false
        gainMixer.resetForStop()
        currentPlayer?.playbackParameters = PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
        currentPlayer?.skipSilenceEnabled = internalSkipSilence

        setCrossfading(false)
        crossfadeFromIndex = -1
        lastTransitionMs = SystemClock.elapsedRealtime()

        // ADR-027: the committed incoming track is a new playback instance —
        // its precache-time pin epoch continues (no pin bump), a parked
        // precached win arms immediately.
        currentMediaItem?.mediaId?.let { incomingId ->
            onNewPlaybackInstance(incomingId, "crossfade_commit", bumpPinEpoch = false)
        }
    }

    // ========== Internal: Track End ==========

    /**
     * Crossfade is skipped when the NEXT track will play as a video (video content with
     * the watch-video setting on — the same condition MergingMediaSourceFactory uses to
     * build a merged audio+video source). The merged source resolves two stream URLs and
     * is error-prone to prepare mid-fade, and a video should start from its first frame
     * instead of fading in under the outgoing song — so the transition takes the normal
     * (non-crossfade) path.
     */
    private fun isNextTrackVideo(): Boolean = watchVideoEnabled && playlist.getOrNull(getNextMediaItemIndex())?.isVideo() == true

    /** Same skip rule for the CURRENT track: a video should play out to its last frame instead of fading out under the incoming song. */
    private fun isCurrentTrackVideo(): Boolean = watchVideoEnabled && currentMediaItem?.isVideo() == true

    /** A live broadcast never reaches an end to fade out of, and its "remaining time" is only how far behind the live edge it is. */
    private fun isCurrentTrackLive(): Boolean = currentMediaItem?.mediaId?.let(LiveStreamRegistry::isLive) == true

    /** Nor can a live broadcast fade in: its HLS source is not one a crossfade can prepare ahead of time. */
    private fun isNextTrackLive(): Boolean = playlist.getOrNull(getNextMediaItemIndex())?.mediaId?.let(LiveStreamRegistry::isLive) == true

    /**
     * Crossfade needs a track long enough that both sides of the blend are still worth hearing. At
     * the default 5s fade a 20s track would spend half its length fading in or out, and a longer
     * fade setting swallows it whole — so the bar scales with the fade rather than being fixed.
     *
     * Only the current track is measured: the next one has not been prepared yet, so its duration
     * is unknown until it becomes current.
     */
    private fun isCurrentTrackTooShortForCrossfade(): Boolean {
        val duration = currentPlayer?.duration ?: return false
        if (duration <= 0L) return false
        val fadeMs =
            if (crossfadeDurationMs == DataStoreManager.CROSSFADE_DURATION_AUTO) {
                // Auto resolves to 20–45s, nowhere near the 5s default — measuring against the
                // default would let a 30s track through and then swallow it whole.
                resolveAutoCrossfadeDurationMs(
                    currentMediaItem?.mediaId ?: "",
                    playlist.getOrNull(getNextMediaItemIndex())?.mediaId ?: "",
                )
            } else {
                crossfadeDurationMs
            }
        return duration < maxOf(MIN_CROSSFADE_TRACK_MS, fadeMs * 3L)
    }

    /**
     * True when both this track and the next came from the album loaded in the queue, and the user
     * asked for albums to play through uninterrupted.
     *
     * Requiring *both* sides is what keeps the edges intact: the last album track into the first
     * track endless queue appended still crossfades, because that one is not in the set.
     */
    private fun isWithinAlbum(): Boolean {
        if (!skipCrossfadeInAlbum) return false
        val ids = internalAlbumTrackIds
        if (ids.isEmpty()) return false
        val current = currentMediaItem?.mediaId ?: return false
        val next = playlist.getOrNull(getNextMediaItemIndex())?.mediaId ?: return false
        return current in ids && next in ids
    }

    /**
     * Handle track end - mirrors GstreamerPlayerAdapter.handleTrackEndInternal()
     */
    private fun handleTrackEndInternal() {
        // While casting, track transitions are driven by the receiver queue.
        if (isCastActive) return

        if (internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE) {
            resetCrossfadeStateInternal()
            // ADR-027: a repeat-one restart is a new playback instance of the
            // same song — fresh pin epoch instead of the ended play's pin.
            // Evaluation waits for the reload's STATE_READY trigger.
            currentMediaItem?.mediaId?.let {
                onNewPlaybackInstance(it, "repeat_one", bumpPinEpoch = true, evaluatePending = false)
            }
            seekTo(localCurrentMediaItemIndex, 0)
            return
        }

        // If a crossfade is ALREADY actively playing nextPlayer, complete the handoff cleanly.
        val sec = secondaryPlayer
        if (isCrossfading &&
            sec != null &&
            sec.playerError == null &&
            (sec.playbackState == Player.STATE_READY || sec.isPlaying)
        ) {
            commitIncomingAsCurrentInternal()
            transitionToState(InternalState.PLAYING)
            startPositionUpdates()
            return
        }

        // Fail-open convergence: at STATE_ENDED there are zero samples left to fade out, so never
        // start a new crossfade; reset any partial crossfade state and advance identically to Next.
        if (isCrossfading) {
            logAutoAdvanceSnapshot("CROSSFADE_FAIL")
        }
        resetCrossfadeStateInternal()
        if (hasNextMediaItem()) {
            seekToNext()
        } else {
            notifyEqualizerIntent(false)
        }
    }

    private fun checkAutoAdvanceOnAppend(previousSize: Int): Boolean {
        if (autoAdvance.shouldAdvanceOnAppend(
                isEnded = internalState == InternalState.ENDED,
                previousSize = previousSize,
                newSize = playlist.size,
                hasNext = hasNextMediaItem(),
            )
        ) {
            logAutoAdvanceSnapshot("APPEND")
            resetCrossfadeStateInternal()
            seekToNext()
            return true
        }
        return false
    }

    private fun handleSyntheticTrackEnd(player: ExoPlayer) {
        logAutoAdvanceSnapshot("EOS_STALL", player)
        cancelCrossfadeMessage()
        if (hasNextMediaItem() || internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE) {
            autoAdvance.clearLatch()
            forwardingPlayer.suppressPlaybackEnded = true
            transitionToState(InternalState.PREPARING)
        } else {
            autoAdvance.armLatchIfEligible(
                playWhenReady = internalPlayWhenReady && player.playWhenReady,
                hasNext = false,
                isRepeatOne = false,
            )
            transitionToState(InternalState.ENDED)
        }
        handleTrackEndInternal()
    }

    private fun resetCrossfadeStateInternal() {
        cancelCrossfadeMessage()
        crossfadeJob?.cancel()
        crossfadeJob = null
        currentPlayerFilter?.enabled = false
        secondaryPlayerFilter?.enabled = false
        secondaryPlayer?.let { sec ->
            if (sec !== currentPlayer) {
                cleanupPlayerInternal(sec)
            }
        }
        secondaryPlayer = null
        secondaryPlayerFilter = null
        setCrossfading(false)
        crossfadeFromIndex = -1
    }

    private fun cancelCrossfadeMessage() {
        runCatching { crossfadeMessage?.cancel() }
        crossfadeMessage = null
    }

    private fun scheduleCrossfadeMessage(
        player: ExoPlayer,
        durationMs: Long,
    ) {
        cancelCrossfadeMessage()
        if (!crossfadeEnabled || crossfadeSuppressed || isCastActive) return
        if (internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE || !hasNextMediaItem()) return
        if (crossfadeDurationMs == DataStoreManager.CROSSFADE_DURATION_AUTO) return
        if (durationMs <= crossfadeDurationMs + 2_000L) return
        if (isCurrentTrackVideo() || isNextTrackVideo() || isCurrentTrackLive() || isNextTrackLive()) return
        if (isCurrentTrackTooShortForCrossfade() || isWithinAlbum()) return

        val decision =
            CrossfadeTriggerPolicy.evaluate(
                CrossfadeTimelineSnapshot(
                    canonicalDurationMs = cachedDuration.takeIf { it > 0L } ?: durationMs,
                    playerDurationMs = durationMs,
                    positionMs = player.currentPosition,
                    hotSwapState = if (isHotSwapping) CrossfadeHotSwapState.PENDING_SWAP else CrossfadeHotSwapState.IDLE,
                    configuredCrossfadeMs = crossfadeDurationMs.toLong(),
                ),
            )
        val triggerPosMs =
            when (decision) {
                is CrossfadeTriggerDecision.Suspended -> return
                is CrossfadeTriggerDecision.Trigger -> return
                is CrossfadeTriggerDecision.Wait -> decision.triggerPositionMs
            }

        val nextIndex = getNextMediaItemIndex()
        crossfadeMessage =
            player
                .createMessage { _, _ ->
                    if (player == currentPlayer &&
                        crossfadeEnabled &&
                        !crossfadeSuppressed &&
                        !isCrossfading &&
                        !isHotSwapping &&
                        hasNextMediaItem() &&
                        internalRepeatMode != PlayerConstants.REPEAT_MODE_ONE
                    ) {
                        triggerCrossfadeTransition(nextIndex)
                    }
                }.setLooper(Looper.getMainLooper())
                .setPosition(triggerPosMs)
                .setDeleteAfterDelivery(true)
                .send()
    }

    private fun logAutoAdvanceSnapshot(
        event: String,
        player: ExoPlayer? = currentPlayer,
    ) {
        val snapshot =
            AutoAdvanceSnapshot(
                event = event,
                internalState = internalState.name,
                exoState = player?.playbackState ?: Player.STATE_IDLE,
                playWhenReady = internalPlayWhenReady,
                positionMs = player?.currentPosition ?: cachedPosition,
                durationMs = player?.duration?.takeIf { it > 0 } ?: cachedDuration,
                bufferedMs = player?.bufferedPosition ?: cachedBufferedPosition,
                currentIndex = localCurrentMediaItemIndex,
                playlistSize = playlist.size,
                isCrossfading = isCrossfading,
            )
        Logger.w(TAG, snapshot.format())
    }

    // ========== Internal: Crossfade ==========

    private suspend fun awaitPlayerReadyForCrossfade(
        player: ExoPlayer,
        timeoutMs: Long,
    ): Boolean {
        if (player.playerError != null) return false
        if (player.playbackState == Player.STATE_READY) return true
        val signal = CompletableDeferred<Boolean>()
        val listener =
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        signal.complete(true)
                    } else if (playbackState == Player.STATE_ENDED) {
                        signal.complete(false)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    signal.complete(false)
                }
            }
        player.addListener(listener)
        return try {
            withTimeoutOrNull(timeoutMs) { signal.await() } ?: false
        } finally {
            player.removeListener(listener)
        }
    }

    /**
     * Trigger crossfade to next track.
     * Mirrors GstreamerPlayerAdapter.triggerCrossfadeTransition()
     *
     * Key mechanism: [setupPlayerListenerInternal] moves the active listener
     * from the current player to the next player. The old player's STATE_ENDED
     * event is then ignored (no listener to fire).
     */
    private fun triggerCrossfadeTransition(nextIndex: Int) {
        if (nextIndex !in playlist.indices || isCrossfading || isCastActive || isHotSwapping) return

        // Pinned now, not inside the launch: the target is already chosen, and an append that runs
        // before the fade makes it current must not take its slot.
        if (internalShuffleModeEnabled) pinnedNextItems.add(playlist[nextIndex])

        activeSessionScopeOrNull()?.launch {
            try {
                setCrossfading(true)
                val nextMediaItem = playlist[nextIndex]
                val nextVideoId = nextMediaItem.mediaId

                Logger.d(TAG, "Starting crossfade to track $nextIndex")

                // The placed transition, if the outgoing track is at its window. The end-of-file
                // path and a fade begun after a seek past the window get the plain fade from 0.
                val isAutoMode = crossfadeDurationMs == DataStoreManager.CROSSFADE_DURATION_AUTO
                val plan =
                    if (isAutoMode) {
                        val outgoingVideoId = playlist.getOrNull(localCurrentMediaItemIndex)?.mediaId ?: ""
                        transitionPlan(outgoingVideoId, nextVideoId)?.startingAt(currentPlayer?.currentPosition ?: 0L)
                    } else {
                        null
                    }
                val incomingStartMs = plan?.incomingStartMs ?: 0L

                // Get or create secondary player
                val cachedPlayerEntry =
                    precachedPlayers.remove(nextVideoId)?.also { cached ->
                        cached.retryListener?.let { cached.player.removeListener(it) }
                    }
                val nextPlayer: ExoPlayer
                val nextFilter: CrossfadeFilterAudioProcessor?
                if (cachedPlayerEntry?.player != null) {
                    nextPlayer = cachedPlayerEntry.player
                    nextFilter = cachedPlayerEntry.filter
                    // A precached player sits at 0 with the intro buffered, so this seek stays inside it.
                    if (incomingStartMs > 0) nextPlayer.seekTo(incomingStartMs)
                } else {
                    val pwf =
                        createExoPlayerInstance(
                            nextMediaItem.mediaId,
                            ownsSession = false,
                            role = PlayerRole.HOT_SWAP_OR_CROSSFADE,
                        )
                    nextPlayer = pwf.player
                    nextFilter = pwf.filter
                    nextPlayer.setMediaItem(nextMediaItem.withResolvedMediaVersion().toMedia3MediaItem(), incomingStartMs)
                    nextPlayer.prepare()
                }

                // Circuit breaker: ensure nextPlayer actually reaches STATE_READY before swapping
                // listeners/MediaSession off currentPlayer, so a 403/timeout never wedges PREPARING.
                val readinessTimeoutMs =
                    if (isAutoMode) {
                        4_000L
                    } else {
                        crossfadeDurationMs.toLong().coerceIn(1_000L, 4_000L)
                    }
                val nextReady = awaitPlayerReadyForCrossfade(nextPlayer, readinessTimeoutMs)
                if (!nextReady || !isCrossfading || isCastActive) {
                    logAutoAdvanceSnapshot("CROSSFADE_FAIL")
                    cleanupPlayerInternal(nextPlayer)
                    resetCrossfadeStateInternal()
                    if (currentPlayer?.playbackState == Player.STATE_ENDED && hasNextMediaItem()) {
                        seekToNext()
                    }
                    return@launch
                }

                // Setup secondary player — acquire session ownership and becoming-noisy before play().
                if (sharedAudioSessionId > 0 && nextPlayer.audioSessionId != sharedAudioSessionId) {
                    nextPlayer.audioSessionId = sharedAudioSessionId
                }
                nextPlayer.setHandleAudioBecomingNoisy(true)
                secondaryPlayer = nextPlayer
                secondaryPlayerFilter = nextFilter
                // *** KEY: Move our custom listener from current to next player ***
                setupPlayerListenerInternal(nextPlayer)
                // Playback parameters applied below after AutoMix ratios are calculated
                nextPlayer.skipSilenceEnabled = internalSkipSilence
                gainMixer.setTransition(PlayerSlot.SECONDARY, 0f)

                // === CRITICAL ORDER for MediaSession notification ===
                // 1. Swap ForwardingPlayer BEFORE play()
                //    This moves MediaSession's Player.Listener to nextPlayer.
                //    If we play() first, MediaSession misses onIsPlayingChanged and
                //    onMediaItemTransition events (they fire before its listener is attached).
                forwardingPlayer.swapDelegate(nextPlayer)

                // 2. Now play - MediaSession's listener is attached and receives state change events
                requestAudioFocusInternal()
                nextPlayer.play()

                forwardingPlayer.suppressPlaybackEnded = false

                // 3. Force MediaSession to update notification metadata
                //    Even though play() triggers onIsPlayingChanged (which causes MediaSession
                //    to re-query player state), the onMediaItemTransition event was missed
                //    (MediaItem was set during precache, before the swap).
                //    This explicitly notifies MediaSession about the new track metadata.
                forwardingPlayer.notifyMediaItemChanged()

                // Capture current video ID BEFORE advancing localCurrentMediaItemIndex
                val currentVideoId = playlist.getOrNull(localCurrentMediaItemIndex)?.mediaId ?: ""

                // Lazily load AutoMix metadata from NewFormatEntity if not in cache
                if (isAutoMode) {
                    loadAudioMetaIfNeeded(currentVideoId)
                    loadAudioMetaIfNeeded(nextVideoId)
                }
                val resolvedConfigDurationMs =
                    if (plan != null) {
                        plan.durationMs.toInt()
                    } else if (isAutoMode) {
                        resolveAutoCrossfadeDurationMs(currentVideoId, nextVideoId)
                    } else {
                        crossfadeDurationMs
                    }
                val bpmSpeedRatio = if (isAutoMode) calculateBpmSpeedRatio(currentVideoId, nextVideoId) else 1.0f
                val keyPitchRatio = if (isAutoMode) calculateKeyPitchRatio(currentVideoId, nextVideoId) else 1.0f

                // Incoming player plays at natural speed/pitch — only the outgoing
                // player is adjusted to match the incoming track during crossfade.
                nextPlayer.playbackParameters =
                    PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)

                // Update now playing IMMEDIATELY (store from-index for cancel scenarios)
                crossfadeFromIndex = localCurrentMediaItemIndex
                localCurrentMediaItemIndex = nextIndex
                unpinCurrent()

                // Notify our custom listeners IMMEDIATELY (UI updates to new track)
                listeners.forEach {
                    it.onMediaItemTransition(
                        nextMediaItem,
                        PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                    )
                }

                Logger.d(TAG, "Now playing updated to track $nextIndex during crossfade")

                // Calculate effective crossfade duration based on ACTUAL remaining time.
                // If the secondary player wasn't precached, URL resolution + buffering may
                // have consumed part of the crossfade window. Use the lesser of configured
                // duration and actual remaining time so the animation ends when the old track does.
                val actualTimeRemaining =
                    currentPlayer?.let { player ->
                        val dur = player.duration
                        val pos = player.currentPosition
                        // Divide by playback speed: at 2x speed, remaining wall-clock time is halved
                        val speed = internalPlaybackSpeed.coerceAtLeast(0.1f)
                        if (dur > 0 && pos >= 0) ((dur - pos) / speed).toLong() else resolvedConfigDurationMs.toLong()
                    } ?: resolvedConfigDurationMs.toLong()

                val effectiveCrossfadeDurationMs =
                    minOf(resolvedConfigDurationMs.toLong(), actualTimeRemaining)
                        .coerceAtLeast(1000L)
                        .toInt()

                Logger.d(
                    TAG,
                    "Crossfade duration: configured=${resolvedConfigDurationMs}ms (auto=$isAutoMode), " +
                        "placed=${plan ?: "no, from the start of the next track"}, " +
                        "bpmRatio=$bpmSpeedRatio, pitchRatio=$keyPitchRatio, " +
                        "actualRemaining=${actualTimeRemaining}ms, effective=${effectiveCrossfadeDurationMs}ms",
                )

                // Perform crossfade animation with effective duration and AutoMix parameters
                performCrossfade(nextIndex, nextPlayer, effectiveCrossfadeDurationMs, bpmSpeedRatio, keyPitchRatio)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e(TAG, "Crossfade error: ${e.message}", e)
                setCrossfading(false)
                // Fallback to normal transition
                seekTo(nextIndex, 0)
            }
        }
    }

    /**
     * S-curve (sigmoid) function for DJ filter crossfade timing.
     * Keeps both tracks near full spectrum at the start and end,
     * with a steep transition in the middle — like a real DJ mixer crossfader.
     *
     * k controls steepness: higher = sharper transition.
     * k=6 gives a gentle S-curve: ~8-92% of duration covers the sweep,
     * keeping a subtle onset/ending without harsh "slam" in the middle.
     */
    private fun sigmoid(
        t: Float,
        k: Float = DJ_FILTER_SIGMOID_K,
    ): Float = 1.0f / (1.0f + exp(-k * (t - 0.5f)))

    /**
     * Exponential interpolation between two values.
     * Frequency perception is logarithmic, so this produces a natural-sounding sweep.
     */
    private fun exponentialInterpolate(
        start: Float,
        end: Float,
        t: Float,
    ): Float {
        if (start <= 0f || end <= 0f) return end
        return exp(ln(start) + (ln(end) - ln(start)) * t).toFloat()
    }

    /**
     * Perform the actual crossfade animation.
     * Mirrors GstreamerPlayerAdapter.performCrossfade()
     *
     * @param effectiveDurationMs The actual crossfade duration to use. May be shorter than
     *   the configured [crossfadeDurationMs] if URL resolution / buffering consumed
     *   part of the crossfade window.
     * @param targetSpeedRatio BPM-based speed ratio for incoming track (1.0 = no adjustment).
     *   Ramps from this value to 1.0 during crossfade so the track plays at natural speed after.
     * @param targetPitchRatio Key-based pitch ratio for incoming track (1.0 = no adjustment).
     *   Ramps from this value to 1.0 during crossfade.
     */
    private suspend fun performCrossfade(
        nextIndex: Int,
        nextPlayer: ExoPlayer,
        effectiveDurationMs: Int,
        targetSpeedRatio: Float = 1.0f,
        targetPitchRatio: Float = 1.0f,
    ) {
        val steps = 50 // 50 steps for smooth transition
        val delayPerStep = (effectiveDurationMs / steps).coerceAtLeast(20) // min 20ms per step
        val useDjFilter = djCrossfadeEnabled
        val useAutoMixRamp = targetSpeedRatio != 1.0f || targetPitchRatio != 1.0f
        Logger.d(
            TAG,
            "Crossfade animation: ${effectiveDurationMs}ms, $steps steps, ${delayPerStep}ms/step, " +
                "dj=$useDjFilter, autoMix=$useAutoMixRamp (speed=$targetSpeedRatio, pitch=$targetPitchRatio)",
        )

        // Setup DJ filters before starting animation
        if (useDjFilter) {
            currentPlayerFilter?.let { filter ->
                filter.filterType = BiquadFilter.FilterType.LOW_PASS
                filter.cutoffFrequencyHz = LPF_START_HZ
                filter.enabled = true
            }
            secondaryPlayerFilter?.let { filter ->
                filter.filterType = BiquadFilter.FilterType.HIGH_PASS
                filter.cutoffFrequencyHz = HPF_START_HZ
                filter.enabled = true
            }
        }

        // Track last quantized speed/pitch to avoid redundant PlaybackParameters updates
        var lastOutgoingSpeed = -1f
        var lastOutgoingPitch = -1f

        // Front-loaded BPM/pitch ramp portion (fraction of crossfade duration).
        // Speed/pitch reach target within the first [BPM_RAMP_PORTION] of crossfade,
        // then HOLD for the remainder so both tracks share the same effective BPM
        // throughout the audible overlap.
        val bpmRampPortion = BPM_RAMP_PORTION

        val capturedEpoch = commandEpoch.get()
        crossfadeJob?.cancel()
        crossfadeJob =
            activeSessionScopeOrNull()?.launch {
                try {
                    for (step in 0..steps) {
                        if (!isActive || commandEpoch.get() != capturedEpoch) break

                        val progress = step.toFloat() / steps

                        // Equal-power crossfade (cos/sin curves) instead of linear.
                        // Human loudness perception is logarithmic — linear volume fade makes
                        // the outgoing track "die" perceptually around the midpoint while
                        // incoming hasn't filled in yet, leaving an audible gap.
                        // cos²(θ) + sin²(θ) = 1 → total acoustic power stays constant across
                        // the blend, so the listener perceives a smooth handoff with the
                        // outgoing remaining audible long enough for the DJ filter sweep
                        // to register.
                        val fadeAngle = (progress * PI / 2).toFloat()

                        // Compose equal-power transition ratios with master & duck channels atomically.
                        gainMixer.setTransitions(
                            primary = cos(fadeAngle),
                            secondary = sin(fadeAngle),
                        )

                        // DJ-style filter sweep (alongside volume)
                        // S-curve (sigmoid) on time axis: holds flat at start/end,
                        // transitions steeply in the middle — mimics a real DJ mixer
                        // crossfader where both tracks briefly overlap at full spectrum.
                        // Exponential interpolation on frequency axis preserves
                        // logarithmic hearing perception for a natural-sounding sweep.
                        if (useDjFilter) {
                            val filterProgress = sigmoid(progress)

                            // Outgoing: LPF sweeps 20kHz → 200Hz
                            currentPlayerFilter?.cutoffFrequencyHz =
                                exponentialInterpolate(LPF_START_HZ, LPF_END_HZ, filterProgress)

                            // Incoming: HPF sweeps 8kHz → 20Hz
                            secondaryPlayerFilter?.cutoffFrequencyHz =
                                exponentialInterpolate(HPF_START_HZ, HPF_END_HZ, filterProgress)
                        }

                        // AutoMix: only adjust the OUTGOING (previous) player to match
                        // the incoming track. The incoming player stays at natural speed/pitch.
                        //
                        // Front-loaded ramp: outgoing speed/pitch reach target within the
                        // first [bpmRampPortion] of crossfade, then HOLD at target for the
                        // remainder. This way the bulk of the audible blend plays at matched
                        // BPM (DJ-style beat alignment) instead of catching up only at the
                        // very end when outgoing volume is already 0.
                        //
                        // Quantize to SPEED_PITCH_STEP to avoid SonicAudioProcessor popping
                        // from too-frequent micro-adjustments.
                        if (useAutoMixRamp) {
                            val linearRamp =
                                if (bpmRampPortion <= 0f) {
                                    1f
                                } else {
                                    (progress / bpmRampPortion).coerceAtMost(1f)
                                }
                            // Smoothstep S-curve: slow→fast→slow (3t²−2t³)
                            val rampProgress = linearRamp * linearRamp * (3f - 2f * linearRamp)
                            val rawOutSpeed = lerp(1.0f, targetSpeedRatio, rampProgress)
                            val rawOutPitch = lerp(1.0f, targetPitchRatio, rampProgress)
                            val qOutSpeed = quantize(rawOutSpeed * internalPlaybackSpeed)
                            val qOutPitch = quantize(rawOutPitch * internalPlaybackPitch)

                            if (qOutSpeed != lastOutgoingSpeed || qOutPitch != lastOutgoingPitch) {
                                currentPlayer?.playbackParameters = PlaybackParameters(qOutSpeed, qOutPitch)
                                lastOutgoingSpeed = qOutSpeed
                                lastOutgoingPitch = qOutPitch
                            }
                        }

                        delay(delayPerStep.toLong())
                    }

                    // Transition complete
                    finalizeCrossfade(nextIndex, nextPlayer)
                } catch (e: CancellationException) {
                    Logger.d(TAG, "Crossfade cancelled")
                    // Cleanup DJ filters
                    currentPlayerFilter?.enabled = false
                    secondaryPlayerFilter?.enabled = false
                    // Restore outgoing player's speed/pitch to natural
                    currentPlayer?.playbackParameters =
                        PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
                    // Cleanup player
                    nextPlayer.release()
                    secondaryPlayer = null
                    secondaryPlayerFilter = null
                    setCrossfading(false)
                }
            }
    }

    // ========== AutoMix Public API ==========

    /**
     * Audio analysis metadata for a song, populated from Tidal search response.
     */
    data class SongAudioMeta(
        val bpm: Int?,
        val key: String?,
        val keyScale: String?, // "MAJOR" or "MINOR"
    )

    /**
     * Measures the given tracks in the background, one at a time, through the waveform reader's single
     * decode. Tidal's metadata is loaded first, so a plan is built from the tempo and key the fade will
     * use. A failed measurement is tried again after [STRUCTURE_RETRY_MS], at most
     * [STRUCTURE_MAX_ATTEMPTS] times a session; a job already running is left to finish.
     */
    private fun measureTrackStructures(vararg videoIds: String) {
        if (structureJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val wanted =
            videoIds.filter { id ->
                id.isNotBlank() &&
                    !trackStructures.containsKey(id) &&
                    !LiveStreamRegistry.isLive(id) &&
                    (structureRetryAt[id] ?: 0L) <= now &&
                    (structureAttempts[id] ?: 0) < STRUCTURE_MAX_ATTEMPTS
            }
        if (wanted.isEmpty()) return
        structureJob =
            activeSessionScopeOrNull()?.launch {
                for (id in wanted) {
                    loadAudioMetaIfNeeded(id)
                    structureAttempts[id] = (structureAttempts[id] ?: 0) + 1
                    structureRetryAt[id] = System.currentTimeMillis() + STRUCTURE_RETRY_MS
                    val structure =
                        try {
                            waveformReader.structure(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.w(TAG, "AutoMix: could not measure $id: ${e.message}")
                            null
                        } ?: continue
                    trackStructures[id] = structure
                }
            }
    }

    /** Where the fade from [currentVideoId] into [nextVideoId] sits, once both are measured. */
    private fun transitionPlan(
        currentVideoId: String,
        nextVideoId: String,
    ): TransitionPlan? {
        val outgoing = trackStructures[currentVideoId] ?: return null
        val incoming = trackStructures[nextVideoId] ?: return null
        val key = "$currentVideoId>$nextVideoId"
        transitionPlans[key]?.let { return it }
        if (key in pairsWithoutPlan) return null
        val plan =
            TransitionPlanner.plan(
                outgoing,
                incoming,
                resolveAutoCrossfadeDurationMs(currentVideoId, nextVideoId).toLong(),
                calculateBpmSpeedRatio(currentVideoId, nextVideoId),
            )
        if (plan != null) transitionPlans[key] = plan else pairsWithoutPlan.add(key)
        Logger.d(TAG, "AutoMix plan $key: ${plan ?: "no clear drop, plain fade at the end"}")
        return plan
    }

    /**
     * Update the audio analysis metadata cache for a song.
     * Called externally when Tidal 320kbps stream is fetched and BPM/key data is available.
     * Data is used by Auto crossfade mode for beat-quantized duration, BPM matching, and key matching.
     */
    fun updateSongAudioMeta(
        videoId: String,
        bpm: Int?,
        key: String?,
        keyScale: String?,
    ) {
        if (bpm != null || key != null) {
            audioMetaCache[videoId] = SongAudioMeta(bpm, key, keyScale)
            Logger.d(TAG, "AutoMix meta updated: videoId=$videoId, bpm=$bpm, key=$key $keyScale")
        }
    }

    // ========== AutoMix Internal Logic ==========

    /**
     * Lazily load audio analysis metadata from NewFormatEntity if not already in cache.
     * Called before AutoMix calculations to ensure metadata is available.
     */
    private suspend fun loadAudioMetaIfNeeded(videoId: String) {
        if (videoId.isBlank() || audioMetaCache.containsKey(videoId)) return
        try {
            val format = streamRepository.getNewFormat(videoId).firstOrNull()
            if (format == null) {
                Logger.d(TAG, "AutoMix meta: no NewFormatEntity found for videoId=$videoId")
                return
            }
            if (format.bpm != null || format.musicKey != null) {
                audioMetaCache[videoId] = SongAudioMeta(format.bpm, format.musicKey, format.keyScale)
                Logger.d(TAG, "AutoMix meta loaded: videoId=$videoId, bpm=${format.bpm}, key=${format.musicKey} ${format.keyScale}")
            } else {
                Logger.d(TAG, "AutoMix meta: format exists but no bpm/key data for videoId=$videoId")
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to load AutoMix meta for $videoId: ${e.message}")
        }
    }

    /**
     * Linear interpolation between two values.
     */
    private fun lerp(
        start: Float,
        end: Float,
        t: Float,
    ): Float = start + (end - start) * t

    /**
     * Quantize a speed/pitch value to the nearest [SPEED_PITCH_STEP] (2%).
     * Prevents SonicAudioProcessor from resetting on micro-adjustments that
     * cause audible popping/clicking artifacts.
     */
    private fun quantize(value: Float): Float = (Math.round(value / SPEED_PITCH_STEP) * SPEED_PITCH_STEP)

    /**
     * Get BPM-adaptive target duration for auto crossfade.
     * Linear interpolation: BPM 70 → 35s, BPM 170 → 12s.
     * Slower songs get longer crossfade (like Apple Music AutoMix ~30s average).
     */
    private fun getAutoTargetDurationMs(bpm: Int): Double {
        val clampedBpm = bpm.coerceIn(70, 170)
        // Linear interpolation: BPM 70 → 30s, BPM 170 → 7s
        return 30000.0 - (clampedBpm - 70) * 230.0
    }

    /**
     * Resolve the crossfade duration for Auto mode based on BPM, BPM gap, and key gap.
     *
     * Algorithm:
     * 1. Base duration from current BPM (slow → longer, fast → shorter)
     * 2. BPM gap factor: larger tempo difference → longer crossfade to smooth transition
     * 3. Key gap factor: larger Camelot distance → longer crossfade to mask harmonic clash
     * 4. Quantize to beat boundaries, clamp to safe range
     */
    private fun resolveAutoCrossfadeDurationMs(
        currentVideoId: String,
        nextVideoId: String,
    ): Int {
        val currentBpm = audioMetaCache[currentVideoId]?.bpm
        val nextBpm = audioMetaCache[nextVideoId]?.bpm
        if (currentBpm == null || nextBpm == null) return AUTO_FALLBACK_DURATION_MS
        if (currentBpm <= 0 || nextBpm <= 0) return AUTO_FALLBACK_DURATION_MS

        val beatMs = 60_000.0 / currentBpm
        val baseTargetMs = getAutoTargetDurationMs(currentBpm)

        val bpmGapFactor = calculateBpmGapDurationFactor(currentBpm, nextBpm)
        val keyGapFactor = calculateKeyGapDurationFactor(currentVideoId, nextVideoId)
        val adjustedTargetMs = baseTargetMs * bpmGapFactor * keyGapFactor

        val bestBeatCount =
            BEAT_COUNT_OPTIONS.minByOrNull { abs(it * beatMs - adjustedTargetMs) }
                ?: DEFAULT_BEAT_COUNT
        val duration = (bestBeatCount * beatMs).toInt()

        Logger.d(
            TAG,
            "AutoMix duration: bpm=$currentBpm→$nextBpm, base=${baseTargetMs.toInt()}ms, " +
                "bpmGap=${"%.2f".format(bpmGapFactor)}, keyGap=${"%.2f".format(keyGapFactor)}, " +
                "adjusted=${adjustedTargetMs.toInt()}ms, beats=$bestBeatCount, final=${duration}ms",
        )

        return duration.coerceIn(AUTO_MIN_DURATION_MS, AUTO_MAX_DURATION_MS)
    }

    /**
     * BPM gap → duration multiplier.
     * Normalizes halftime/doubletime (80 vs 160 → effectively same tempo).
     * Linear: 0% gap → 1.0x, 25% gap → 1.5x.
     */
    private fun calculateBpmGapDurationFactor(
        currentBpm: Int,
        nextBpm: Int,
    ): Double {
        if (currentBpm <= 0 || nextBpm <= 0) return 1.0
        var ratio = nextBpm.toDouble() / currentBpm.toDouble()
        while (ratio > 1.5) ratio /= 2.0
        while (ratio < 0.67) ratio *= 2.0
        val gapPercent = abs(1.0 - ratio)
        return 1.0 + gapPercent * BPM_GAP_DURATION_SCALE
    }

    /**
     * Key gap (Camelot distance) → duration multiplier.
     * Compatible keys (dist ≤ 1) need no extension; far keys need longer blend.
     */
    private fun calculateKeyGapDurationFactor(
        currentVideoId: String,
        nextVideoId: String,
    ): Double {
        val currentMeta = audioMetaCache[currentVideoId]
        val nextMeta = audioMetaCache[nextVideoId]
        val currentKey = currentMeta?.key ?: return UNKNOWN_GAP_DEFAULT_FACTOR
        val nextKey = nextMeta?.key ?: return UNKNOWN_GAP_DEFAULT_FACTOR

        // An unparseable key tells us nothing about compatibility — treat it like a missing
        // key instead of like a perfect match, otherwise it silently shortens the blend.
        val currentCamelot = keyToCamelot(currentKey, currentMeta.keyScale) ?: return UNKNOWN_GAP_DEFAULT_FACTOR
        val nextCamelot = keyToCamelot(nextKey, nextMeta.keyScale) ?: return UNKNOWN_GAP_DEFAULT_FACTOR

        val dist = camelotDistance(currentCamelot, nextCamelot)
        return when {
            dist <= 1 -> 1.0
            dist == 2 -> 1.1
            dist <= 4 -> 1.25
            else -> 1.4
        }
    }

    /**
     * Calculate the playback speed ratio to match the incoming track's BPM to the current track's BPM.
     * Returns a ratio to apply to the incoming track's speed (e.g., 1.05 = speed up 5%).
     * Handles halftime/doubletime harmonic BPM relationships (e.g., 70 BPM ≈ 140 BPM / 2).
     * Returns 1.0 if no BPM data or the ratio exceeds the safe adjustment range.
     */
    private fun calculateBpmSpeedRatio(
        currentVideoId: String,
        nextVideoId: String,
    ): Float {
        val currentMeta = audioMetaCache[currentVideoId]
        val nextMeta = audioMetaCache[nextVideoId]
        val currentBpm = currentMeta?.bpm
        val nextBpm = nextMeta?.bpm

        if (currentBpm == null || nextBpm == null) {
            Logger.d(
                TAG,
                "AutoMix BPM: missing data - current=$currentBpm (cached=${currentMeta != null}), " +
                    "next=$nextBpm (cached=${nextMeta != null})",
            )
            return 1.0f
        }
        if (currentBpm <= 0 || nextBpm <= 0) return 1.0f

        // Ratio is APPLIED to outgoing player so its effective BPM matches next track.
        //   outgoing_effective_BPM = currentBpm × ratio
        //   want outgoing_effective_BPM = nextBpm
        //   → ratio = nextBpm / currentBpm
        var ratio = nextBpm.toFloat() / currentBpm.toFloat()

        // Normalize halftime/doubletime relationships (e.g., 140/70 → 1.0, 70/140 → 1.0)
        while (ratio > 1.5f) ratio /= 2f
        while (ratio < 0.67f) ratio *= 2f

        Logger.d(TAG, "AutoMix BPM: current=$currentBpm, next=$nextBpm, ratio=${"%.4f".format(ratio)}")

        // Only apply if adjustment is within safe range (avoids unnatural artifacts)
        // Quantize to SPEED_PITCH_STEP to avoid SonicAudioProcessor artifacts
        return if (ratio in BPM_RATIO_MIN..BPM_RATIO_MAX) {
            quantize(ratio)
        } else {
            Logger.d(TAG, "AutoMix BPM: ratio ${"%.4f".format(ratio)} outside safe range [$BPM_RATIO_MIN..$BPM_RATIO_MAX], skipping")
            1.0f
        }
    }

    // ========== Camelot Wheel Key Matching ==========

    /**
     * Camelot Wheel position: number (1-12) + type (minor=A, major=B).
     * Standard DJ key compatibility system — adjacent codes are harmonically compatible.
     */
    private data class CamelotCode(
        val number: Int,
        val isMinor: Boolean,
    ) {
        override fun toString(): String = "$number${if (isMinor) "A" else "B"}"
    }

    /**
     * Map a musical key + scale to its Camelot Wheel code.
     *
     * Camelot Wheel (minor = A, major = B):
     *  1A=Abm  1B=B     |  7A=Dm   7B=F
     *  2A=Ebm  2B=F#    |  8A=Am   8B=C
     *  3A=Bbm  3B=Db    |  9A=Em   9B=G
     *  4A=Fm   4B=Ab    | 10A=Bm  10B=D
     *  5A=Cm   5B=Eb    | 11A=F#m 11B=A
     *  6A=Gm   6B=Bb    | 12A=C#m 12B=E
     */
    private fun keyToCamelot(
        key: String,
        keyScale: String?,
    ): CamelotCode? {
        val semitone = keyToSemitone(key)
        if (semitone < 0) return null

        val isMinor = keyScale?.uppercase()?.contains("MIN") == true

        // Camelot number lookup by chromatic semitone (C=0, C#=1, D=2, ... B=11)
        //                                   C  C# D  D# E  F  F# G  G# A  A# B
        val minorCamelotByPitch = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
        val majorCamelotByPitch = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)

        val number = if (isMinor) minorCamelotByPitch[semitone] else majorCamelotByPitch[semitone]
        return CamelotCode(number, isMinor)
    }

    /**
     * Calculate the Camelot distance between two keys.
     * Considers both the circular number distance (0-6) and type difference (A/B).
     *
     * Compatible transitions (distance <= 1):
     * - Same code (8A->8A): distance 0
     * - Adjacent number, same type (8A->7A, 8A->9A): distance 1
     * - Same number, different type / relative key (8A->8B): distance 1
     *
     * Near-compatible (distance 2, same type):
     * - +-2 same type (8A->10A): 2 semitones apart (whole tone) — safe to shift
     */
    private fun camelotDistance(
        a: CamelotCode,
        b: CamelotCode,
    ): Int {
        val numberDiff = abs(a.number - b.number)
        val circularDist = minOf(numberDiff, 12 - numberDiff)
        val typeDiff = if (a.isMinor != b.isMinor) 1 else 0
        return circularDist + typeDiff
    }

    /**
     * Calculate pitch ratio using Camelot Wheel for musically correct key matching.
     *
     * Tries ±1 then ±2 semitone shifts on the outgoing track and picks the
     * smallest shift that brings Camelot distance ≤ 1 (harmonically compatible).
     * ±1 semitone is nearly imperceptible during crossfade; ±2 is a whole tone.
     * If no small shift achieves compatibility, returns 1.0 (no shift).
     */
    private fun calculateKeyPitchRatio(
        currentVideoId: String,
        nextVideoId: String,
    ): Float {
        val currentMeta = audioMetaCache[currentVideoId]
        val nextMeta = audioMetaCache[nextVideoId]
        val currentKey = currentMeta?.key
        val nextKey = nextMeta?.key

        if (currentKey == null || nextKey == null) {
            Logger.d(
                TAG,
                "AutoMix Key: missing data - currentKey=$currentKey (cached=${currentMeta != null}), " +
                    "nextKey=$nextKey (cached=${nextMeta != null})",
            )
            return 1.0f
        }

        val currentCamelot = keyToCamelot(currentKey, currentMeta.keyScale)
        val nextCamelot = keyToCamelot(nextKey, nextMeta.keyScale)

        if (currentCamelot == null || nextCamelot == null) {
            Logger.d(
                TAG,
                "AutoMix Key: unknown key format - currentKey='$currentKey' ${currentMeta.keyScale}, " +
                    "nextKey='$nextKey' ${nextMeta.keyScale}",
            )
            return 1.0f
        }

        val dist = camelotDistance(currentCamelot, nextCamelot)

        Logger.d(
            TAG,
            "AutoMix Key: current=$currentKey ${currentMeta.keyScale} ($currentCamelot), " +
                "next=$nextKey ${nextMeta.keyScale} ($nextCamelot), camelotDist=$dist",
        )

        if (dist <= 1) {
            Logger.d(TAG, "AutoMix Key: compatible (dist=$dist), no shift")
            return 1.0f
        }

        val currentSemitone = keyToSemitone(currentKey)
        if (currentSemitone < 0) return 1.0f

        val isMinor = currentCamelot.isMinor
        //                                   C  C# D  D# E  F  F# G  G# A  A# B
        val minorCamelotByPitch = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
        val majorCamelotByPitch = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)

        for (shift in intArrayOf(-1, 1, -2, 2)) {
            val shiftedSemitone = (currentSemitone + shift + 12) % 12
            val shiftedNumber =
                if (isMinor) minorCamelotByPitch[shiftedSemitone] else majorCamelotByPitch[shiftedSemitone]
            val shiftedCamelot = CamelotCode(shiftedNumber, isMinor)
            if (camelotDistance(shiftedCamelot, nextCamelot) <= 1) {
                val pitchRatio = exp(ln(2.0) * shift.toDouble() / 12.0).toFloat()
                Logger.d(
                    TAG,
                    "AutoMix Key: shift $shift semitones ($currentCamelot→$shiftedCamelot), " +
                        "ratio=${"%.4f".format(pitchRatio)}",
                )
                return pitchRatio
            }
        }

        Logger.d(TAG, "AutoMix Key: dist=$dist, no safe shift within ±2 semitones")
        return 1.0f
    }

    /**
     * Map a musical key name to its chromatic semitone number (0-11).
     * C=0, C#/Db=1, D=2, ..., B=11. Returns -1 for unknown keys.
     *
     * Tidal spells accidentals out ("FSharp", "CSharp") instead of using symbols,
     * so the name is normalised before matching.
     */
    private fun keyToSemitone(key: String): Int {
        val normalized =
            key
                .trim()
                .replace("Sharp", "#", ignoreCase = true)
                .replace("Flat", "b", ignoreCase = true)
                .replaceFirstChar { it.uppercaseChar() }
        return when (normalized) {
            "C" -> 0
            "C#", "Db" -> 1
            "D" -> 2
            "D#", "Eb" -> 3
            "E" -> 4
            "F" -> 5
            "F#", "Gb" -> 6
            "G" -> 7
            "G#", "Ab" -> 8
            "A" -> 9
            "A#", "Bb" -> 10
            "B" -> 11
            else -> -1
        }
    }

    companion object {
        /** Floor for the shortest track worth crossfading, in ms. */
        private const val MIN_CROSSFADE_TRACK_MS = 20_000L

        // Saavn upgrade prefetch (#557 phase 3)
        private const val SAAVN_PREFETCH_DEBOUNCE_MS = 1_500L
        private const val SAAVN_LONG_TRACK_MS = 45L * 60_000
        private const val SAAVN_RETRIGGER_LEAD_MS = 60_000L

        // Saavn library scan (ADR-024): at most one metadata-only sweep per interval.
        private const val SAAVN_SCAN_DEBOUNCE_MS = 2_000L
        private const val SAAVN_SCAN_MIN_INTERVAL_MS = 5L * 60_000

        // DJ crossfade sigmoid steepness (higher = sharper S-curve transition)
        private const val DJ_FILTER_SIGMOID_K = 6f

        // DJ crossfade filter frequency bounds
        private const val LPF_START_HZ = 20000f // Low-pass starts wide open
        private const val LPF_END_HZ = 200f // Low-pass ends muffled (keeps bass thump like Pioneer DJM)
        private const val HPF_START_HZ = 2000f // High-pass starts lower — incoming track fills in faster
        private const val HPF_END_HZ = 20f // High-pass ends wide open

        // AutoMix constants
        private const val AUTO_FALLBACK_DURATION_MS = 30000 // Default when no BPM data
        private const val STRUCTURE_RETRY_MS = 30_000L
        private const val STRUCTURE_MAX_ATTEMPTS = 3
        private const val AUTO_MIN_DURATION_MS = 20000
        private const val AUTO_MAX_DURATION_MS = 45000
        private val BEAT_COUNT_OPTIONS = intArrayOf(8, 16, 24, 32, 40, 48, 64, 80, 96)
        private const val DEFAULT_BEAT_COUNT = 32
        private const val BPM_RATIO_MIN = 0.75f // Max 25% slower
        private const val BPM_RATIO_MAX = 1.25f // Max 25% faster

        // BPM gap → duration scale: 0% gap → 1.0x, 25% gap → 1.5x
        private const val BPM_GAP_DURATION_SCALE = 2.0

        // Default gap factor when BPM or key data is missing — assume moderate incompatibility
        private const val UNKNOWN_GAP_DEFAULT_FACTOR = 1.25

        // Quantization step for speed/pitch ramp (0.5% = 0.005)
        // Prevents SonicAudioProcessor from popping on micro-adjustments
        private const val SPEED_PITCH_STEP = 0.02f

        // Front-loaded BPM/pitch ramp portion (fraction of crossfade duration).
        // Outgoing tempo reaches target within the first [BPM_RAMP_PORTION] of the
        // crossfade (smoothstep S-curve) and then holds for the remainder.
        private const val BPM_RAMP_PORTION = 0.6f

        // JioSaavn hot-swap (#575): generous READY bound for a fresh AAC open on
        // weak networks (the 0020 silent-start premise); the outgoing player is
        // retained paused for this long after promotion so a revert is instant.
        private const val SAAVN_HOT_SWAP_READY_TIMEOUT_MS = 8_000L

        /** Execution TTL for a parked win (ADR-027): past it the URL is stale —
         * drop the ticket and refresh by-id instead of swapping on a dead URL. */
        private const val SAAVN_PENDING_SWAP_TTL_MS = 90_000L

        /** Bounded prepare retries per pending swap (ADR-027), pause/seek cancels excluded. */
        private const val SAAVN_PREPARE_MAX_ATTEMPTS = 2
        private const val SAAVN_PREPARE_RETRY_BACKOFF_MS = 3_000L
        private const val SAAVN_PREPARE_RETRY_MIN_REMAINING_MS = 20_000L

        /** Seek-triggered re-evaluation debounce (ADR-027): scrubbing must not
         * allocate/release secondary players per drag tick. */
        private const val SAAVN_SEEK_EVAL_DEBOUNCE_MS = 300L
        private const val SAAVN_HOT_SWAP_WATCH_MS = 10_000L
        private const val SAAVN_HOT_SWAP_MIN_REMAINING_MS = 10_000L
        private const val SAAVN_HOT_SWAP_TRANSITION_SETTLE_MS = 1_500L
        private const val SAAVN_HOT_SWAP_LEAD_MS = 4_000L
        private const val SAAVN_HOT_SWAP_RAMP_STEP_MS = 25L
        private const val SAAVN_HOT_SWAP_RAMP_STEPS = 5
    }

    /**
     * Finalize crossfade: swap players and cleanup.
     * Mirrors GstreamerPlayerAdapter.finalizeCrossfade()
     */
    private fun finalizeCrossfade(
        nextIndex: Int,
        nextPlayer: ExoPlayer,
    ) {
        Logger.d(TAG, "Crossfade complete, swapping players")

        // Cleanup old current player WITHOUT touching listeners
        // (listeners are already setup for nextPlayer via setupPlayerListenerInternal)
        stopPositionUpdates()

        // Cleanup the old current player manually
        currentPlayer?.let { oldPlayer ->
            try {
                oldPlayer.stop()
                oldPlayer.release()
            } catch (e: Exception) {
                Logger.w(TAG, "Error cleaning up old player: ${e.message}")
            }
        }

        // Disable and reset DJ filters on the new current player (no overhead during normal playback)
        secondaryPlayerFilter?.let { filter ->
            filter.enabled = false
        }
        // Old player's filter is released with the old player (GC'd)

        // Promote secondary to current
        currentPlayer = nextPlayer
        currentPlayerFilter = secondaryPlayerFilter
        secondaryPlayer = null
        secondaryPlayerFilter = null
        pipelineCollector.promote(currentPlayer)
        // localCurrentMediaItemIndex already updated in triggerCrossfadeTransition()

        // Audio focus is held at the adapter level (see Audio Focus section),
        // not per-player, so it survives this crossfade swap (#2155).

        // Ensure correct volume and playback parameters (preserves active ducking).
        gainMixer.resetForStop()
        currentPlayer?.playbackParameters = PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
        currentPlayer?.skipSilenceEnabled = internalSkipSilence

        // Reset state
        setCrossfading(false)
        crossfadeFromIndex = -1
        transitionToState(InternalState.PLAYING)

        // Ensure MediaSession notification has correct metadata after crossfade completes.
        // setAudioAttributes() above may cause a brief audio session reset, so re-notify
        // MediaSession to guarantee the notification shows the correct track info.
        forwardingPlayer.notifyMediaItemChanged()

        // Start position tracking
        startPositionUpdates()
        lastTransitionMs = SystemClock.elapsedRealtime()

        // ADR-027/029: normal crossfade completion starts the incoming
        // track's playback instance (epoch bump, precache pin epoch continues)
        // — a win that landed mid-fade (held CROSSFADING) executes now that
        // the incoming track is fully current, and its provenance publishes
        // even when no win is parked (the incoming READY already fired
        // mid-fade, before promotion).
        currentMediaItem?.mediaId?.let { incomingId ->
            onNewPlaybackInstance(incomingId, "crossfade_finalize", bumpPinEpoch = false)
        }

        // Trigger next precache
        triggerPrecachingInternal()
    }

    // ========== Internal: JioSaavn Hot-Swap (#575) ==========

    private suspend fun settleSaavnUpgradeEvent(
        videoId: String,
        result: SaavnUpgradeSettleResult,
    ) {
        try {
            streamRepository.settleSaavnUpgrade(videoId, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Saavn settle ack error: ${e.message}", e)
        }
    }

    /**
     * One detached win arrived (#575/ADR-027): park it as a level-triggered
     * [PendingHotSwap] and evaluate immediately. Nothing is dropped for being
     * early, paused, buffering or not-yet-current — the ticket stays armed
     * (≤90 s) and the next trigger (STATE_READY, play, crossfade commit,
     * retry backoff) executes it with zero extra network calls. Only a
     * terminal guard outcome or expiry settles the event.
     */
    private suspend fun handleSaavnUpgradeEvent(event: SaavnUpgradeEvent) {
        val bareId = event.videoId
        val currentBareId = currentMediaItem?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)
        // ADR-029 review: only queue tracks park tickets. Library-scan wins for
        // tracks outside the playlist previously occupied cap-2 slots and
        // could evict the playing track's ticket; their row still applies
        // whenever the track next plays.
        val inPlaylist = playlist.any { it.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO) == bareId }
        if (!inPlaylist && bareId != currentBareId) {
            Logger.d(TAG, "Saavn win for non-queued $bareId not parked (applies at next play)")
            settleSaavnUpgradeEvent(bareId, SaavnUpgradeSettleResult.ABORTED)
            return
        }
        val evicted =
            pendingSwaps.upsert(
                PendingHotSwap(
                    videoId = bareId,
                    url = event.url,
                    claimedBitrateBps = event.kbps?.times(1000),
                    resolvedAtElapsedMs = SystemClock.elapsedRealtime(),
                ),
                protectedVideoId = currentBareId,
            )
        // ADR-030 review #16: evicted tickets settle immediately, never linger.
        evicted.forEach { evictedId ->
            Logger.d(TAG, "Saavn pending swap evicted for $evictedId (cap ${PendingHotSwapStore.MAX_ENTRIES})")
            settleSaavnUpgradeEvent(evictedId, SaavnUpgradeSettleResult.ABORTED)
        }
        evaluatePendingSwap("win_arrived")
    }

    /**
     * Starts a new playback instance (ADR-027): bumps [activePlaybackEpoch],
     * optionally rolls the mediaId's pin epoch (fresh loads and precache
     * creation; crossfade commits continue the precache's epoch), cancels any
     * in-flight prepare from the old instance (its pending swap stays armed),
     * and evaluates a parked win for the incoming track.
     */
    private fun onNewPlaybackInstance(
        mediaId: String,
        reason: String,
        bumpPinEpoch: Boolean = true,
        evaluatePending: Boolean = true,
    ) {
        activePlaybackEpoch++
        loadedMediaId = mediaId
        // ADR-029 review: cancel BEFORE rolling the pin epoch — the cancelled
        // swap's pin-restore must land in the OLD epoch, or its finally
        // force-pins YouTube under the new one and blocks the new instance's
        // Saavn direct-serve.
        cancelSaavnHotSwap()
        // ADR-028: the new instance starts with no published quality; the
        // resolver's RESOLVING/direct-serve writes and the READY provenance
        // read fill it for this epoch.
        ActivePlaybackQualityState.setAdapterEpoch(activePlaybackEpoch)
        ActivePlaybackQualityState.clear()
        if (bumpPinEpoch) {
            sessionPins?.nextEpoch(mediaId)
        }
        Logger.i(
            "SaavnQuality",
            "epoch=$activePlaybackEpoch id=$mediaId phase=new_instance reason=$reason",
        )
        // Fresh-load callers pass false: currentMediaItem still names the old
        // track here; the load's STATE_READY trigger evaluates instead.
        if (evaluatePending) {
            // ADR-030 review #10: a precached/cold race already in flight for
            // the incoming track means RESOLVING, not IDLE — the badge would
            // otherwise never show the upgrade transient on autoplay-next.
            val bareId = mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
            if (bareId in streamRepository.racingVideoIds.value) {
                ActivePlaybackQualityState.publish(
                    ActivePlaybackQuality(
                        playbackEpoch = activePlaybackEpoch,
                        mediaId = bareId,
                        source = pinnedAudioSource(),
                        phase = QualityUpgradePhase.RESOLVING,
                        verifiedBitrateBps = verifiedBitrateOf(currentPlayer),
                    ),
                )
            } else {
                publishIdleForCurrent()
            }
            evaluatePendingSwap("track_commit:$reason")
        }
    }

    /**
     * Selected audio-track bitrate of [player] as the decoder reports it
     * (ADR-028/030): prefer the group's selected format, fall back to the
     * first format carrying a bitrate (single-track progressive files).
     */
    private fun verifiedBitrateOf(player: ExoPlayer?): Int? =
        runCatching {
            player?.currentTracks?.groups
                ?.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
                ?.let { group ->
                    (0 until group.length)
                        .firstOrNull { group.isTrackSelected(it) }
                        ?.let { group.getTrackFormat(it).bitrate.takeIf { b -> b > 0 } }
                        ?: (0 until group.length)
                            .firstNotNullOfOrNull { group.getTrackFormat(it).bitrate.takeIf { b -> b > 0 } }
                }
        }.getOrNull()

    /** Source implied by the current session pin (ADR-028 provenance reads). */
    private fun pinnedAudioSource(): ActiveAudioSource =
        when (sessionPins?.pinOf(currentMediaItem?.mediaId ?: "")) {
            SaavnSessionProvider.SAAVN -> ActiveAudioSource.SAAVN
            SaavnSessionProvider.YOUTUBE -> ActiveAudioSource.YOUTUBE
            null -> ActiveAudioSource.UNKNOWN
        }

    /** Publishes the honest settled state for the current track (ADR-028). */
    private fun publishIdleForCurrent(
        source: ActiveAudioSource = pinnedAudioSource(),
        bitrateBps: Int? = verifiedBitrateOf(currentPlayer),
    ) {
        val rawMediaId = currentMediaItem?.mediaId ?: return
        ActivePlaybackQualityState.publish(
            ActivePlaybackQuality(
                playbackEpoch = activePlaybackEpoch,
                mediaId = rawMediaId.removePrefix(MERGING_DATA_TYPE.VIDEO),
                source = source,
                phase = QualityUpgradePhase.IDLE,
                verifiedBitrateBps = bitrateBps,
            ),
        )
    }

    /**
     * Terminal badge publish for a lost detached race (ADR-029 review): the
     * settlement ended the racing flag without a win event, so RESOLVING
     * would otherwise spin for the whole track. A parked ticket means a win
     * is in flight instead — leave its PREPARING/terminal publishes alone.
     */
    private fun settleResolvingBadgeIfRaceLost(racing: Set<String>) {
        val published = ActivePlaybackQualityState.flow.value ?: return
        if (published.playbackEpoch != activePlaybackEpoch) return
        val bareId = currentMediaItem?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO) ?: return
        if (published.mediaId != bareId) return
        when {
            // ADR-030 review #10: race gained this track (cold/precache launch
            // the resolver-holder writes missed) — enter RESOLVING honestly.
            published.phase == QualityUpgradePhase.IDLE && bareId in racing ->
                ActivePlaybackQualityState.publish(
                    published.copy(phase = QualityUpgradePhase.RESOLVING),
                )
            published.phase == QualityUpgradePhase.RESOLVING && bareId !in racing -> {
                if (pendingSwaps.get(bareId) != null) return
                publishIdleForCurrent()
            }
        }
    }

    /** Speed-scaled remaining media time (the crossfade trigger divides the same way). */
    private fun currentRemainingMs(player: ExoPlayer?): Long {
        val durationMs = player?.duration?.takeIf { it > 0L } ?: cachedDuration
        val positionMs = player?.currentPosition?.takeIf { it >= 0L } ?: cachedPosition
        return if (durationMs > 0L) {
            ((durationMs - positionMs) / internalPlaybackSpeed.coerceAtLeast(0.1f)).toLong()
        } else {
            0L
        }
    }

    /** Schedules a delayed [evaluatePendingSwap] (retry backoff / seek debounce). */
    private fun scheduleEvaluatePendingSwap(
        delayMs: Long,
        trigger: String,
    ) {
        pendingSwapEvalJob?.cancel()
        pendingSwapEvalJob =
            activeSessionScopeOrNull()?.launch {
                delay(delayMs.coerceAtLeast(0L))
                evaluatePendingSwap(trigger)
            }
    }

    private fun logSwapHold(
        pending: PendingHotSwap,
        reason: TransientHoldReason,
        trigger: String,
    ) {
        val key = "${pending.videoId}:$reason:$activePlaybackEpoch"
        if (lastHoldLogKey != key) {
            lastHoldLogKey = key
            Logger.i(
                "SaavnQuality",
                "epoch=$activePlaybackEpoch id=${pending.videoId} phase=hold trigger=$trigger " +
                    "guard=HOLD:$reason claimedBps=${pending.claimedBitrateBps}",
            )
        }
    }

    /**
     * Level-triggered pending-swap evaluation (ADR-027): runs the guard for
     * the currently playing track's parked win and either starts the swap,
     * holds it armed with a logged reason, or drops it terminally (settle
     * ABORTED, no stamp — the inserted row still applies from the next play).
     * Called from the event collector, STATE_READY, play, crossfade commit,
     * seek settle and retry backoff; safe to call redundantly.
     */
    private fun evaluatePendingSwap(trigger: String) {
        // ADR-030 review #8: scrub seeks schedule a debounced evaluation;
        // a buffering→READY settle mid-drag must not bypass it and churn
        // secondary players per drag tick.
        if (trigger == "state_ready" && pendingSwapEvalJob?.isActive == true) return
        val rawMediaId = currentMediaItem?.mediaId ?: return
        val bareId = rawMediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        val pending = pendingSwaps.get(bareId) ?: return
        val nowMs = SystemClock.elapsedRealtime()
        // An in-flight swap for this ticket wins over expiry (ADR-029 review):
        // it was admitted inside the TTL and promotion is the outcome.
        if (isHotSwapping) {
            logSwapHold(pending, TransientHoldReason.SWAP_IN_PROGRESS, trigger)
            return
        }
        if (nowMs - pending.resolvedAtElapsedMs > SAAVN_PENDING_SWAP_TTL_MS) {
            pendingSwaps.remove(bareId)
            Logger.i(
                "SaavnQuality",
                "epoch=$activePlaybackEpoch id=$bareId phase=expired trigger=$trigger " +
                    "guard=ABORT:PENDING_EXPIRED ageMs=${nowMs - pending.resolvedAtElapsedMs}",
            )
            publishIdleForCurrent()
            activeSessionScopeOrNull()?.launch {
                settleSaavnUpgradeEvent(bareId, SaavnUpgradeSettleResult.ABORTED)
                refreshExpiredPendingById(pending)
            }
            return
        }
        if (nowMs < pending.nextEligibleRetryMs) {
            scheduleEvaluatePendingSwap(pending.nextEligibleRetryMs - nowMs, "retry_backoff")
            return
        }
        val player = currentPlayer
        // Mid-crossfade the timeline player is the incoming (secondary) one:
        // duration/remaining must be read from it, never the outgoing player
        // (ADR-029 review — the ticket belongs to the incoming track). No
        // cachedDuration fallback: it is global and still holds the outgoing
        // track's duration here.
        val evaluationPlayer = if (isCrossfading) secondaryPlayer ?: player else player
        val evaluationDurationMs = evaluationPlayer?.duration?.takeIf { it > 0L } ?: 0L
        val durationKnown = evaluationDurationMs > 0L
        val remainingMs =
            if (durationKnown) {
                val pos = evaluationPlayer?.currentPosition?.takeIf { it >= 0L } ?: 0L
                ((evaluationDurationMs - pos) / internalPlaybackSpeed.coerceAtLeast(0.1f)).toLong()
            } else {
                0L
            }
        // The download-bytes check is a suspending cache read and this
        // evaluator also runs synchronously from player listeners, so it is
        // deferred to the Ready branch only (see startPendingSwapWhenDownloadChecked):
        // every other outcome is decided here with hasDownloadBytes=false.
        val decision =
            SaavnHotSwapGuard.evaluate(
                isCurrentTrack = true,
                isCastActive = isCastActive,
                isCrossfading = isCrossfading,
                alreadySwapping = false,
                remainingMs = remainingMs,
                durationKnown = durationKnown,
                alreadySaavnPinned = sessionPins?.pinOf(rawMediaId) == SaavnSessionProvider.SAAVN,
                isLive = isCurrentTrackLive(),
                isVideo = isCurrentTrackVideo(),
                playWhenReady = internalPlayWhenReady,
                hasDownloadBytes = false,
                playerReady =
                    internalState.isInReadyState() &&
                        player?.playbackState == Player.STATE_READY,
                minRemainingMs = SAAVN_HOT_SWAP_MIN_REMAINING_MS,
            )
        when (decision) {
            SwapGuardDecision.Ready -> {
                val item = currentMediaItem
                if (item == null || player == null) {
                    logSwapHold(pending, TransientHoldReason.PLAYER_NOT_READY, trigger)
                    return
                }
                startPendingSwapWhenDownloadChecked(
                    pending,
                    rawMediaId,
                    bareId,
                    trigger,
                    item,
                    player,
                    capturedEpoch = activePlaybackEpoch,
                )
            }
            is SwapGuardDecision.HoldTransient -> {
                logSwapHold(pending, decision.reason, trigger)
                // Paused holds settle the badge out of the spinner (ADR-028):
                // the ticket stays armed, the phase honestly reads IDLE.
                if (decision.reason == TransientHoldReason.NOT_PLAYING) {
                    publishIdleForCurrent()
                }
            }
            is SwapGuardDecision.AbortTerminal -> {
                pendingSwaps.remove(bareId)
                Logger.i(
                    "SaavnQuality",
                    "epoch=$activePlaybackEpoch id=$bareId phase=aborted trigger=$trigger " +
                        "guard=ABORT:${decision.reason}",
                )
                publishIdleForCurrent(
                    source =
                        if (decision.reason == TerminalAbortReason.DOWNLOADED_TRACK) {
                            ActiveAudioSource.LOCAL_DOWNLOAD
                        } else {
                            pinnedAudioSource()
                        },
                )
                activeSessionScopeOrNull()?.launch {
                    settleSaavnUpgradeEvent(bareId, SaavnUpgradeSettleResult.ABORTED)
                }
            }
        }
    }

    /**
     * Ready-path download check (ADR-029 review): `getAllCacheKeys` is
     * suspending and evaluators run from player listeners, so the check runs
     * here — only when every other guard already passed. Re-validates that
     * the same ticket is still armed for the same track before starting; a
     * downloaded track aborts terminally from inside the coroutine.
     */
    private fun startPendingSwapWhenDownloadChecked(
        pending: PendingHotSwap,
        rawMediaId: String,
        bareId: String,
        trigger: String,
        item: GenericMediaItem,
        player: ExoPlayer,
        capturedEpoch: Long,
    ) {
        activeSessionScopeOrNull()?.launch {
            val hasDownloadBytes =
                runCatching {
                    val keys = cacheRepository.getAllCacheKeys(Config.DOWNLOAD_CACHE)
                    rawMediaId in keys || bareId in keys
                }.getOrDefault(false)
            // Identity revalidation (ADR-030 review #1): the ticket, track,
            // player and epoch captured at evaluate time must all still hold,
            // and playback must still be in the state the guard admitted.
            val ticketStillArmed =
                pendingSwaps.get(bareId)?.resolvedAtElapsedMs == pending.resolvedAtElapsedMs &&
                    currentMediaItem?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO) == bareId
            if (hasDownloadBytes) {
                if (!ticketStillArmed) return@launch
                pendingSwaps.remove(bareId)
                Logger.i(
                    "SaavnQuality",
                    "epoch=$activePlaybackEpoch id=$bareId phase=aborted trigger=$trigger " +
                        "guard=ABORT:DOWNLOADED_TRACK",
                )
                publishIdleForCurrent(source = ActiveAudioSource.LOCAL_DOWNLOAD)
                settleSaavnUpgradeEvent(bareId, SaavnUpgradeSettleResult.ABORTED)
                return@launch
            }
            val stillArmed =
                shouldStartSwapAfterDownloadCheck(
                    epochUnchanged = activePlaybackEpoch == capturedEpoch,
                    playerUnchanged = currentPlayer === player,
                    ticketStillArmed = ticketStillArmed,
                    playWhenReady = internalPlayWhenReady,
                    isCrossfading = isCrossfading,
                    isCastActive = isCastActive,
                    playerReady =
                        internalState.isInReadyState() &&
                            player.playbackState == Player.STATE_READY,
                    alreadySwapping = isHotSwapping,
                )
            if (!stillArmed) return@launch
            Logger.i(
                "SaavnQuality",
                "epoch=$activePlaybackEpoch id=$bareId phase=preparing trigger=$trigger " +
                    "guard=READY claimedBps=${pending.claimedBitrateBps}",
            )
            ActivePlaybackQualityState.publish(
                ActivePlaybackQuality(
                    playbackEpoch = activePlaybackEpoch,
                    mediaId = bareId,
                    source = pinnedAudioSource(),
                    phase = QualityUpgradePhase.PREPARING_SWAP,
                    verifiedBitrateBps = pending.claimedBitrateBps,
                ),
            )
            startPendingSwap(pending, rawMediaId, item, localCurrentMediaItemIndex, player)
        }
    }

    /**
     * A parked win outlived its 90 s execution TTL (ADR-027): drop it, then
     * re-resolve by the proven catalogue id — one details round-trip through
     * the stored WON resolution, never a fresh search. The new win parks a
     * fresh [PendingHotSwap] via the event collector.
     */
    private suspend fun refreshExpiredPendingById(pending: PendingHotSwap) {
        try {
            streamRepository.upgradeCachedFormat(
                dataStoreManager,
                pending.videoId,
                SaavnUpgradeBudgets.FULL_MS,
                isOnlineNow(context),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d(TAG, "Saavn pending-swap expiry refresh failed for ${pending.videoId}: ${e.message}")
        }
    }

    /** Terminal outcome of one [performSaavnHotSwap] run (ADR-027). */
    private enum class SwapOutcome {
        Promoted,
        PrepareFailed,
        KeptArmed,
    }

    /**
     * Runs one armed swap (ADR-027): promotion clears the pending slot and
     * settles SWAPPED; a prepare failure counts one attempt (bounded retry
     * or terminal transient stamp); a transport cancellation keeps the
     * ticket armed with no settle and no attempt counted.
     */
    private fun startPendingSwap(
        pending: PendingHotSwap,
        rawMediaId: String,
        item: GenericMediaItem,
        indexAtStart: Int,
        player: ExoPlayer,
    ) {
        if (isHotSwapping) return
        hotSwapPromoted = false
        hotSwapPinFlipped = false
        hotSwapJob =
            activeSessionScopeOrNull()?.launch {
                val outcome = performSaavnHotSwap(pending, rawMediaId, item, indexAtStart, player)
                when (outcome) {
                    // ADR-030 review #3: handle BEFORE the isActive gate —
                    // publishIdle is non-suspending and safe in a cancelled
                    // coroutine; a pause-cancelled prepare must not spin.
                    SwapOutcome.KeptArmed ->
                        if (!internalPlayWhenReady) publishIdleForCurrent()
                    SwapOutcome.Promoted -> {
                        pendingSwaps.remove(pending.videoId)
                        if (currentCoroutineContext().isActive) {
                            settleSaavnUpgradeEvent(pending.videoId, SaavnUpgradeSettleResult.SWAPPED)
                        }
                    }
                    SwapOutcome.PrepareFailed ->
                        if (currentCoroutineContext().isActive) {
                            handleSwapPrepareFailed(pending)
                        }
                }
                // ADR-030 review #6: a ticket held SWAP_IN_PROGRESS while this
                // swap ran re-evaluates now that the slot is free.
                if (currentCoroutineContext().isActive) {
                    evaluatePendingSwap("swap_finished")
                }
            }
    }

    private suspend fun handleSwapPrepareFailed(pending: PendingHotSwap) {
        val current = pendingSwaps.get(pending.videoId) ?: return
        val attempts = current.prepareAttempts + 1
        val remainingMs = currentRemainingMs(currentPlayer)
        Logger.i(
            "SaavnQuality",
            "epoch=$activePlaybackEpoch id=${pending.videoId} phase=prepare_failed " +
                "guard=attempt=$attempts remainingMs=$remainingMs",
        )
        if (attempts < SAAVN_PREPARE_MAX_ATTEMPTS && remainingMs >= SAAVN_PREPARE_RETRY_MIN_REMAINING_MS) {
            val evicted =
                pendingSwaps.upsert(
                    current.copy(
                        prepareAttempts = attempts,
                        nextEligibleRetryMs = SystemClock.elapsedRealtime() + SAAVN_PREPARE_RETRY_BACKOFF_MS,
                    ),
                    protectedVideoId = current.videoId,
                )
            evicted.forEach { settleSaavnUpgradeEvent(it, SaavnUpgradeSettleResult.ABORTED) }
            // Out of PREPARING_SWAP during the backoff window (ADR-029 review).
            publishIdleForCurrent()
            scheduleEvaluatePendingSwap(SAAVN_PREPARE_RETRY_BACKOFF_MS, "retry_backoff")
        } else {
            pendingSwaps.remove(pending.videoId)
            Logger.i(
                "SaavnQuality",
                "epoch=$activePlaybackEpoch id=${pending.videoId} phase=aborted " +
                    "guard=ABORT:MAX_PREPARE_RETRIES attempts=$attempts",
            )
            publishIdleForCurrent()
            // REVERTED stamps TRANSIENT_ERROR in the attempt store (15m TTL):
            // the promoted stream never existed, but the failure is transient
            // network/CDN weather, not a catalogue verdict.
            settleSaavnUpgradeEvent(pending.videoId, SaavnUpgradeSettleResult.REVERTED)
        }
    }

    /**
     * Zero-gap dual-player handoff (#575/ADR-027): pin flips to Saavn (the only
     * mid-track flip, at a player boundary), a secondary player prepares
     * muted ahead of the live position, then a ~125ms ramp and promotion
     * swap delegates atomically. The outgoing player stays retained paused
     * through the watch window; any abort before promotion restores the
     * YouTube pin synchronously in [cancelSaavnHotSwap] and here, and reports
     * [SwapOutcome] instead of settling — the caller owns the ack so a
     * transport cancel can keep the pending swap armed.
     */
    private suspend fun performSaavnHotSwap(
        pending: PendingHotSwap,
        rawMediaId: String,
        item: GenericMediaItem,
        indexAtStart: Int,
        oldPlayer: ExoPlayer,
    ): SwapOutcome {
        var newPlayerRef: ExoPlayer? = null
        var promoted = false
        var rampStarted = false
        var outcome: SwapOutcome = SwapOutcome.KeptArmed
        try {
            sessionPins?.forcePin(rawMediaId, SaavnSessionProvider.SAAVN)
            hotSwapPinFlipped = true
            val pwf =
                createExoPlayerInstance(
                    rawMediaId,
                    ownsSession = false,
                    role = PlayerRole.HOT_SWAP_OR_CROSSFADE,
                )
            val newPlayer = pwf.player
            newPlayerRef = newPlayer
            hotSwapPlayer = newPlayer
            hotSwapFilter = pwf.filter
            gainMixer.setTransition(PlayerSlot.SECONDARY, 0f)
            newPlayer.skipSilenceEnabled = internalSkipSilence
            newPlayer.playbackParameters = PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
            newPlayer.setMediaItem(item.withResolvedMediaVersion().toMedia3MediaItem())
            val startPos = oldPlayer.currentPosition.takeIf { it >= 0L } ?: cachedPosition
            val durationMs = oldPlayer.duration.takeIf { it > 0L } ?: cachedDuration
            val leadMs = (SAAVN_HOT_SWAP_LEAD_MS * internalPlaybackSpeed.coerceAtLeast(0.1f)).toLong()
            val targetPos =
                (startPos + leadMs)
                    .coerceAtMost((durationMs - 1_000L).coerceAtLeast(0L))
                    .coerceAtLeast(0L)
            newPlayer.seekTo(targetPos)
            newPlayer.prepare()
            // Muted play, crossfade-style: advances in parallel and buffers
            // ahead of the swap point instead of freezing at the seek target.
            newPlayer.play()
            val ready = awaitPlayerReadyForCrossfade(newPlayer, SAAVN_HOT_SWAP_READY_TIMEOUT_MS)
            if (ready) {
                // Verified bitrate from the secondary's selected audio track
                // (ADR-027): the decoder's truth at READY, falling back to the
                // claimed rendition bitrate — never a catalog-row guess.
                val verifiedBitrateBps =
                    verifiedBitrateOf(newPlayer) ?: pending.claimedBitrateBps
                lastHotSwapBitrateBps = verifiedBitrateBps
                Logger.i(
                    "SaavnQuality",
                    "epoch=$activePlaybackEpoch id=${pending.videoId} phase=prepared " +
                        "verifiedBps=$verifiedBitrateBps claimedBps=${pending.claimedBitrateBps}",
                )
            }
            // Post-transition settle grace (review #576): delay — never abort —
            // until >=1500ms after the last track transition, BitChord-style.
            // Prepare time already counts toward it; transport cancellation
            // during the wait aborts via the finally below.
            val settleWaitMs =
                SAAVN_HOT_SWAP_TRANSITION_SETTLE_MS -
                    (SystemClock.elapsedRealtime() - lastTransitionMs)
            if (settleWaitMs > 0L) delay(settleWaitMs)
            if (!ready) {
                throw SaavnHotSwapAbortedException(prepareFailed = true)
            }
            if (
                currentPlayer !== oldPlayer ||
                localCurrentMediaItemIndex != indexAtStart ||
                currentMediaItem?.mediaId != rawMediaId ||
                isCrossfading ||
                isCastActive
            ) {
                // Identity/transport moved on: keep the ticket armed for the
                // next instance/trigger instead of counting a prepare failure.
                throw SaavnHotSwapAbortedException(prepareFailed = false)
            }
            // Drift correction at the swap instant: parallel play can stall
            // independently, so re-seek onto the live position under the ramp.
            val livePos = oldPlayer.currentPosition
            if (livePos >= 0L && abs(newPlayer.currentPosition - livePos) > 250L) {
                newPlayer.seekTo(livePos)
                // The backward seek may land outside the back-buffer (review
                // #576): confirm READY at the corrected position before the
                // ramp, or abort instead of promoting into a rebuffer gap.
                val reReady =
                    awaitPlayerReadyForCrossfade(newPlayer, SAAVN_HOT_SWAP_READY_TIMEOUT_MS)
                if (!reReady) throw SaavnHotSwapAbortedException(prepareFailed = true)
            }
            val fromTransition = gainMixer.transition(PlayerSlot.PRIMARY)
            val rampEpoch = commandEpoch.get()
            rampStarted = true
            for (step in 1..SAAVN_HOT_SWAP_RAMP_STEPS) {
                currentCoroutineContext().ensureActive()
                if (commandEpoch.get() != rampEpoch) {
                    throw CancellationException("commandEpoch superseded during hot-swap ramp")
                }
                val fraction = step.toFloat() / SAAVN_HOT_SWAP_RAMP_STEPS.toFloat()
                gainMixer.setTransitions(
                    primary = fromTransition * (1f - fraction),
                    secondary = fraction,
                )
                delay(SAAVN_HOT_SWAP_RAMP_STEP_MS)
            }

            // Promotion (mirrors the load/finalize order). The outgoing player
            // is retained paused — never playing muted, so its next chunk can
            // never resolve under the flipped pin — for instant revert.
            gainMixer.setTransition(PlayerSlot.PRIMARY, 0f)
            oldPlayer.pause()
            hotSwapOldPlayer = oldPlayer
            hotSwapOldFilter = currentPlayerFilter
            // Arm the watch window before promotion: an error racing setup
            // must still land in revertSaavnHotSwap, not the generic retry.
            hotSwapWatchUntilMs = SystemClock.elapsedRealtime() + SAAVN_HOT_SWAP_WATCH_MS
            cleanupPlayerListenerInternal()
            if (sharedAudioSessionId > 0 && newPlayer.audioSessionId != sharedAudioSessionId) {
                newPlayer.audioSessionId = sharedAudioSessionId
            }
            newPlayer.setHandleAudioBecomingNoisy(true)
            currentPlayer = newPlayer
            promoted = true
            hotSwapPromoted = true
            hotSwapPinFlipped = false
            currentPlayerFilter = pwf.filter
            pipelineCollector.promote(newPlayer)
            setupPlayerListenerInternal(newPlayer)
            forwardingPlayer.swapDelegate(newPlayer)
            newPlayerRef = null
            hotSwapPlayer = null
            hotSwapFilter = null
            // Reset mixer AFTER clearing hotSwapPlayer so SECONDARY=0f never targets newPlayer.
            gainMixer.resetForStop()
            newPlayer.playbackParameters = PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
            newPlayer.skipSilenceEnabled = internalSkipSilence
            if (!internalPlayWhenReady) newPlayer.pause()
            lastTransitionMs = SystemClock.elapsedRealtime()

            // Session metadata + loudness rebind: the HOT_SWAP reason tells the
            // handler to recreate its LoudnessEnhancer on the new audio session
            // without track-change side effects (tracking/scrobble/recent).
            forwardingPlayer.notifyMediaItemChanged()
            listeners.forEach {
                it.onMediaItemTransition(item, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_HOT_SWAP)
            }
            outcome = SwapOutcome.Promoted
            // ADR-028 atomic frame: the badge flips to the upgraded source with
            // the verified bitrate on the same frame the delegate swaps.
            ActivePlaybackQualityState.publish(
                ActivePlaybackQuality(
                    playbackEpoch = activePlaybackEpoch,
                    mediaId = pending.videoId,
                    source = ActiveAudioSource.SAAVN,
                    phase = QualityUpgradePhase.LIVE_UPGRADED,
                    verifiedBitrateBps = lastHotSwapBitrateBps,
                ),
            )
            startSaavnHotSwapWatch(rawMediaId, indexAtStart)
        } catch (e: CancellationException) {
            // Transport cancellation (pause/seek/skip during prepare): the
            // pending swap stays armed for the next trigger (ADR-027) — no
            // settle, no attempt counted. Cleanup runs in finally below.
            outcome = SwapOutcome.KeptArmed
            Logger.d(TAG, "Saavn hot-swap cancelled for ${pending.videoId}; pending swap stays armed")
        } catch (e: SaavnHotSwapAbortedException) {
            outcome = if (promoted) SwapOutcome.Promoted else if (e.prepareFailed) SwapOutcome.PrepareFailed else SwapOutcome.KeptArmed
            Logger.w(TAG, "Saavn hot-swap aborted for ${pending.videoId}: ${e.message}")
        } catch (e: Exception) {
            outcome = if (promoted) SwapOutcome.Promoted else SwapOutcome.PrepareFailed
            Logger.w(TAG, "Saavn hot-swap aborted for ${pending.videoId}: ${e.message}")
        } finally {
            if (!promoted) {
                newPlayerRef?.let { cleanupPlayerInternal(it) }
                if (hotSwapPlayer === newPlayerRef) {
                    hotSwapPlayer = null
                    hotSwapFilter = null
                }
                // ADR-029/030 review: a ramp aborted mid-fade left the outgoing
                // player's volume at a partial fraction — restore it after
                // detaching hotSwapPlayer so SECONDARY=0f never targets a live player.
                if (rampStarted && currentPlayer === oldPlayer) {
                    runCatching { gainMixer.resetForStop() }
                }
                // Restore the served provider's pin before the next chunk can
                // resolve under the flipped one (#564 class) — only for a flip
                // this swap performed (review #576: tracks that started on
                // JioSaavn from 0:00 must never be re-pinned to YouTube here).
                if (hotSwapPinFlipped && currentPlayer === oldPlayer) {
                    sessionPins?.forcePin(rawMediaId, SaavnSessionProvider.YOUTUBE)
                    hotSwapPinFlipped = false
                }
            }
        }
        return outcome
    }

    /** Retain the outgoing player paused for the watch window, then release it. */
    private fun startSaavnHotSwapWatch(
        rawMediaId: String,
        indexAtStart: Int,
    ) {
        val old = hotSwapOldPlayer ?: return
        val swappedPlayer = currentPlayer ?: return
        hotSwapWatchUntilMs = SystemClock.elapsedRealtime() + SAAVN_HOT_SWAP_WATCH_MS
        hotSwapWatchJob?.cancel()
        hotSwapWatchJob =
            activeSessionScopeOrNull()?.launch {
                delay(SAAVN_HOT_SWAP_WATCH_MS)
                if (
                    hotSwapOldPlayer === old &&
                    currentPlayer === swappedPlayer &&
                    localCurrentMediaItemIndex == indexAtStart &&
                    currentMediaItem?.mediaId == rawMediaId
                ) {
                    releaseRetainedHotSwapOldPlayer()
                }
            }
    }

    private fun releaseRetainedHotSwapOldPlayer() {
        val old = hotSwapOldPlayer ?: return
        hotSwapOldPlayer = null
        hotSwapOldFilter = null
        hotSwapWatchJob = null
        hotSwapWatchUntilMs = 0L
        cleanupPlayerInternal(old)
    }

    /**
     * Watch-window error on the promoted Saavn player (#575): force the pin
     * back to YouTube, promote the retained player at the failed player's
     * position, and settle REVERTED (stamps TRANSIENT_ERROR in the attempt
     * store). Runs on the adapter scope; re-checked by identity on arrival.
     */
    private fun revertSaavnHotSwap(failedPlayer: ExoPlayer) {
        val old = hotSwapOldPlayer ?: return
        if (currentPlayer !== failedPlayer) return
        val rawMediaId = currentMediaItem?.mediaId ?: return
        val bareId = rawMediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        val failedPos = failedPlayer.currentPosition
        val oldPos = old.currentPosition
        val resumePos =
            when {
                failedPos >= 0L && (oldPos < 0L || failedPos > oldPos) -> failedPos
                oldPos >= 0L -> oldPos
                else -> cachedPosition
            }
        Logger.w(TAG, "Saavn hot-swap reverting to YouTube at $resumePos ms")
        hotSwapWatchJob?.cancel()
        hotSwapWatchJob = null
        hotSwapWatchUntilMs = 0L
        hotSwapOldPlayer = null
        val oldFilter = hotSwapOldFilter
        hotSwapOldFilter = null
        sessionPins?.forcePin(rawMediaId, SaavnSessionProvider.YOUTUBE)
        hotSwapPinFlipped = false
        cleanupPlayerListenerInternal()
        currentPlayer = old
        currentPlayerFilter = oldFilter
        pipelineCollector.promote(old)
        setupPlayerListenerInternal(old)
        forwardingPlayer.swapDelegate(old)
        cleanupPlayerInternal(failedPlayer)
        old.seekTo(resumePos)
        cachedPosition = resumePos
        gainMixer.resetForStop()
        old.playbackParameters = PlaybackParameters(internalPlaybackSpeed, internalPlaybackPitch)
        old.skipSilenceEnabled = internalSkipSilence
        if (internalPlayWhenReady) old.play()
        lastTransitionMs = SystemClock.elapsedRealtime()
        forwardingPlayer.notifyMediaItemChanged()
        currentMediaItem?.let { item ->
            listeners.forEach {
                it.onMediaItemTransition(item, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_HOT_SWAP)
            }
        }
        publishIdleForCurrent(source = ActiveAudioSource.YOUTUBE, bitrateBps = verifiedBitrateOf(old))
        activeSessionScopeOrNull()?.launch {
            settleSaavnUpgradeEvent(bareId, SaavnUpgradeSettleResult.REVERTED)
        }
    }

    /**
     * Abort any in-flight hot-swap from a transport entry point (#575). The
     * pin restore is synchronous on Main (the prepare coroutine's finally
     * re-asserts it idempotently): a seek landing right after this must never
     * resolve its chunk under the flipped Saavn pin on the old player. After
     * promotion this only releases the retained player and its watch job.
     */
    private fun cancelSaavnHotSwap() {
        hotSwapWatchJob?.cancel()
        hotSwapWatchJob = null
        hotSwapWatchUntilMs = 0L
        if (hotSwapPromoted) {
            releaseRetainedHotSwapOldPlayer()
            hotSwapPromoted = false
            return
        }
        // Only an unpromoted swap can have flipped the pin (review #576): a
        // track that started on JioSaavn from 0:00 carries a SAAVN pin with
        // hotSwapPinFlipped == false and must keep it across pause/seek.
        val rawMediaId = currentMediaItem?.mediaId
        if (
            hotSwapPinFlipped &&
            rawMediaId != null &&
            sessionPins?.pinOf(rawMediaId) == SaavnSessionProvider.SAAVN
        ) {
            sessionPins?.forcePin(rawMediaId, SaavnSessionProvider.YOUTUBE)
            hotSwapPinFlipped = false
        }
        hotSwapJob?.cancel()
    }

    // ========== Internal: Position Updates ==========

    /**
     * Start position updates (periodic background task).
     * Also handles crossfade detection when position approaches end.
     */
    private fun startPositionUpdates() {
        stopPositionUpdates()

        positionUpdateJob =
            activeSessionScopeOrNull()?.launch {
                while (isActive && currentPlayer != null) {
                    try {
                        currentPlayer?.let { player ->
                            if (internalState == InternalState.PLAYING ||
                                internalState == InternalState.READY ||
                                internalState == InternalState.PAUSED
                            ) {
                                // During crossfade, show the incoming track's timeline
                                val timelinePlayer = if (isCrossfading) secondaryPlayer ?: player else player
                                val pos = timelinePlayer.currentPosition
                                val dur = timelinePlayer.duration
                                val buf = timelinePlayer.bufferedPosition

                                if (pos >= 0) cachedPosition = pos
                                if (dur > 0) cachedDuration = dur
                                if (buf >= 0) cachedBufferedPosition = buf

                                if (!isCurrentTrackLive() &&
                                    autoAdvance.evaluateNearEosStall(
                                        durationMs = dur,
                                        positionMs = pos,
                                        bufferedMs = buf,
                                        playWhenReady = internalPlayWhenReady && player.playWhenReady,
                                        isReadyOrBuffering =
                                            player.playbackState == Player.STATE_READY ||
                                                player.playbackState == Player.STATE_BUFFERING,
                                    )
                                ) {
                                    handleSyntheticTrackEnd(player)
                                    break
                                }

                                // Check if should trigger crossfade.
                                // Add a preparation buffer (3s) so that if the next track
                                // is NOT precached, URL resolution + buffering time doesn't
                                // eat into the audible crossfade window.
                                if (crossfadeEnabled &&
                                    !crossfadeSuppressed &&
                                    internalRepeatMode != PlayerConstants.REPEAT_MODE_ONE &&
                                    !isCrossfading &&
                                    !isHotSwapping &&
                                    player.isPlaying &&
                                    dur > 0 &&
                                    pos > 0 &&
                                    !isCurrentTrackVideo() &&
                                    !isNextTrackVideo() &&
                                    !isCurrentTrackLive() &&
                                    !isNextTrackLive() &&
                                    !isCurrentTrackTooShortForCrossfade() &&
                                    !isWithinAlbum()
                                ) {
                                    // Account for playback speed: at higher speed, media time
                                    // is consumed faster, so wall-clock remaining is shorter
                                    val speed = internalPlaybackSpeed.coerceAtLeast(0.1f)
                                    val timeRemaining = ((dur - pos) / speed).toLong()
                                    val nextVideoId = playlist.getOrNull(getNextMediaItemIndex())?.mediaId
                                    val isPrecached = nextVideoId != null && precachedPlayers.containsKey(nextVideoId)
                                    // If next track is precached, trigger at exactly crossfadeDurationMs.
                                    // If NOT precached, trigger 3s earlier to allow preparation time.
                                    val preparationBufferMs = if (isPrecached) 0L else 3000L
                                    val isAutoMode = crossfadeDurationMs == DataStoreManager.CROSSFADE_DURATION_AUTO
                                    val currentVideoId = playlist.getOrNull(localCurrentMediaItemIndex)?.mediaId ?: ""
                                    if (isAutoMode) measureTrackStructures(currentVideoId, nextVideoId ?: "")
                                    val plan = if (isAutoMode) transitionPlan(currentVideoId, nextVideoId ?: "") else null
                                    // In Auto mode, calculate beat-quantized duration for trigger threshold.
                                    val resolvedDurationMs =
                                        if (isAutoMode) {
                                            resolveAutoCrossfadeDurationMs(currentVideoId, nextVideoId ?: "")
                                        } else {
                                            crossfadeDurationMs
                                        }
                                    val triggerThreshold = resolvedDurationMs.toLong() + preparationBufferMs
                                    // A placed fade starts when the outgoing track reaches its window,
                                    // with no preparation lead: the incoming track must not start early,
                                    // or its drop misses the phrase end. Past the window (a seek) it falls
                                    // back to the end of the track.
                                    val reached =
                                        if (plan != null && pos < plan.outgoingEndMs) {
                                            pos >= plan.outgoingStartMs
                                        } else {
                                            timeRemaining in 1..triggerThreshold
                                        }
                                    if (reached) {
                                        if (hasNextMediaItem()) {
                                            val nextIndex = getNextMediaItemIndex()
                                            triggerCrossfadeTransition(nextIndex)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        // Ignore query errors - don't log to avoid spam
                    }

                    delay(50) // Update every 50ms
                }
            }
    }

    private fun stopPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
    }

    // ========== Internal: Precaching ==========

    /**
     * Trigger precaching - mirrors GstreamerPlayerAdapter.triggerPrecachingInternal()
     *
     * Creates ExoPlayer instances for upcoming tracks. Each player gets a MediaItem
     * and calls prepare(), which triggers URL resolution and buffering via MediaSourceFactory.
     */
    /**
     * Saavn upgrade prefetch for the next track (#557 phase 3): debounced 1.5s after the
     * last precache trigger so rapid skip-tapping settles first, then the detached
     * single-flight race in `StreamRepository` settles the next track's format row
     * minutes before it plays — its first hit then resolves direct to Saavn at zero
     * added latency. Metadata/URL only: byte fetching stays with the CacheDataSource
     * and the precache players. A >45 min track outlives a prefetched row's 1h Saavn
     * URL life, so the prefetch re-arms once at remaining <60s.
     */
    private fun scheduleSaavnUpgradePrefetch() {
        saavnPrefetchJob?.cancel()
        saavnPrefetchRetriggerJob?.cancel()
        saavnPrefetchJob =
            activeSessionScopeOrNull()?.launch {
                delay(SAAVN_PREFETCH_DEBOUNCE_MS)
                if (isCastActive || playlist.isEmpty()) return@launch
                val nextIndex = getNextMediaItemIndex()
                if (nextIndex == localCurrentMediaItemIndex) return@launch
                val nextVideoId =
                    playlist.getOrNull(nextIndex)?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)
                        ?: return@launch
                if (nextVideoId.isBlank()) return@launch
                streamRepository.prefetchNextUpgrade(dataStoreManager, nextVideoId, isOnlineNow(context))
                val durationMs = currentPlayer?.duration ?: C.TIME_UNSET
                if (durationMs != C.TIME_UNSET && durationMs > SAAVN_LONG_TRACK_MS) {
                    val remainingMs =
                        (durationMs - (currentPlayer?.currentPosition ?: 0L) - SAAVN_RETRIGGER_LEAD_MS)
                            .coerceAtLeast(0L)
                    saavnPrefetchRetriggerJob =
                        activeSessionScopeOrNull()?.launch {
                            delay(remainingMs)
                            streamRepository.prefetchNextUpgrade(dataStoreManager, nextVideoId, isOnlineNow(context))
                        }
                }
            }
    }

    /**
     * Library-wide Saavn convergence (ADR-024): enumerate the fully cached songs
     * and let the repository prove identities for the unresolved ones,
     * metadata only. Runs at most once per [SAAVN_SCAN_MIN_INTERVAL_MS] per
     * adapter (a process singleton), debounced off the precache trigger so
     * skip-tapping cannot fan it out; plays racing the sweep join the same
     * single-flight attempts.
     */
    private fun scheduleSaavnLibraryScan() {
        if (saavnScanJob?.isActive == true) return
        val nowMs = SystemClock.elapsedRealtime()
        if (lastSaavnScanMs >= 0 && nowMs - lastSaavnScanMs < SAAVN_SCAN_MIN_INTERVAL_MS) return
        saavnScanJob =
            activeSessionScopeOrNull()?.launch {
                delay(SAAVN_SCAN_DEBOUNCE_MS)
                if (isCastActive || playlist.isEmpty()) return@launch
                // Offline sweeps are not stamped: the next precache trigger retries
                // as soon as a network is back instead of waiting out the interval.
                val online = isOnlineNow(context)
                if (!online) return@launch
                val cachedIds =
                    runCatching { cacheRepository.getFullyCachedSongIds() }.getOrNull() ?: return@launch
                if (cachedIds.isEmpty()) return@launch
                streamRepository.scanCachedForSaavn(dataStoreManager, cachedIds, online)
                lastSaavnScanMs = SystemClock.elapsedRealtime()
            }
    }

    private fun triggerPrecachingInternal() {
        scheduleSaavnLibraryScan()
        scheduleSaavnUpgradePrefetch()
        if (!precacheEnabled || playlist.isEmpty() || isCastActive) return
        if (!internalPlayWhenReady) return

        cancelPrecaching()
        Logger.d(TAG, "Trigger precache")
        precacheJob =
            activeSessionScopeOrNull()?.launch {
                try {
                    // The tracks Next will actually play, in Next's own order: shuffle-aware, wrapping
                    // under Repeat All. Picking `index + i` in playlist order precached tracks a shuffled
                    // queue never reached, and nothing released them until the queue was edited (#2619).
                    // Read before the job first suspends, so an edit landing meanwhile cannot shift them.
                    val targets = mutableListOf<GenericMediaItem>()
                    var from = localCurrentMediaItemIndex
                    for (i in 1..maxPrecacheCount) {
                        val next = getNextMediaItemIndex(from)
                        if (next == from || next == localCurrentMediaItemIndex) break
                        playlist.getOrNull(next)?.let { targets += it }
                        from = next
                    }

                    // Release every precache Next no longer reaches: the shuffle picks it skipped, the
                    // tracks ahead of a Previous or a jump. The current track's entry stays: a trigger
                    // can run between the index moving and that track's load taking its entry.
                    val targetIds = targets.mapTo(HashSet()) { it.mediaId }
                    val currentId = currentMediaItem?.mediaId
                    precachedPlayers.entries.removeIf { (id, cached) ->
                        val stale = id !in targetIds && id != currentId
                        if (stale) cleanupPlayerInternal(cached.player)
                        stale
                    }

                    for (mediaItem in targets) {
                        if (!isActive) break

                        // Checked here, not when the targets were picked: one track can be both targets
                        // (a radio repeats songs), and a second insert would overwrite the first player
                        // without releasing it. A live broadcast is not precached: buffered ahead, it
                        // would start behind the live edge by however long it waited in the queue.
                        if (precachedPlayers.containsKey(mediaItem.mediaId) || LiveStreamRegistry.isLive(mediaItem.mediaId)) {
                            continue
                        }

                        try {
                            // New precache load = fresh session for this mediaId (#573
                            // review, ADR-027 pin epoch), unless it is the currently
                            // playing track itself. The epoch continues across the
                            // crossfade commit that promotes this precache.
                            if (mediaItem.mediaId != currentMediaItem?.mediaId) {
                                sessionPins?.nextEpoch(mediaItem.mediaId, isPrecache = true)
                            }
                            val pwf =
                                createExoPlayerInstance(
                                    mediaItem.mediaId,
                                    ownsSession = false,
                                    role = PlayerRole.PRECACHE,
                                )
                            pwf.player.setMediaItem(mediaItem.withResolvedMediaVersion().toMedia3MediaItem())
                            val retryListener = precacheRetryListener(mediaItem.mediaId, pwf.player)
                            pwf.player.addListener(retryListener)
                            pwf.player.prepare()
                            precachedPlayers[mediaItem.mediaId] =
                                PrecachedPlayer(pwf.player, mediaItem, pwf.filter, retryListener)
                            Logger.d(TAG, "Precached player for ${mediaItem.mediaId}")
                        } catch (e: Exception) {
                            Logger.e(TAG, "Precaching error for ${mediaItem.mediaId}: ${e.message}")
                        }

                        delay(100)
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        Logger.e(TAG, "Precaching error: ${e.message}")
                    }
                }
            }
    }

    private fun cancelPrecaching() {
        precacheJob?.cancel()
        precacheJob = null
    }

    /**
     * Retries a precached player the way the playing one is retried in [setupPlayerListenerInternal]:
     * drop the stored format so the resolver fetches a fresh URL, then prepare the same player again.
     * That listener only serves the playing player, so a precache that failed past Media3's own load
     * retries used to stay failed until its turn (#2239). After [maxRetryCount] tries it is left as it is.
     */
    private fun precacheRetryListener(
        videoId: String,
        player: ExoPlayer,
    ): Player.Listener =
        object : Player.Listener {
            private var attempts = 0

            override fun onPlayerError(error: PlaybackException) {
                if (!error.isRetryableSourceError() || attempts >= maxRetryCount) return
                if (precachedPlayers[videoId]?.player !== player) return
                attempts++
                Logger.w(TAG, "Precache source error (attempt $attempts/$maxRetryCount) for $videoId: ${error.errorCodeName}")
                activeSessionScopeOrNull()?.launch {
                    try {
                        streamRepository.invalidateFormat(videoId)
                        streamRepository.invalidateFormat("${MERGING_DATA_TYPE.VIDEO}$videoId")
                        // Promoted or released while the format was being dropped: nothing left to retry.
                        if (precachedPlayers[videoId]?.player === player) player.prepare()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Logger.e(TAG, "Precache retry failed for $videoId: ${e.message}")
                    }
                }
            }
        }

    /** Source errors a fresh stream URL can fix; the codes are explained in [setupPlayerListenerInternal]. */
    private fun PlaybackException.isRetryableSourceError(): Boolean =
        errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND

    private fun clearPrecacheExceptCurrentInternal() {
        Logger.d(TAG, "Clearing precache")
        precachedPlayers.entries.removeIf { (videoId, cached) ->
            if (videoId != currentMediaItem?.mediaId) {
                cleanupPlayerInternal(cached.player)
                true
            } else {
                false
            }
        }
    }

    private fun clearAllPrecacheInternal() {
        Logger.d(TAG, "Clearing all precache")
        precachedPlayers.values.forEach { cleanupPlayerInternal(it.player) }
        precachedPlayers.clear()
    }

    // ========== Internal: Notifications ==========

    private fun notifyEqualizerIntent(shouldOpen: Boolean) {
        listeners.forEach { it.shouldOpenOrCloseEqualizerIntent(shouldOpen) }
    }

    // ========== Internal: Shuffle Management ==========
    // Mirrors GstreamerPlayerAdapter shuffle management exactly

    private fun createShuffleOrder() {
        // A rebuilt order puts no track in any particular place, the pinned ones included.
        pinnedNextItems.clear()
        if (playlist.isEmpty()) {
            shuffleIndices.clear()
            shuffleOrder.clear()
            return
        }

        val indices = playlist.indices.toMutableList()

        val currentIndex = localCurrentMediaItemIndex
        if (currentIndex in indices) {
            indices.removeAt(currentIndex)
        }

        indices.shuffle()

        if (currentIndex in playlist.indices) {
            indices.add(0, currentIndex)
        }

        shuffleOrder.clear()
        shuffleOrder.addAll(indices)

        shuffleIndices.clear()
        shuffleIndices.addAll(List(playlist.size) { 0 })
        shuffleOrder.forEachIndexed { shuffledPos, originalIndex ->
            shuffleIndices[originalIndex] = shuffledPos
        }

        Logger.d(TAG, "Created shuffle order: $shuffleOrder")
    }

    private fun clearShuffleOrder() {
        shuffleIndices.clear()
        shuffleOrder.clear()
        pinnedNextItems.clear()
        Logger.d(TAG, "Cleared shuffle order")
    }

    private fun insertIntoShuffleOrder(
        insertedOriginalIndex: Int,
        afterShufflePos: Int,
    ) {
        if (playlist.isEmpty() || insertedOriginalIndex !in playlist.indices) {
            return
        }

        for (i in shuffleOrder.indices) {
            if (shuffleOrder[i] >= insertedOriginalIndex) {
                shuffleOrder[i]++
            }
        }

        val insertPos = (afterShufflePos + 1).coerceIn(0, shuffleOrder.size)
        shuffleOrder.add(insertPos, insertedOriginalIndex)

        shuffleIndices.clear()
        shuffleIndices.addAll(List(playlist.size) { 0 })
        shuffleOrder.forEachIndexed { shuffledPos, origIndex ->
            if (origIndex < shuffleIndices.size) {
                shuffleIndices[origIndex] = shuffledPos
            }
        }

        Logger.d(
            TAG,
            "Inserted index $insertedOriginalIndex into shuffle at position $insertPos (after shuffle pos $afterShufflePos)",
        )
    }

    /**
     * Gives the track just appended to [playlist] a random place after the current one, leaving
     * every other track where it was. Rebuilding the order here (createShuffleOrder) reshuffled the
     * whole queue on every Add to queue and on every track an endless queue appended, and put tracks
     * already played back in front of the listener.
     *
     * The slots right after the current track that hold [pinnedNextItems] are skipped: a Play next
     * track, and the track a crossfade has picked. The fade chooses its next index first and only
     * makes it current after loading it, so a track inserted ahead of it meanwhile would end up
     * behind Now Playing. Every other slot stays open, so a queue built by appends is still a fair
     * shuffle, its second track included.
     *
     * The full rebuild stays as the fallback for an order that no longer covers the playlist. Appends
     * can run on another thread than the one editing the order, and rebuilding is what used to repair
     * such an order on the next append.
     */
    private fun insertAppendedIntoShuffleOrder() {
        val appendedIndex = playlist.lastIndex
        if (!shuffleOrderCovers(appendedIndex)) {
            createShuffleOrder()
            return
        }
        val orderSize = shuffleOrder.size
        val currentShufflePos =
            (shuffleIndices.getOrNull(localCurrentMediaItemIndex) ?: -1).coerceIn(-1, orderSize - 1)
        var firstOpenPos = currentShufflePos + 1
        while (firstOpenPos < orderSize) {
            val item = shuffleOrder.getOrNull(firstOpenPos)?.let { playlist.getOrNull(it) } ?: break
            if (item !in pinnedNextItems) break
            firstOpenPos++
        }
        insertIntoShuffleOrder(appendedIndex, Random.nextInt(firstOpenPos, orderSize + 1) - 1)
    }

    /** Whether [shuffleOrder] is a permutation of the playlist indices `0 until size`. */
    private fun shuffleOrderCovers(size: Int): Boolean {
        if (shuffleOrder.size != size || shuffleIndices.size != size) return false
        val seen = BooleanArray(size)
        for (i in 0 until size) {
            val index = shuffleOrder.getOrNull(i) ?: return false
            if (index !in 0 until size || seen[index]) return false
            seen[index] = true
        }
        return true
    }

    /**
     * Releases the pin of the track that just became current. It has had its turn: still pinned, it
     * would hold every later append back once the queue wraps around to it again.
     */
    private fun unpinCurrent() {
        playlist.getOrNull(localCurrentMediaItemIndex)?.let { pinnedNextItems.remove(it) }
    }

    /**
     * Takes [removedOriginalIndex] — already removed from the playlist — out of the shuffled order,
     * renumbering the playlist indices after it, so every other track keeps its place in the order.
     */
    private fun removeFromShuffleOrder(removedOriginalIndex: Int) {
        shuffleOrder.remove(removedOriginalIndex)
        for (i in shuffleOrder.indices) {
            if (shuffleOrder[i] > removedOriginalIndex) {
                shuffleOrder[i]--
            }
        }
        rebuildShuffleIndices()
    }

    /** Re-derives the playlist index → shuffled position map from [shuffleOrder]. */
    private fun rebuildShuffleIndices() {
        shuffleIndices.clear()
        shuffleIndices.addAll(List(playlist.size) { 0 })
        shuffleOrder.forEachIndexed { shuffledPos, originalIndex ->
            if (originalIndex in shuffleIndices.indices) {
                shuffleIndices[originalIndex] = shuffledPos
            }
        }
    }

    private fun getShuffledMediaItemList(): List<GenericMediaItem> {
        if (!internalShuffleModeEnabled || shuffleOrder.isEmpty()) {
            return playlist.toList()
        }
        return shuffleOrder.mapNotNull { playlist.getOrNull(it) }
    }

    private fun notifyTimelineChanged(reason: String) {
        val list = getShuffledMediaItemList()
        listeners.forEach { it.onTimelineChanged(list, reason) }
    }
}
