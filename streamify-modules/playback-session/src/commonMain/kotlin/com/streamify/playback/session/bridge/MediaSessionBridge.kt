package com.streamify.playback.session.bridge

import com.streamify.playback.core.EngineIntent
import com.streamify.playback.session.queue.RepeatMode

/**
 * The pure output vocabulary of the bridge: framework events mapped onto the
 * Phase 1A/1B playback world. Engine intents go to `PlaybackEngine`'s inbox,
 * queue operations to `QueueOrchestrator`, artwork requests to the notification
 * artwork loader.
 */
sealed interface BridgeAction {
    data class DispatchEngine(
        val intent: EngineIntent,
    ) : BridgeAction

    data class QueueOperation(
        val op: QueueBridgeOperation,
    ) : BridgeAction

    data class LoadArtwork(
        val mediaId: String,
        val widthPx: Int,
        val heightPx: Int,
    ) : BridgeAction
}

/** Logical queue operations the bridge derives from transport commands. */
sealed interface QueueBridgeOperation {
    data object SkipToNext : QueueBridgeOperation

    data object SkipToPrevious : QueueBridgeOperation

    data object Stop : QueueBridgeOperation

    data class SetShuffle(
        val enabled: Boolean,
    ) : QueueBridgeOperation

    data class SetRepeat(
        val mode: RepeatMode,
    ) : QueueBridgeOperation
}

/** Minimal live context a system event is mapped against. */
data class BridgeContext(
    /** Whether audio is currently rendering — needed only for the toggle command. */
    val isPlaying: Boolean,
    /**
     * Whether playback is armed (`playWhenReady`): true while buffering too.
     * Focus/noisy gating keys on this, not [isPlaying] — a transient loss
     * while buffering must still pause (or audio starts mid-call when the
     * buffer fills), and PLAY_PAUSE while buffering means pause.
     */
    val playWhenReady: Boolean = isPlaying,
    /** Current position for the >3 s seek-to-start convention on SKIP_PREVIOUS. */
    val positionMs: Long = 0L,
)

/** Sink interfaces the app wires: the engine inbox, the queue orchestrator, the artwork loader. */
fun interface EngineIntentSink {
    fun dispatch(intent: EngineIntent)
}

fun interface QueueCommandSink {
    fun apply(op: QueueBridgeOperation)
}

fun interface ArtworkSink {
    fun loadArtwork(
        mediaId: String,
        widthPx: Int,
        heightPx: Int,
    )
}

/**
 * The S06 media-session bridge: maps Android framework events onto the pure
 * playback world (issue #657 deliverable 1) and routes them to the engine
 * inbox, the queue orchestrator, and the artwork loader through the sinks.
 *
 * **Focus state machine** (the contract the unit tests pin):
 *  - `LOSS_TRANSIENT_CAN_DUCK` while playing → `Duck(true)`;
 *  - `LOSS_TRANSIENT` while playing → `Pause`, remembering that *we* paused
 *    (the only condition under which a later `GAINED` auto-resumes);
 *  - `LOSS_PERMANENT` → `FocusLost` (pause, never auto-resume);
 *  - `GAINED` → stop ducking, and resume only if the loss-pause was ours —
 *    a spurious gain after a user pause must not start playback;
 *  - `AudioBecomingNoisy` while playing → `Pause` (no auto-resume: reconnecting
 *    headphones must not blast audio).
 *
 * An explicit `PAUSE` transport clears the loss-pause memory: a user pause
 * means *stay paused* even if focus returns.
 */
class MediaSessionBridge(
    private val engineSink: EngineIntentSink,
    private val queueSink: QueueCommandSink,
    private val artworkSink: ArtworkSink,
    private val clockMs: () -> Long = { 0L },
) {
    private var pausedByTransientLoss = false
    private var duckedByFocus = false

    /** Observe a framework event: map it (with the current focus flags), route it, then update the flags. */
    fun onSystemEvent(
        event: MediaSystemEvent,
        context: BridgeContext,
    ) {
        val nowMs = clockMs()
        mapMediaSystemEvent(
            event = event,
            context = context,
            nowMs = nowMs,
            pausedByTransientLoss = pausedByTransientLoss,
            duckedByFocus = duckedByFocus,
        ).forEach(::route)
        updateFocusState(event, context)
    }

    /** Forget focus bookkeeping (session teardown / engine re-selection). */
    fun resetFocusState() {
        pausedByTransientLoss = false
        duckedByFocus = false
    }

    private fun route(action: BridgeAction) {
        when (action) {
            is BridgeAction.DispatchEngine -> engineSink.dispatch(action.intent)
            is BridgeAction.QueueOperation -> queueSink.apply(action.op)
            is BridgeAction.LoadArtwork -> artworkSink.loadArtwork(action.mediaId, action.widthPx, action.heightPx)
        }
    }

    private fun updateFocusState(
        event: MediaSystemEvent,
        context: BridgeContext,
    ) {
        when (event) {
            is MediaSystemEvent.AudioFocusChanged ->
                when (event.focus) {
                    AudioFocusState.LOSS_TRANSIENT_CAN_DUCK -> if (context.playWhenReady) duckedByFocus = true
                    AudioFocusState.LOSS_TRANSIENT -> if (context.playWhenReady) pausedByTransientLoss = true
                    AudioFocusState.LOSS_PERMANENT -> {
                        pausedByTransientLoss = false
                        duckedByFocus = false
                    }
                    AudioFocusState.GAINED -> {
                        pausedByTransientLoss = false
                        duckedByFocus = false
                    }
                }

            MediaSystemEvent.AudioBecomingNoisy -> pausedByTransientLoss = false
            is MediaSystemEvent.TransportCommand -> {
                // Any command that RESOLVES to pause/stop is a user pause: a
                // later GAIN must not auto-resume over it. This covers the
                // headset/notification PLAY_PAUSE toggle (the common button),
                // not just a literal PAUSE.
                val resolvesToPause =
                    when (event.command) {
                        MediaTransportCommand.PAUSE, MediaTransportCommand.STOP -> true
                        MediaTransportCommand.PLAY_PAUSE -> context.playWhenReady
                        else -> false
                    }
                if (resolvesToPause) pausedByTransientLoss = false
            }
            else -> Unit
        }
    }

    companion object {
        /** Position beyond which SKIP_PREVIOUS restarts the track instead of skipping back. */
        const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L

        /**
         * The pure mapping, free of sinks so `commonTest` asserts the focus /
         * noisy-audio contract without Android. The stateful flags are inputs;
         * [MediaSessionBridge.onSystemEvent] owns updating them.
         */
        fun mapMediaSystemEvent(
            event: MediaSystemEvent,
            context: BridgeContext,
            nowMs: Long,
            pausedByTransientLoss: Boolean = false,
            duckedByFocus: Boolean = false,
        ): List<BridgeAction> = when (event) {
            MediaSystemEvent.AudioBecomingNoisy ->
                // Bluetooth disconnect / headphone unplug: pause, and never auto-resume.
                if (context.playWhenReady) {
                    listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = nowMs)))
                } else {
                    emptyList()
                }

            is MediaSystemEvent.AudioFocusChanged ->
                mapFocusChange(event.focus, context, nowMs, pausedByTransientLoss, duckedByFocus)

            is MediaSystemEvent.TransportCommand -> mapTransport(event.command, context, nowMs)

            is MediaSystemEvent.PositionSeekRequested ->
                listOf(
                    BridgeAction.DispatchEngine(
                        EngineIntent.Seek(positionMs = event.positionMs.coerceAtLeast(0L), atMs = nowMs),
                    ),
                )

            is MediaSystemEvent.ShuffleModeRequested ->
                listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SetShuffle(event.enabled)))

            is MediaSystemEvent.RepeatModeRequested ->
                listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SetRepeat(event.mode)))

            is MediaSystemEvent.ArtworkRequested ->
                listOf(BridgeAction.LoadArtwork(event.mediaId, event.widthPx, event.heightPx))
        }

        private fun mapFocusChange(
            focus: AudioFocusState,
            context: BridgeContext,
            nowMs: Long,
            pausedByTransientLoss: Boolean,
            duckedByFocus: Boolean,
        ): List<BridgeAction> = when (focus) {
            AudioFocusState.GAINED -> {
                val actions = mutableListOf<BridgeAction>()
                if (duckedByFocus) {
                    actions += BridgeAction.DispatchEngine(EngineIntent.Duck(ducked = false, atMs = nowMs))
                }
                // Auto-resume only when a transient loss paused us — never after a
                // user pause, a noisy pause, or a permanent loss.
                if (pausedByTransientLoss) {
                    actions += BridgeAction.DispatchEngine(EngineIntent.Play(atMs = nowMs))
                }
                actions
            }

            AudioFocusState.LOSS_TRANSIENT_CAN_DUCK ->
                if (context.playWhenReady) {
                    listOf(BridgeAction.DispatchEngine(EngineIntent.Duck(ducked = true, atMs = nowMs)))
                } else {
                    emptyList()
                }

            AudioFocusState.LOSS_TRANSIENT ->
                if (context.playWhenReady) {
                    listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = nowMs)))
                } else {
                    emptyList()
                }

            AudioFocusState.LOSS_PERMANENT ->
                listOf(BridgeAction.DispatchEngine(EngineIntent.FocusLost(atMs = nowMs)))
        }

        private fun mapTransport(
            command: MediaTransportCommand,
            context: BridgeContext,
            nowMs: Long,
        ): List<BridgeAction> = when (command) {
            MediaTransportCommand.PLAY ->
                listOf(BridgeAction.DispatchEngine(EngineIntent.Play(atMs = nowMs)))

            MediaTransportCommand.PAUSE ->
                listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = nowMs)))

            MediaTransportCommand.PLAY_PAUSE ->
                // Toggle on armed state, not rendering state: while buffering
                // (playWhenReady, not yet isPlaying) the button means pause.
                listOf(
                    BridgeAction.DispatchEngine(
                        if (context.playWhenReady) EngineIntent.Pause(atMs = nowMs) else EngineIntent.Play(atMs = nowMs),
                    ),
                )

            MediaTransportCommand.SKIP_NEXT ->
                listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SkipToNext))

            MediaTransportCommand.SKIP_PREVIOUS ->
                // >3 s convention (legacy parity): restart the current track
                // instead of skipping backwards in the queue.
                if (context.positionMs > PREVIOUS_RESTART_THRESHOLD_MS) {
                    listOf(BridgeAction.DispatchEngine(EngineIntent.Seek(positionMs = 0L, atMs = nowMs)))
                } else {
                    listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SkipToPrevious))
                }

            MediaTransportCommand.STOP ->
                // Stop pauses the engine too (focus/flags cleared via
                // updateFocusState) — a queue-only stop left audio armed and
                // a later focus GAINED auto-played the stopped queue.
                listOf(
                    BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = nowMs)),
                    BridgeAction.QueueOperation(QueueBridgeOperation.Stop),
                )
        }
    }
}
