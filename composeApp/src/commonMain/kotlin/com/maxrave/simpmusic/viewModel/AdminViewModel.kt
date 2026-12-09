package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.viewModelScope
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.v5.AdminDashboardStatsDto
import com.streamify.supabase.v5.AdminTopTracksResponseDto
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.RpcResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

enum class AdminErrorKind {
    Offline,
    RateLimited,
    Server,
    Unknown,
}

sealed interface AdminSectionState<out T> {
    data object Loading : AdminSectionState<Nothing>

    data class Content<T>(
        val data: T,
        val requestDurationMs: Long? = null,
        val isStaleRefresh: Boolean = false,
    ) : AdminSectionState<T>

    data class Error(val kind: AdminErrorKind) : AdminSectionState<Nothing>
}

data class AdminUiState(
    val forbidden: Boolean = false,
    val overview: AdminSectionState<AdminDashboardStatsDto> = AdminSectionState.Loading,
    val topTracks: AdminSectionState<AdminTopTracksResponseDto> = AdminSectionState.Loading,
    val topWindowDays: Int = DEFAULT_TOP_WINDOW_DAYS,
    val isRefreshing: Boolean = false,
) {
    companion object {
        const val DEFAULT_TOP_WINDOW_DAYS: Int = 7
        const val TOP_TRACKS_LIMIT: Int = 50
    }
}

/**
 * State holder for the Admin Command Center (#527).
 *
 * The entry gate is checked before any RPC fires: a non-admin lands on the
 * forbidden state with zero data calls, and a server-side 42501 later maps to
 * the same state. Each section loads and fails independently; a failed
 * refresh keeps the last good data marked stale instead of blanking to zeros.
 */
class AdminViewModel(
    private val planeF: PlaneFCompanionClient,
    private val isAdminProvider: () -> Boolean = { SupabaseClient.isAdmin },
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(AdminUiState())
    val uiState: StateFlow<AdminUiState> = _uiState.asStateFlow()

    init {
        if (isAdminProvider()) {
            refresh()
        } else {
            _uiState.update { it.copy(forbidden = true) }
        }
    }

    fun refresh() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                loadOverview()
                loadTopTracks(_uiState.value.topWindowDays)
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun retryOverview() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch { loadOverview() }
    }

    fun retryTopTracks() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch { loadTopTracks(_uiState.value.topWindowDays) }
    }

    fun setTopWindowDays(days: Int) {
        if (days == _uiState.value.topWindowDays && _uiState.value.topTracks is AdminSectionState.Content) {
            return
        }
        _uiState.update { it.copy(topWindowDays = days) }
        viewModelScope.launch { loadTopTracks(days) }
    }

    private suspend fun loadOverview() {
        val mark = TimeSource.Monotonic.markNow()
        try {
            when (val result = planeF.getAdminDashboardStats()) {
                is RpcResult.Ok -> _uiState.update {
                    it.copy(
                        overview = AdminSectionState.Content(
                            data = result.data,
                            requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                        ),
                    )
                }
                else -> handleFailure(
                    result = result,
                    previous = _uiState.value.overview,
                    applyError = { state, kind -> state.copy(overview = AdminSectionState.Error(kind)) },
                    applyStale = { state, prev -> state.copy(overview = prev.copy(isStaleRefresh = true)) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Overview load failed", e)
            applySectionError(
                previous = _uiState.value.overview,
                kind = AdminErrorKind.Offline,
                applyError = { state, kind -> state.copy(overview = AdminSectionState.Error(kind)) },
                applyStale = { state, prev -> state.copy(overview = prev.copy(isStaleRefresh = true)) },
            )
        }
    }

    private suspend fun loadTopTracks(windowDays: Int) {
        val mark = TimeSource.Monotonic.markNow()
        try {
            val result = planeF.getAdminTopTracks(
                limit = AdminUiState.TOP_TRACKS_LIMIT,
                windowDays = windowDays,
            )
            when (result) {
                is RpcResult.Ok -> _uiState.update {
                    it.copy(
                        topTracks = AdminSectionState.Content(
                            data = result.data,
                            requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                        ),
                    )
                }
                else -> handleFailure(
                    result = result,
                    previous = _uiState.value.topTracks,
                    applyError = { state, kind -> state.copy(topTracks = AdminSectionState.Error(kind)) },
                    applyStale = { state, prev -> state.copy(topTracks = prev.copy(isStaleRefresh = true)) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Top tracks load failed", e)
            applySectionError(
                previous = _uiState.value.topTracks,
                kind = AdminErrorKind.Offline,
                applyError = { state, kind -> state.copy(topTracks = AdminSectionState.Error(kind)) },
                applyStale = { state, prev -> state.copy(topTracks = prev.copy(isStaleRefresh = true)) },
            )
        }
    }

    private fun <T> handleFailure(
        result: RpcResult<T>,
        previous: AdminSectionState<*>,
        applyError: (AdminUiState, AdminErrorKind) -> AdminUiState,
        applyStale: (AdminUiState, AdminSectionState.Content<T>) -> AdminUiState,
    ) {
        if (result.isForbiddenFailure()) {
            _uiState.update { it.copy(forbidden = true) }
            return
        }
        applySectionError(
            previous = previous,
            kind = result.toErrorKind(),
            applyError = applyError,
            applyStale = { state, prev ->
                @Suppress("UNCHECKED_CAST")
                applyStale(state, prev as AdminSectionState.Content<T>)
            },
        )
    }

    private fun applySectionError(
        previous: AdminSectionState<*>,
        kind: AdminErrorKind,
        applyError: (AdminUiState, AdminErrorKind) -> AdminUiState,
        applyStale: (AdminUiState, AdminSectionState.Content<*>) -> AdminUiState,
    ) {
        _uiState.update { state ->
            if (previous is AdminSectionState.Content<*>) {
                applyStale(state, previous)
            } else {
                applyError(state, kind)
            }
        }
    }

    private fun RpcResult<*>.isForbiddenFailure(): Boolean = when (this) {
        is RpcResult.Unauthorized -> true
        is RpcResult.TerminalError ->
            errorCode.contains("42501") || message.contains("42501", ignoreCase = true) ||
                message.contains("admin privileges required", ignoreCase = true)
        else -> false
    }

    private fun RpcResult<*>.toErrorKind(): AdminErrorKind = when (this) {
        is RpcResult.RateLimited -> AdminErrorKind.RateLimited
        is RpcResult.TransientFailure -> AdminErrorKind.Server
        is RpcResult.TerminalError -> AdminErrorKind.Server
        else -> AdminErrorKind.Unknown
    }

    private companion object {
        const val TAG = "AdminViewModel"
    }
}
