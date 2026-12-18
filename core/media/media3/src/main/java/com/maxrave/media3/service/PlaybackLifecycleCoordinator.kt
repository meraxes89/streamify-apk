package com.maxrave.media3.service

import com.maxrave.domain.data.player.PlayerConstants

/** Decision for [SimpleMediaService.onTaskRemoved] based on hot config and playback state. */
internal enum class TaskRemovedDecision {
    STOP_AND_RELEASE,
    DELEGATE_TO_SUPER,
}

/**
 * Pure, non-blocking policy for `onTaskRemoved`.
 *
 * Always stops and releases when [killServiceOnExit] is enabled OR when playback is not
 * actively ongoing (e.g. paused, stopped, idle, or ended), preventing zombie foreground
 * services and held audio focus after swipe-away.
 */
internal object PlaybackLifecyclePolicy {
    fun decideOnTaskRemoved(
        killServiceOnExit: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
    ): TaskRemovedDecision {
        val isOngoing =
            playWhenReady &&
                playbackState != PlayerConstants.STATE_IDLE &&
                playbackState != PlayerConstants.STATE_ENDED
        return if (killServiceOnExit || !isOngoing) {
            TaskRemovedDecision.STOP_AND_RELEASE
        } else {
            TaskRemovedDecision.DELEGATE_TO_SUPER
        }
    }
}
