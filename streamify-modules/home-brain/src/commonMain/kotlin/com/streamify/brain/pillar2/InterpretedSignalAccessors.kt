package com.streamify.brain.pillar2

import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.Signal

internal fun InterpretedSignal.trackIdOrNull(): String? = when (val s = rawSignal) {
    is Signal.Played -> s.trackKey.value
    is Signal.Skipped -> s.trackKey.value
    is Signal.Liked -> s.trackKey.value
    is Signal.PlaylistAdded -> s.trackKey.value
    is Signal.PlaylistRemoved -> s.trackKey.value
    is Signal.QueuePromoted -> s.trackKey.value
    is Signal.QueueEvicted -> s.trackKey.value
    is Signal.Impressed -> s.trackKey.value
    is Signal.SearchIntent -> s.trackKey?.value
    is Signal.Vetoed,
    is Signal.Unvetoed,
    is Signal.Anchor,
    -> null
}

internal fun InterpretedSignal.artistIdStrings(): List<String> = when (val s = rawSignal) {
    is Signal.Played -> s.artistIds.map { it.value }
    is Signal.Skipped -> s.artistIds.map { it.value }
    is Signal.Liked -> s.artistIds.map { it.value }
    is Signal.PlaylistAdded -> s.artistIds.map { it.value }
    is Signal.PlaylistRemoved -> s.artistIds.map { it.value }
    is Signal.QueuePromoted -> s.artistIds.map { it.value }
    is Signal.QueueEvicted -> s.artistIds.map { it.value }
    is Signal.Impressed -> s.artistIds.map { it.value }
    is Signal.SearchIntent -> s.artistIds.map { it.value }
    is Signal.Vetoed,
    is Signal.Unvetoed,
    is Signal.Anchor,
    -> emptyList()
}

internal fun InterpretedSignal.genreStrings(): List<String> = when (val s = rawSignal) {
    is Signal.Played -> s.genres.map { it.value }
    is Signal.Skipped -> s.genres.map { it.value }
    is Signal.Liked -> s.genres.map { it.value }
    is Signal.PlaylistAdded -> s.genres.map { it.value }
    is Signal.PlaylistRemoved -> s.genres.map { it.value }
    is Signal.QueuePromoted -> s.genres.map { it.value }
    is Signal.QueueEvicted -> s.genres.map { it.value }
    is Signal.SearchIntent -> s.genres.map { it.value }
    is Signal.Anchor -> s.genres.map { it.value }
    is Signal.Vetoed,
    is Signal.Unvetoed,
    is Signal.Impressed,
    -> emptyList()
}

internal val InterpretedSignal.atEpochMs: Long
    get() = rawSignal.atEpochMs

internal val InterpretedSignal.activePlayedMs: Long
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.playedMs
        is Signal.Skipped -> s.playedMs
        else -> 0L
    }

internal val InterpretedSignal.durationMs: Long
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.durationMs
        is Signal.Skipped -> s.durationMs
        else -> 0L
    }

internal val InterpretedSignal.initiationSource: InitiationSource
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.initiationSource
        is Signal.Skipped -> s.initiationSource
        else -> InitiationSource.UNKNOWN
    }

internal val InterpretedSignal.isPrivateSession: Boolean
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.isPrivateSession
        is Signal.Skipped -> s.isPrivateSession
        else -> false
    }

internal val InterpretedSignal.seekBackCount: Int
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.seekBackCount
        is Signal.Skipped -> s.seekBackCount
        else -> 0
    }

internal val InterpretedSignal.loopIndex: Int
    get() = when (val s = rawSignal) {
        is Signal.Played -> s.consecutiveSameTrackLoopIndex
        is Signal.Skipped -> s.consecutiveSameTrackLoopIndex
        else -> 0
    }

internal val InterpretedSignal.isCompletedPlay: Boolean
    get() = rawSignal is Signal.Played &&
        (durationMs <= 0L || activePlayedMs >= (durationMs * 0.72).toLong())

internal val InterpretedSignal.isFastSkipSignal: Boolean
    get() = rawSignal is Signal.Skipped && activePlayedMs <= 18_000L
