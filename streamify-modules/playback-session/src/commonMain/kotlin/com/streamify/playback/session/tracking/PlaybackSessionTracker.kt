package com.streamify.playback.session.tracking

import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.TrackChangeReason
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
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
class PlaybackSessionTracker(
    private val effects: SessionSideEffects,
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
        // No stale state survives a detach: a later attach starts from the next
        // logical boundary instead of crediting pre-detach samples to a new play.
        active = null
        lastPositionMs = 0L
        lastDurationMs = 0L
    }

    /**
     * Terminal flush: closes the active playthrough with its last sampled
     * position/duration (queue end / release — no further `LogicalTrackChanged`
     * will ever arrive to close it). A no-op when nothing is active, so repeat
     * flushes and flush-after-detach can never double-close. Callers invoke this
     * explicitly at teardown; [detach] alone deliberately does not fire it.
     */
    fun flush() {
        val prev = active ?: return
        active = null
        effects.onPlaythroughEnded(prev.mediaId, lastPositionMs, lastDurationMs)
        lastPositionMs = 0L
        lastDurationMs = 0L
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
        if (event.mediaId.isBlank()) return
        val prev = active
        // A pure queue reorder of the same current track (QUEUE_MUTATION with an
        // unchanged mediaId) is not a playthrough boundary: suppress the
        // ended/start pair (which would insert a spurious full-credit history
        // event) and only re-fence the epoch.
        if (prev != null && prev.mediaId == event.mediaId && event.reason == TrackChangeReason.QUEUE_MUTATION) {
            active = ActiveTrack(event.mediaId, event.epoch)
            return
        }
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
        if (event.mediaId.isBlank()) return
        // Epoch/media fencing: stale progress for a previous logical track must
        // never overwrite the active track's samples. Before the first boundary
        // (active == null) the sample is accepted on its own identity.
        val current = active
        if (current != null && (event.mediaId != current.mediaId || event.epoch != current.epoch)) return
        lastPositionMs = event.positionMs.coerceAtLeast(0L)
        // C.TIME_UNSET arrives as a negative duration while buffering/crossfading:
        // never overwrite a known duration with it (the duration gate downstream
        // keys on > 0, so a negative sample would drop valid playthroughs).
        if (event.durationMs > 0L) {
            lastDurationMs = event.durationMs
        }
        // Single cadence owner: the emitter (handler progress ticker) already
        // paces PlaybackProgress on the 5 s monotonic deadline, so every event
        // here is a persist tick. A second clock guard in the tracker dropped
        // persists whenever collector delay compressed the observed spacing.
        val mediaId = current?.mediaId ?: event.mediaId
        effects.onProgressPersist(mediaId, lastPositionMs)
        val remaining = sleepRemainingMs
        if (remaining != null && event.isPlaying) {
            val next = (remaining - CADENCE.inWholeMilliseconds).coerceAtLeast(0L)
            effects.onSleepTick(next)
            // Disarm at zero: countdown complete, no repeated 0 ticks forever.
            sleepRemainingMs = next.takeIf { it > 0L }
        }
    }

    companion object {
        /** 5 s monotonic persist cadence (RFC-009 Phase 1C). */
        val CADENCE: Duration = 5.seconds
    }
}
