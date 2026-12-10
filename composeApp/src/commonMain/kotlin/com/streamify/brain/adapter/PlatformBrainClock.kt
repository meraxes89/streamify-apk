package com.streamify.brain.adapter

import com.maxrave.domain.manager.DataStoreManager
import com.streamify.brain.spi.BrainClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/**
 * Pure KMP [BrainClock] backed by `kotlin.time.Clock` and
 * `DataStoreManager` region preferences (`chartKey` -> `location` -> `"US"`).
 */
@OptIn(ExperimentalTime::class)
class PlatformBrainClock(
    private val dataStoreManager: DataStoreManager,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : BrainClock {
    @Volatile
    private var cachedRegion: String = "US"

    init {
        scope.launch {
            dataStoreManager.chartKey.collectLatest { chart ->
                val cleaned = chart.trim().uppercase()
                if (cleaned.length == 2) {
                    cachedRegion = cleaned
                }
            }
        }
        scope.launch {
            dataStoreManager.location.collectLatest { loc ->
                val cleaned = loc.trim().uppercase()
                if (cachedRegion == "US" && cleaned.length == 2) {
                    cachedRegion = cleaned
                }
            }
        }
    }

    private val bootMark = TimeSource.Monotonic.markNow()

    override fun nowEpochMs(): Long = Clock.System.now().toEpochMilliseconds()

    override fun monotonicNowMs(): Long = bootMark.elapsedNow().inWholeMilliseconds

    override fun localHourOfDay(): Int =
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour

    override fun localDayOfWeek(): Int =
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).dayOfWeek.isoDayNumber

    override fun regionCode(): String = cachedRegion
}
