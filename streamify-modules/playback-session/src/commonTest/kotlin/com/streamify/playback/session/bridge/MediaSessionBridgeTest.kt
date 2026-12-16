package com.streamify.playback.session.bridge

import com.streamify.playback.core.EngineIntent
import com.streamify.playback.session.queue.RepeatMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The S06 media-session bridge focus/noisy-audio contract (issue #657
 * acceptance): the pure mapping is asserted framework-free, and the stateful
 * bridge proves the auto-resume discipline — only a loss-pause the bridge
 * itself issued is ever resumed by a later gain.
 */
class MediaSessionBridgeTest {
    private val now = 1_000L

    // ───────────────── recording sinks ─────────────────

    private class RecordingSinks {
        val engineIntents = mutableListOf<EngineIntent>()
        val queueOps = mutableListOf<QueueBridgeOperation>()
        val artwork = mutableListOf<Triple<String, Int, Int>>()

        val engineSink = EngineIntentSink { engineIntents += it }
        val queueSink = QueueCommandSink { queueOps += it }
        val artworkSink = ArtworkSink { mediaId, width, height -> artwork += Triple(mediaId, width, height) }
    }

    private fun bridge(sinks: RecordingSinks): MediaSessionBridge =
        MediaSessionBridge(
            engineSink = sinks.engineSink,
            queueSink = sinks.queueSink,
            artworkSink = sinks.artworkSink,
            clockMs = { now },
        )

    private val playing = BridgeContext(isPlaying = true)
    private val paused = BridgeContext(isPlaying = false)

    // ───────────────── pure mapping: audio focus ─────────────────

    @Test
    fun focusGainResumesOnlyAfterALossPauseAndUnducks() {
        val resume = MediaSessionBridge.mapMediaSystemEvent(
            MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing, now,
            pausedByTransientLoss = true,
        )
        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Play(atMs = now))), resume)

        val unduck = MediaSessionBridge.mapMediaSystemEvent(
            MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing, now,
            duckedByFocus = true,
        )
        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Duck(ducked = false, atMs = now))), unduck)

        val both = MediaSessionBridge.mapMediaSystemEvent(
            MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing, now,
            pausedByTransientLoss = true,
            duckedByFocus = true,
        )
        assertEquals(
            listOf(
                BridgeAction.DispatchEngine(EngineIntent.Duck(ducked = false, atMs = now)),
                BridgeAction.DispatchEngine(EngineIntent.Play(atMs = now)),
            ),
            both,
        )

        // Spurious gain (no prior loss, no duck): must not touch playback.
        val spurious = MediaSessionBridge.mapMediaSystemEvent(
            MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing, now,
        )
        assertTrue(spurious.isEmpty())
    }

    @Test
    fun transientLossesDuckOrPauseOnlyWhilePlaying() {
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Duck(ducked = true, atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT_CAN_DUCK), playing, now,
            ),
        )
        assertEquals(
            emptyList(),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT_CAN_DUCK), paused, now,
            ),
        )
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), playing, now,
            ),
        )
        assertEquals(
            emptyList(),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), paused, now,
            ),
        )
    }

    @Test
    fun permanentLossAlwaysPauses() {
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.FocusLost(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_PERMANENT), playing, now,
            ),
        )
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.FocusLost(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_PERMANENT), paused, now,
            ),
        )
    }

    // ───────────────── pure mapping: noisy audio ─────────────────

    @Test
    fun becomingNoisyPausesOnlyWhilePlayingAndNeverResumesOnGain() {
        // Bluetooth disconnect / headphone unplug mid-play: pause.
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.AudioBecomingNoisy, playing, now),
        )
        // Already paused: nothing to do.
        assertTrue(
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.AudioBecomingNoisy, paused, now).isEmpty(),
        )
    }

    // ───────────────── pure mapping: transport commands ─────────────────

    @Test
    fun transportCommandsMapToEngineAndQueueActions() {
        fun map(command: MediaTransportCommand, context: BridgeContext) =
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.TransportCommand(command), context, now)

        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Play(atMs = now))), map(MediaTransportCommand.PLAY, paused))
        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))), map(MediaTransportCommand.PAUSE, playing))
        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Play(atMs = now))), map(MediaTransportCommand.PLAY_PAUSE, paused))
        assertEquals(listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))), map(MediaTransportCommand.PLAY_PAUSE, playing))
        assertEquals(
            listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SkipToNext)),
            map(MediaTransportCommand.SKIP_NEXT, playing),
        )
        assertEquals(
            listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SkipToPrevious)),
            map(MediaTransportCommand.SKIP_PREVIOUS, playing),
        )
        assertEquals(
            listOf(
                BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now)),
                BridgeAction.QueueOperation(QueueBridgeOperation.Stop),
            ),
            map(MediaTransportCommand.STOP, playing),
        )
    }

    @Test
    fun seekShuffleRepeatAndArtworkMapToTheirActions() {
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Seek(positionMs = 42_000L, atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.PositionSeekRequested(42_000L), playing, now),
        )
        assertEquals(
            listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SetShuffle(true))),
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.ShuffleModeRequested(true), playing, now),
        )
        assertEquals(
            listOf(BridgeAction.QueueOperation(QueueBridgeOperation.SetRepeat(RepeatMode.ALL))),
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.RepeatModeRequested(RepeatMode.ALL), playing, now),
        )
        assertEquals(
            listOf(BridgeAction.LoadArtwork("track-1", 512, 512)),
            MediaSessionBridge.mapMediaSystemEvent(MediaSystemEvent.ArtworkRequested("track-1", 512, 512), playing, now),
        )
    }

    // ───────────────── stateful bridge: the auto-resume discipline ─────────────────

    @Test
    fun transientLossThenGainAutoResumes() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), playing)
        assertEquals(listOf<EngineIntent>(EngineIntent.Pause(atMs = now)), sinks.engineIntents)

        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing)
        assertEquals(
            listOf<EngineIntent>(EngineIntent.Pause(atMs = now), EngineIntent.Play(atMs = now)),
            sinks.engineIntents,
        )
    }

    @Test
    fun userPauseAfterLossPauseIsNotResumedByGain() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), playing)
        // The user pauses (already paused, but the intent is explicit) then focus returns:
        // a user pause must win — no auto-resume.
        bridge.onSystemEvent(MediaSystemEvent.TransportCommand(MediaTransportCommand.PAUSE), paused)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), paused)
        assertEquals(
            listOf<EngineIntent>(
                EngineIntent.Pause(atMs = now),
                EngineIntent.Pause(atMs = now),
            ),
            sinks.engineIntents,
        )
    }

    @Test
    fun noisyPauseAndPermanentLossAreNeverResumedByGain() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioBecomingNoisy, playing)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), paused)
        assertEquals(listOf<EngineIntent>(EngineIntent.Pause(atMs = now)), sinks.engineIntents)

        val sinks2 = RecordingSinks()
        val bridge2 = bridge(sinks2)
        bridge2.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_PERMANENT), playing)
        bridge2.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), paused)
        assertEquals(listOf<EngineIntent>(EngineIntent.FocusLost(atMs = now)), sinks2.engineIntents)
    }

    @Test
    fun duckCycleUnducksOnGainWithoutResuming() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT_CAN_DUCK), playing)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), playing)
        assertEquals(
            listOf<EngineIntent>(
                EngineIntent.Duck(ducked = true, atMs = now),
                EngineIntent.Duck(ducked = false, atMs = now),
            ),
            sinks.engineIntents,
        )
    }

    @Test
    fun transportAndArtworkEventsRouteToTheirSinks() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.TransportCommand(MediaTransportCommand.SKIP_NEXT), playing)
        bridge.onSystemEvent(MediaSystemEvent.TransportCommand(MediaTransportCommand.STOP), playing)
        bridge.onSystemEvent(MediaSystemEvent.PositionSeekRequested(5_000L), playing)
        bridge.onSystemEvent(MediaSystemEvent.ShuffleModeRequested(true), playing)
        bridge.onSystemEvent(MediaSystemEvent.RepeatModeRequested(RepeatMode.ONE), playing)
        bridge.onSystemEvent(MediaSystemEvent.ArtworkRequested("track-9", 256, 256), playing)

        assertEquals(
            listOf(
                QueueBridgeOperation.SkipToNext,
                QueueBridgeOperation.Stop,
                QueueBridgeOperation.SetShuffle(true),
                QueueBridgeOperation.SetRepeat(RepeatMode.ONE),
            ),
            sinks.queueOps,
        )
        assertEquals(
            listOf<EngineIntent>(
                EngineIntent.Pause(atMs = now), // STOP pauses the engine before the queue op
                EngineIntent.Seek(positionMs = 5_000L, atMs = now),
            ),
            sinks.engineIntents,
        )
        assertEquals(listOf(Triple("track-9", 256, 256)), sinks.artwork)
    }

    @Test
    fun playPauseToggleToPauseClearsAutoResumeMemory() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), playing)
        // Headset PLAY_PAUSE resolves to Pause (still armed): that IS a user
        // pause — a later GAINED must not auto-resume over it.
        bridge.onSystemEvent(MediaSystemEvent.TransportCommand(MediaTransportCommand.PLAY_PAUSE), playing)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), paused)
        assertEquals(
            listOf<EngineIntent>(EngineIntent.Pause(atMs = now), EngineIntent.Pause(atMs = now)),
            sinks.engineIntents,
        )
    }

    @Test
    fun bufferingArmedStatePausesOnTransientLossAndTogglesToPause() {
        // Buffering: playWhenReady=true, isPlaying=false. Focus/noisy gating and
        // the toggle key on the armed state, not the rendering state.
        val buffering = BridgeContext(isPlaying = false, playWhenReady = true)
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT),
                buffering,
                now,
            ),
        )
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.AudioBecomingNoisy,
                buffering,
                now,
            ),
        )
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Pause(atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.TransportCommand(MediaTransportCommand.PLAY_PAUSE),
                buffering,
                now,
            ),
        )
    }

    @Test
    fun skipPreviousBeyondThreeSecondsRestartsTrack() {
        val late = BridgeContext(isPlaying = true, positionMs = 42_000L)
        assertEquals(
            listOf(BridgeAction.DispatchEngine(EngineIntent.Seek(positionMs = 0L, atMs = now))),
            MediaSessionBridge.mapMediaSystemEvent(
                MediaSystemEvent.TransportCommand(MediaTransportCommand.SKIP_PREVIOUS),
                late,
                now,
            ),
        )
    }

    @Test
    fun resetFocusStateDropsAllAutoResumeMemory() {
        val sinks = RecordingSinks()
        val bridge = bridge(sinks)
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.LOSS_TRANSIENT), playing)
        bridge.resetFocusState()
        bridge.onSystemEvent(MediaSystemEvent.AudioFocusChanged(AudioFocusState.GAINED), paused)
        assertEquals(listOf<EngineIntent>(EngineIntent.Pause(atMs = now)), sinks.engineIntents)
    }
}
