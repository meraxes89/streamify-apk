package com.maxrave.media3.service

import android.media.AudioManager
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.media3.exoplayer.AudioFocusAction
import com.maxrave.media3.exoplayer.AudioFocusCoordinator
import com.maxrave.media3.exoplayer.AudioFocusGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudioFocusGate : AudioFocusGate {
    override var hasAudioFocus: Boolean = false
        private set

    var requestCount = 0
    var abandonCount = 0

    override fun requestFocus(): Boolean {
        requestCount++
        hasAudioFocus = true
        return true
    }

    override fun abandonFocus() {
        if (!hasAudioFocus) return
        abandonCount++
        hasAudioFocus = false
    }
}

class PlaybackLifecycleTest {
    @Test
    fun userPauseAbandonsAudioFocusSynchronouslyAndClearsResumeFlag() {
        val gate = FakeAudioFocusGate()
        val coordinator = AudioFocusCoordinator(gate)

        assertTrue(coordinator.onPlayRequested())
        assertTrue(coordinator.hasAudioFocus)

        coordinator.onUserPause()

        assertFalse(coordinator.hasAudioFocus)
        assertFalse(coordinator.resumeOnFocusGain)
        assertEquals(1, gate.abandonCount)
    }

    @Test
    fun transientLossKeepsAudioFocusAndResumesOnGain() {
        val gate = FakeAudioFocusGate()
        val coordinator = AudioFocusCoordinator(gate)
        coordinator.onPlayRequested()

        val lossAction =
            coordinator.onFocusChange(
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                isCurrentlyPlaying = true,
            )
        assertEquals(AudioFocusAction.PAUSE_TRANSIENT, lossAction)
        assertTrue(coordinator.hasAudioFocus)
        assertTrue(coordinator.resumeOnFocusGain)
        assertEquals(0, gate.abandonCount)

        val gainAction =
            coordinator.onFocusChange(
                AudioManager.AUDIOFOCUS_GAIN,
                isCurrentlyPlaying = false,
            )
        assertEquals(AudioFocusAction.GAIN_AND_RESUME, gainAction)
        assertFalse(coordinator.resumeOnFocusGain)
    }

    @Test
    fun permanentLossAbandonsFocusAndDoesNotAutoResume() {
        val gate = FakeAudioFocusGate()
        val coordinator = AudioFocusCoordinator(gate)
        coordinator.onPlayRequested()

        val action =
            coordinator.onFocusChange(
                AudioManager.AUDIOFOCUS_LOSS,
                isCurrentlyPlaying = true,
            )
        assertEquals(AudioFocusAction.PAUSE_PERMANENT, action)
        assertFalse(coordinator.hasAudioFocus)
        assertFalse(coordinator.resumeOnFocusGain)
        assertEquals(1, gate.abandonCount)

        val gainAction =
            coordinator.onFocusChange(
                AudioManager.AUDIOFOCUS_GAIN,
                isCurrentlyPlaying = false,
            )
        assertEquals(AudioFocusAction.GAIN_NO_RESUME, gainAction)
    }

    @Test
    fun stopOrReleaseAbandonsFocusIdempotently() {
        val gate = FakeAudioFocusGate()
        val coordinator = AudioFocusCoordinator(gate)
        coordinator.onPlayRequested()

        coordinator.onStopOrRelease()
        coordinator.onStopOrRelease()

        assertFalse(coordinator.hasAudioFocus)
        assertEquals(1, gate.abandonCount)
    }

    @Test
    fun onTaskRemovedStopsWhenKillOnExitIsTrueEvenWhilePlaying() {
        val decision =
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = true,
                playWhenReady = true,
                playbackState = PlayerConstants.STATE_READY,
            )
        assertEquals(TaskRemovedDecision.STOP_AND_RELEASE, decision)
    }

    @Test
    fun onTaskRemovedStopsWhenPausedEvenIfKillOnExitIsFalse() {
        val decision =
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = false,
                playWhenReady = false,
                playbackState = PlayerConstants.STATE_READY,
            )
        assertEquals(TaskRemovedDecision.STOP_AND_RELEASE, decision)
    }

    @Test
    fun onTaskRemovedStopsWhenIdleOrEndedEvenIfKillOnExitIsFalse() {
        assertEquals(
            TaskRemovedDecision.STOP_AND_RELEASE,
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = false,
                playWhenReady = true,
                playbackState = PlayerConstants.STATE_IDLE,
            ),
        )
        assertEquals(
            TaskRemovedDecision.STOP_AND_RELEASE,
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = false,
                playWhenReady = true,
                playbackState = PlayerConstants.STATE_ENDED,
            ),
        )
    }

    @Test
    fun onTaskRemovedDelegatesToSuperWhenPlayingAndKillOnExitIsFalse() {
        val decision =
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = false,
                playWhenReady = true,
                playbackState = PlayerConstants.STATE_READY,
            )
        assertEquals(TaskRemovedDecision.DELEGATE_TO_SUPER, decision)
    }
}
