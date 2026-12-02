package com.streamify.analytics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AnalyticsInvalidationReason {
    PLAYBACK_RECORDED,
    SYNC_APPLIED,
    CATALOG_HYDRATED,
    HISTORY_DELETED,
    FULL_RESET,
}

data class AnalyticsInvalidationTick(
    val epoch: Long = 0L,
    val reason: AnalyticsInvalidationReason = AnalyticsInvalidationReason.PLAYBACK_RECORDED,
)

/**
 * In-process invalidation bus for Analytics so `AnalyticsViewModel` and `AnalyticsEventLedger`
 * refresh reactively without adding Room `Flow` queries to `core/`.
 */
class AnalyticsInvalidationBus {
    private val _ticks = MutableStateFlow(AnalyticsInvalidationTick())
    val ticks: StateFlow<AnalyticsInvalidationTick> = _ticks.asStateFlow()

    fun notifyChanged(reason: AnalyticsInvalidationReason = AnalyticsInvalidationReason.PLAYBACK_RECORDED) {
        _ticks.update { current ->
            AnalyticsInvalidationTick(
                epoch = current.epoch + 1L,
                reason = reason,
            )
        }
    }
}
