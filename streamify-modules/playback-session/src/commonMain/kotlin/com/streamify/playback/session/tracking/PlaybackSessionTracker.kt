package com.streamify.playback.session.tracking

import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The externally visible effects a session-tracking decision produces. Pure callbacks so
 * commonTest can assert exactly which side effects fired; the S06 handler's bridge wires each
 * to its existing repository/DataStore/Discord call, preserving today's behaviour one-to-one.
 */
interface SessionSideEffects {
    /** A new logical play started: Last.fm now-playing / scrobble arming. */
    fun onScrobbleStart(mediaId: String)

    /**
     * A playthrough of [mediaId] just ended (a `LogicalTrackChanged` moved the session on):
     * listening-history persistence with the last sampled position/duration. `0`/`0` when no
     * progress was ever seen (an instant skip).
     */
    fun onPlaythroughEnded(mediaId: String, lastPositionMs: Long, lastDurationMs: Long)

    /**
     * A periodic progress sample for position persistence and scrobble threshold checks.
     * Called strictly on a monotonic cadence — see [PlaybackSessionTracker.CADENCE].
     */
    fun onProgressPersist(mediaId: String, positionMs: Long)

    /** Discord Rich Presence reset for the newly started logical play. */
    fun onDiscordRpcUpdate(mediaId: String)

    /** Sleep-timer countdown advanced by one cadence step; [remainingMs] is what is left. */
    fun onSleepTick(remainingMs: Long)
}

/**
 * Pure observer of [PlaybackDomainEvent] driving session tracking decisions.
 *
 * Subscribes to a `Flow<PlaybackDomainEvent>` (the Phase 0 contract,
 * `:streamify-playback-contract`) and decides **strictly** on `LogicalTrackChanged` and
 * `PlaybackProgress`:
 *
 * - `LogicalTrackChanged` → the previous playthrough's listening event, scrobble start, and
 *   a Discord RPC reset for the new play.
 * - `PlaybackProgress` → the 5 s monotonic persist cadence (history + position) and the
 *   sleep-timer countdown.
 * - `StreamQualityUpgraded` → **ignored by design**. A hot-swap promotion is the same logical
 *   play continuing on better audio, so no scrobble, history, RPC reset or sleep-timer
 *   restart may fire. This is what retires the `MEDIA_ITEM_TRANSITION_REASON_HOT_SWAP`
 *   special-casing in `MediaServiceHandlerImpl.onMediaItemTransition`.
 */
// Origin for the default monotonic clock. A single stored mark: `markNow().elapsedNow()` on a
// fresh mark per call is always ~0 and would never reach the persist cadence.
private val MONOTONIC_ORIGIN = TimeSource.Monotonic.markNow()

@OptIn(ExperimentalTime::class)
class PlaybackSessionTracker(
    private val effects: SessionSideEffects,
    /** Injection point so tests can drive time deterministically; monotonic by contract. */
    private val monotonicClock: () -> Long = { MONOTONIC_ORIGIN.elapsedNow().inWholeNanoseconds },
) {
    /** History/RPC persist cadence, matching the handler's 5 s position-persist deadline. */
    val persistCadence: Duration = CADENCE

    private var collectJob: Job? = null

    /** Current logical track of the session (mediaId + epoch), or null before the first track. */
    data class ActiveTrack(
        val mediaId: String,
        val epoch: EpochId,
    )

    @SessionVolatile
    private var active: ActiveTrack? = null

    /** Last position/duration sampled for the active track; feeds [SessionSideEffects.onPlaythroughEnded]. */
    private var lastPositionMs = 0L

    private var lastDurationMs = 0L

    /** Monotonic nanos of the last progress persist; guards the cadence. */
    private var lastPersistAt = 0L

    /** Remaining sleep countdown, in ms, when armed. */
    @SessionVolatile
    private var sleepRemainingMs: Long? = null

    /**
     * Subscribes to [events]. Only the two logical events drive tracking; the sealed-when arms
     * make any future contract event a compile error rather than silently untracked.
     */
    fun attach(
        scope: CoroutineScope,
        events: Flow<PlaybackDomainEvent>,
    ) {
        detach()
        collectJob =
            events
                .onEach { event ->
                    when (event) {
                        is PlaybackDomainEvent.LogicalTrackChanged -> onLogicalTrackChanged(event)
                        is PlaybackDomainEvent.PlaybackProgress -> onProgress(event)
                        is PlaybackDomainEvent.StreamQualityUpgraded -> Unit // see class doc
                    }
                }.launchIn(scope)
    }

    fun detach() {
        collectJob?.cancel()
        collectJob = null
    }

    /**
     * Arms a sleep-timer countdown from [durationMs]; each persist-cadence tick of playing
     * progress decrements it. Strictly progress-driven: no progress, no countdown (RFC-009 1C).
     */
    fun armSleepTimer(durationMs: Long) {
        require(durationMs > 0) { "sleep duration must be positive" }
        sleepRemainingMs = durationMs
    }

    fun cancelSleepTimer() {
        sleepRemainingMs = null
    }

    /**
     * Every logical change is a session boundary — repeat replays and recovery reverts
     * included, matching the handler: the ended playthrough gets its listening event, and the
     * new play gets scrobble + RPC. Downstream idempotence (the scrobbler's own same-id guard,
     * the RPC seq ordering) keeps same-id replays safe.
     */
    private fun onLogicalTrackChanged(event: PlaybackDomainEvent.LogicalTrackChanged) {
        val prev = active
        if (prev != null) {
            effects.onPlaythroughEnded(prev.mediaId, lastPositionMs, lastDurationMs)
        }
        active = ActiveTrack(event.mediaId, event.epoch)
        lastPositionMs = 0L
        lastDurationMs = 0L
        effects.onScrobbleStart(event.mediaId)
        effects.onDiscordRpcUpdate(event.mediaId)
    }

    private fun onProgress(event: PlaybackDomainEvent.PlaybackProgress) {
        lastPositionMs = event.positionMs
        lastDurationMs = event.durationMs
        val now = monotonicClock()
        if (now - lastPersistAt >= CADENCE.inWholeNanoseconds) {
            lastPersistAt = now
            val mediaId = active?.mediaId ?: event.mediaId
            effects.onProgressPersist(mediaId, event.positionMs)
            val remaining = sleepRemainingMs
            if (remaining != null && event.isPlaying) {
                val next = (remaining - CADENCE.inWholeMilliseconds).coerceAtLeast(0L)
                sleepRemainingMs = next
                effects.onSleepTick(next)
            }
        }
    }

    companion object {
        /** 5 s monotonic persist cadence (RFC-009 Phase 1C). */
        val CADENCE: Duration = 5.seconds
    }
}
