package com.maxrave.data.mediaservice.coordinators

import com.maxrave.domain.mediaservice.handler.QueueData
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns canonical queue state, monotonic queue epoch tracking, and queue/metadata jobs
 * extracted from `MediaServiceHandlerImpl` (S06 Part 2 PR 5).
 */
internal class QueueCoordinator {
    val queueData =
        MutableStateFlow(
            QueueData(
                queueState = QueueData.StateSource.STATE_CREATED,
                data = QueueData.Data(),
            ),
        )

    private val epoch = AtomicLong(0L)
    val currentEpoch: Long
        get() = epoch.get()

    var loadJob: Job? = null
    var songEntityJob: Job? = null
    var getSkipSegmentsJob: Job? = null
    var getFormatJob: Job? = null
    var getDataOfNowPlayingTrackStateJob: Job? = null

    fun nextEpoch(): Long = epoch.incrementAndGet()

    fun cancelJobs() {
        loadJob?.cancel()
        loadJob = null
        songEntityJob?.cancel()
        songEntityJob = null
        getSkipSegmentsJob?.cancel()
        getSkipSegmentsJob = null
        getFormatJob?.cancel()
        getFormatJob = null
        getDataOfNowPlayingTrackStateJob?.cancel()
        getDataOfNowPlayingTrackStateJob = null
    }
}
