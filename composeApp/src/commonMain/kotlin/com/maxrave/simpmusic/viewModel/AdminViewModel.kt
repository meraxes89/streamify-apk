package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.viewModelScope
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.brain.api.BrainDiagnosticsSnapshot
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.affect.AffectDiagnosticsSnapshot
import com.streamify.sdui.SduiRuntimeConfig
import com.streamify.sdui.SduiScreenCoordinator
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsSnapshot
import com.streamify.supabase.AdminUsersPage
import com.streamify.supabase.SupabaseAdminClient
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.AdminDashboardStatsDto
import com.streamify.supabase.v5.AdminFleetOverviewResponseDto
import com.streamify.supabase.v5.AdminListenerDeviceDto
import com.streamify.supabase.v5.AdminTopTracksResponseDto
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.RpcResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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

data class ListenersContent(
    val users: List<UserProfile>,
    val totalCount: Long,
    val query: String,
)

data class PendingRoleChange(
    val user: UserProfile,
    val newIsAdmin: Boolean,
)

enum class DiagnosticAnnouncementKind {
    ForceStaticOn,
    ForceStaticOff,
    AffectOn,
    AffectOff,
    SduiCacheReset,
    SduiTriggersReset,
}

sealed interface AdminEvent {
    data class RolePromoted(val userId: String, val name: String) : AdminEvent
    data class RoleRemoved(val name: String) : AdminEvent
    data class RoleChangeFailed(val name: String) : AdminEvent
    data class DiagnosticAnnounced(val kind: DiagnosticAnnouncementKind) : AdminEvent
}

data class AdminUiState(
    val forbidden: Boolean = false,
    val overview: AdminSectionState<AdminDashboardStatsDto> = AdminSectionState.Loading,
    val fleetOverview: AdminSectionState<AdminFleetOverviewResponseDto> = AdminSectionState.Loading,
    val topTracks: AdminSectionState<AdminTopTracksResponseDto> = AdminSectionState.Loading,
    val topWindowDays: Int = DEFAULT_TOP_WINDOW_DAYS,
    val isRefreshing: Boolean = false,
    val listeners: AdminSectionState<ListenersContent> = AdminSectionState.Loading,
    val listenersQuery: String = "",
    val listenersLoadingMore: Boolean = false,
    val listenersLoadMoreFailed: Boolean = false,
    val detailUser: UserProfile? = null,
    val detailIsSelf: Boolean = false,
    val detailDevices: AdminSectionState<List<AdminListenerDeviceDto>> = AdminSectionState.Loading,
    val pendingRoleChange: PendingRoleChange? = null,
    val roleActionInFlight: Boolean = false,
    val sduiSnapshot: SduiDiagnosticsSnapshot? = null,
    val sduiActiveRuntimes: Int = 0,
    val sduiScreenEnabled: Map<String, Boolean> = emptyMap(),
    val brainDiagnostics: BrainDiagnosticsSnapshot? = null,
    val affectDiagnostics: AffectDiagnosticsSnapshot? = null,
    val forceStaticPolicyV1: Boolean = false,
    val affectEnabled: Boolean = false,
    val diagnosticsLoaded: Boolean = false,
) {
    companion object {
        const val DEFAULT_TOP_WINDOW_DAYS: Int = 7
        const val TOP_TRACKS_LIMIT: Int = 50
        const val LISTENERS_PAGE_SIZE: Int = 50
        const val LISTENERS_SEARCH_DEBOUNCE_MS: Long = 300L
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
    private val usersLoader: suspend (query: String, offset: Int, limit: Int) -> Result<AdminUsersPage> =
        { query, offset, limit -> SupabaseAdminClient.getUsersPage(query, offset, limit) },
    private val roleSetter: suspend (userId: String, isAdmin: Boolean) -> Result<Boolean> =
        { userId, isAdmin -> SupabaseAdminClient.setUserAdminRole(userId, isAdmin) },
    private val currentUserIdProvider: () -> String? = { SupabaseClient.currentUser.value?.id },
    private val homeBrain: HomeBrain? = null,
    private val sduiCollector: SduiDiagnosticsCollector? = null,
    private val sduiCoordinator: SduiScreenCoordinator? = null,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(AdminUiState())
    val uiState: StateFlow<AdminUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<AdminEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AdminEvent> = _events.asSharedFlow()

    private var listenersSearchJob: Job? = null
    private var detailDevicesJob: Job? = null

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
                loadFleetOverview()
                loadTopTracks(_uiState.value.topWindowDays)
                loadListeners(_uiState.value.listenersQuery, offset = 0, append = false)
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun retryOverview() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch {
            loadOverview()
            loadFleetOverview()
        }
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

    fun onListenersQueryChange(query: String) {
        _uiState.update { it.copy(listenersQuery = query, listenersLoadMoreFailed = false) }
        listenersSearchJob?.cancel()
        listenersSearchJob = viewModelScope.launch {
            delay(AdminUiState.LISTENERS_SEARCH_DEBOUNCE_MS)
            loadListeners(query, offset = 0, append = false)
        }
    }

    fun loadMoreListeners() {
        val current = _uiState.value
        val content = current.listeners as? AdminSectionState.Content ?: return
        if (current.listenersLoadingMore || content.data.users.size >= content.data.totalCount) return
        _uiState.update { it.copy(listenersLoadingMore = true, listenersLoadMoreFailed = false) }
        viewModelScope.launch {
            loadListeners(current.listenersQuery, offset = content.data.users.size, append = true)
        }
    }

    fun retryListeners() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch { loadListeners(_uiState.value.listenersQuery, offset = 0, append = false) }
    }

    fun openListenerDetail(user: UserProfile) {
        detailDevicesJob?.cancel()
        _uiState.update {
            it.copy(
                detailUser = user,
                detailIsSelf = user.id == currentUserIdProvider(),
                detailDevices = AdminSectionState.Loading,
            )
        }
        detailDevicesJob = viewModelScope.launch {
            loadListenerDevices(user.id)
        }
    }

    fun closeListenerDetail() {
        if (!_uiState.value.roleActionInFlight) {
            detailDevicesJob?.cancel()
            detailDevicesJob = null
            _uiState.update {
                it.copy(
                    detailUser = null,
                    detailIsSelf = false,
                    detailDevices = AdminSectionState.Loading,
                )
            }
        }
    }

    fun requestRoleChange(user: UserProfile, newIsAdmin: Boolean) {
        // Self-demotion is blocked here as well as in the UI (server guard lands with the audit migration).
        if (!newIsAdmin && user.id == currentUserIdProvider()) return
        _uiState.update { it.copy(pendingRoleChange = PendingRoleChange(user, newIsAdmin)) }
    }

    fun cancelRoleChange() {
        if (!_uiState.value.roleActionInFlight) {
            _uiState.update { it.copy(pendingRoleChange = null) }
        }
    }

    fun confirmRoleChange() {
        val pending = _uiState.value.pendingRoleChange ?: return
        if (_uiState.value.roleActionInFlight) return
        _uiState.update { it.copy(roleActionInFlight = true) }
        viewModelScope.launch {
            val updated = try {
                roleSetter(pending.user.id, pending.newIsAdmin).getOrDefault(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Role change failed", e)
                false
            }
            _uiState.update { state ->
                val next = state.copy(
                    pendingRoleChange = null,
                    roleActionInFlight = false,
                )
                if (updated) {
                    next.copy(
                        listeners = flipAdminInListeners(next.listeners, pending.user.id, pending.newIsAdmin),
                        detailUser = next.detailUser?.takeIf { it.id == pending.user.id }?.copy(isAdmin = pending.newIsAdmin)
                            ?: next.detailUser,
                    )
                } else {
                    next
                }
            }
            if (updated) {
                _events.tryEmit(
                    if (pending.newIsAdmin) {
                        AdminEvent.RolePromoted(userId = pending.user.id, name = pending.user.displayName)
                    } else {
                        AdminEvent.RoleRemoved(name = pending.user.displayName)
                    },
                )
            } else {
                _events.tryEmit(AdminEvent.RoleChangeFailed(name = pending.user.displayName))
            }
        }
    }

    /** Reverses a just-made promotion from the snackbar Undo; confirmed-free by design. */
    fun undoRoleChange(userId: String, name: String) {
        if (_uiState.value.roleActionInFlight) return
        _uiState.update { it.copy(roleActionInFlight = true) }
        viewModelScope.launch {
            val updated = try {
                roleSetter(userId, false).getOrDefault(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Undo role change failed", e)
                false
            }
            _uiState.update { state ->
                val next = state.copy(roleActionInFlight = false)
                if (updated) {
                    next.copy(
                        listeners = flipAdminInListeners(next.listeners, userId, false),
                        detailUser = next.detailUser?.takeIf { it.id == userId }?.copy(isAdmin = false)
                            ?: next.detailUser,
                    )
                } else {
                    next
                }
            }
            _events.tryEmit(
                if (updated) AdminEvent.RoleRemoved(name = name) else AdminEvent.RoleChangeFailed(name = name),
            )
        }
    }

    private fun flipAdminInListeners(
        listeners: AdminSectionState<ListenersContent>,
        userId: String,
        newIsAdmin: Boolean,
    ): AdminSectionState<ListenersContent> {
        val content = listeners as? AdminSectionState.Content ?: return listeners
        return content.copy(
            data = content.data.copy(
                users = content.data.users.map { user ->
                    if (user.id == userId) user.copy(isAdmin = newIsAdmin) else user
                },
            ),
        )
    }

    fun refreshDiagnostics() {
        if (_uiState.value.forbidden) return
        viewModelScope.launch {
            val snapshot = runCatchingCancellable { sduiCollector?.snapshot() }
            val brain = runCatchingCancellable { homeBrain?.brainDiagnostics() }
            val affect = runCatchingCancellable { homeBrain?.affectDiagnostics() }
            val config = homeBrain?.currentConfig()
            _uiState.update { state ->
                state.copy(
                    sduiSnapshot = snapshot,
                    sduiActiveRuntimes = sduiCoordinator?.activeRuntimeCount() ?: 0,
                    sduiScreenEnabled = SduiRuntimeConfig.SCREEN_SPECS.associate { spec ->
                        spec.screenId to (sduiCoordinator?.isScreenEnabled(spec.screenId) ?: true)
                    },
                    brainDiagnostics = brain,
                    affectDiagnostics = affect,
                    forceStaticPolicyV1 = brain?.forceStaticPolicyV1
                        ?: config?.adaptation?.forceStaticPolicyV1 ?: false,
                    affectEnabled = config?.affect?.let { it.psychologyWeight > 0.0 } ?: false,
                    diagnosticsLoaded = true,
                )
            }
        }
    }

    fun setSduiScreenEnabled(screenId: String, enabled: Boolean) {
        sduiCoordinator?.setScreenEnabled(screenId, enabled)
        _uiState.update { state ->
            state.copy(sduiScreenEnabled = state.sduiScreenEnabled + (screenId to enabled))
        }
    }

    fun resetSduiCache() {
        viewModelScope.launch {
            runCatchingCancellable { sduiCoordinator?.resetCache() }
            refreshDiagnostics()
            _events.tryEmit(AdminEvent.DiagnosticAnnounced(DiagnosticAnnouncementKind.SduiCacheReset))
        }
    }

    fun resetSduiTriggers() {
        viewModelScope.launch {
            runCatchingCancellable { sduiCoordinator?.resetTriggers() }
            refreshDiagnostics()
            _events.tryEmit(AdminEvent.DiagnosticAnnounced(DiagnosticAnnouncementKind.SduiTriggersReset))
        }
    }

    fun setForceStaticPolicyV1(enabled: Boolean) {
        homeBrain?.updateConfig { cfg ->
            cfg.copy(adaptation = cfg.adaptation.copy(forceStaticPolicyV1 = enabled))
        }
        _uiState.update { it.copy(forceStaticPolicyV1 = enabled) }
        _events.tryEmit(
            AdminEvent.DiagnosticAnnounced(
                if (enabled) DiagnosticAnnouncementKind.ForceStaticOn else DiagnosticAnnouncementKind.ForceStaticOff,
            ),
        )
    }

    fun setAffectEnabled(enabled: Boolean) {
        homeBrain?.updateConfig { cfg ->
            if (enabled) {
                cfg.copy(affect = cfg.affect.copy(psychologyWeight = cfg.affect.maxPsychologyWeight))
            } else {
                cfg.copy(affect = cfg.affect.copy(psychologyWeight = 0.0, moodAwareRankingEnabled = false))
            }
        }
        _uiState.update { it.copy(affectEnabled = enabled) }
        _events.tryEmit(
            AdminEvent.DiagnosticAnnounced(
                if (enabled) DiagnosticAnnouncementKind.AffectOn else DiagnosticAnnouncementKind.AffectOff,
            ),
        )
    }

    private suspend fun <T> runCatchingCancellable(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Diagnostics load failed", e)
        null
    }

    private suspend fun loadListeners(query: String, offset: Int, append: Boolean) {
        if (!append && _uiState.value.listeners !is AdminSectionState.Content) {
            _uiState.update { it.copy(listeners = AdminSectionState.Loading) }
        }
        val result = try {
            usersLoader(query, offset, AdminUiState.LISTENERS_PAGE_SIZE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Listeners load failed", e)
            Result.failure(e)
        }
        result.fold(
            onSuccess = { page ->
                _uiState.update { state ->
                    val previous = state.listeners as? AdminSectionState.Content
                    val merged = if (append && previous != null) {
                        previous.data.users + page.users
                    } else {
                        page.users
                    }
                    state.copy(
                        listeners = AdminSectionState.Content(
                            ListenersContent(users = merged, totalCount = page.totalCount, query = query),
                        ),
                        listenersLoadingMore = false,
                        listenersLoadMoreFailed = false,
                    )
                }
            },
            onFailure = { error ->
                if (error.message?.contains("Admin privileges required", ignoreCase = true) == true) {
                    _uiState.update { it.copy(forbidden = true) }
                    return@fold
                }
                val kind = error.toListenersErrorKind()
                _uiState.update { state ->
                    val previous = state.listeners as? AdminSectionState.Content
                    when {
                        append && previous != null ->
                            state.copy(listenersLoadingMore = false, listenersLoadMoreFailed = true)
                        !append && previous != null && previous.data.query == query ->
                            state.copy(listenersLoadMoreFailed = false)
                        else ->
                            state.copy(
                                listeners = AdminSectionState.Error(kind),
                                listenersLoadingMore = false,
                                listenersLoadMoreFailed = false,
                            )
                    }
                }
            },
        )
    }

    private fun Throwable.toListenersErrorKind(): AdminErrorKind {
        val message = message.orEmpty()
        return when {
            message.contains("429") -> AdminErrorKind.RateLimited
            message.contains("HTTP 5") -> AdminErrorKind.Server
            message.startsWith("HTTP ") -> AdminErrorKind.Unknown
            else -> AdminErrorKind.Offline
        }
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
                applyStale = { state, prev ->
                    @Suppress("UNCHECKED_CAST")
                    state.copy(
                        overview = (prev as AdminSectionState.Content<AdminDashboardStatsDto>).copy(isStaleRefresh = true),
                    )
                },
            )
        }
    }

    private suspend fun loadFleetOverview() {
        val mark = TimeSource.Monotonic.markNow()
        try {
            when (val result = planeF.getAdminFleetOverviewTyped()) {
                is RpcResult.Ok -> _uiState.update {
                    it.copy(
                        fleetOverview = AdminSectionState.Content(
                            data = result.data,
                            requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                        ),
                    )
                }
                else -> handleFailure(
                    result = result,
                    previous = _uiState.value.fleetOverview,
                    applyError = { state, kind -> state.copy(fleetOverview = AdminSectionState.Error(kind)) },
                    applyStale = { state, prev -> state.copy(fleetOverview = prev.copy(isStaleRefresh = true)) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Fleet overview load failed", e)
            applySectionError(
                previous = _uiState.value.fleetOverview,
                kind = AdminErrorKind.Offline,
                applyError = { state, kind -> state.copy(fleetOverview = AdminSectionState.Error(kind)) },
                applyStale = { state, prev ->
                    @Suppress("UNCHECKED_CAST")
                    state.copy(
                        fleetOverview = (prev as AdminSectionState.Content<AdminFleetOverviewResponseDto>).copy(isStaleRefresh = true),
                    )
                },
            )
        }
    }

    private suspend fun loadListenerDevices(userId: String) {
        val mark = TimeSource.Monotonic.markNow()
        try {
            when (val result = planeF.getAdminListenerDevices(userId)) {
                is RpcResult.Ok -> {
                    if (_uiState.value.detailUser?.id != userId) return
                    _uiState.update {
                        it.copy(
                            detailDevices = AdminSectionState.Content(
                                data = result.data.devices,
                                requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                            ),
                        )
                    }
                }
                else -> {
                    if (_uiState.value.detailUser?.id != userId) return
                    handleFailure<List<AdminListenerDeviceDto>>(
                        result = result,
                        previous = _uiState.value.detailDevices,
                        applyError = { state, kind -> state.copy(detailDevices = AdminSectionState.Error(kind)) },
                        applyStale = { state, prev -> state.copy(detailDevices = prev.copy(isStaleRefresh = true)) },
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Listener devices load failed", e)
            if (_uiState.value.detailUser?.id == userId) {
                _uiState.update { it.copy(detailDevices = AdminSectionState.Error(AdminErrorKind.Offline)) }
            }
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
                applyStale = { state, prev ->
                    @Suppress("UNCHECKED_CAST")
                    state.copy(
                        topTracks = (prev as AdminSectionState.Content<AdminTopTracksResponseDto>).copy(isStaleRefresh = true),
                    )
                },
            )
        }
    }

    private fun <T> handleFailure(
        result: RpcResult<*>,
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
