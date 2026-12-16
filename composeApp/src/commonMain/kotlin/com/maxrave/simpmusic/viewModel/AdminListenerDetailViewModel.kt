package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.viewModelScope
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.supabase.AdminAuditLogEntryDto
import com.streamify.supabase.SupabaseAdminClient
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.AdminListenerActivityResponseDto
import com.streamify.supabase.v5.AdminListenerDeviceDto
import com.streamify.supabase.v5.AdminListenerHistoryRowDto
import com.streamify.supabase.v5.AdminListenerLibraryResponseDto
import com.streamify.supabase.v5.AdminListenerPresenceResponseDto
import com.streamify.supabase.v5.AdminListenerTopResponseDto
import com.streamify.supabase.v5.PlaneFCompanionClient
import com.streamify.supabase.v5.RpcResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

data class AdminListenerHistoryContent(
    val items: List<AdminListenerHistoryRowDto>,
    val totalCount: Long,
)

data class AdminListenerDetailUiState(
    val forbidden: Boolean = false,
    val userId: String = "",
    val profile: AdminSectionState<UserProfile> = AdminSectionState.Loading,
    val profileNotFound: Boolean = false,
    val isSelf: Boolean = false,
    val activity: AdminSectionState<AdminListenerActivityResponseDto> = AdminSectionState.Loading,
    val activityWindowDays: Int = DEFAULT_ACTIVITY_WINDOW_DAYS,
    val history: AdminSectionState<AdminListenerHistoryContent> = AdminSectionState.Loading,
    val historyLoadingMore: Boolean = false,
    val historyLoadMoreFailed: Boolean = false,
    val top: AdminSectionState<AdminListenerTopResponseDto> = AdminSectionState.Loading,
    val topWindowDays: Int = DEFAULT_TOP_WINDOW_DAYS,
    val library: AdminSectionState<AdminListenerLibraryResponseDto> = AdminSectionState.Loading,
    val presence: AdminSectionState<AdminListenerPresenceResponseDto> = AdminSectionState.Loading,
    val auditTrail: AdminSectionState<List<AdminAuditLogEntryDto>> = AdminSectionState.Loading,
    val devices: AdminSectionState<List<AdminListenerDeviceDto>> = AdminSectionState.Loading,
    val showAllDevices: Boolean = false,
    val pendingRoleChange: PendingRoleChange? = null,
    val roleActionInFlight: Boolean = false,
    val isRefreshing: Boolean = false,
) {
    companion object {
        const val DEVICES_PREVIEW_COUNT: Int = 5
        const val DEFAULT_ACTIVITY_WINDOW_DAYS: Int = 30
        const val DEFAULT_TOP_WINDOW_DAYS: Int = 30
        const val TOP_TRACKS_LIMIT: Int = 10
        const val HISTORY_PAGE_SIZE: Int = 50
        val ACTIVITY_WINDOW_OPTIONS: List<Int> = listOf(7, 30, 90)
    }
}

/**
 * State holder for the full-screen listener profile (Admin Command Center).
 *
 * Seeded via [updateUserId] from the route argument (AlbumViewModel pattern),
 * so the destination survives process death without passing a profile object.
 * The entry gate mirrors AdminViewModel: a non-admin lands on the forbidden
 * state with zero data calls, and a server 42501 maps to the same state.
 * Profile and devices load independently; a failed refresh keeps the last
 * good data marked stale instead of blanking.
 */
class AdminListenerDetailViewModel(
    private val planeF: PlaneFCompanionClient,
    private val isAdminProvider: () -> Boolean = { SupabaseClient.isAdmin },
    private val profileLoader: suspend (userId: String) -> Result<UserProfile?> =
        { userId -> SupabaseAdminClient.getUserById(userId) },
    private val roleSetter: suspend (userId: String, isAdmin: Boolean) -> Result<Boolean> =
        { userId, isAdmin -> SupabaseAdminClient.setUserAdminRole(userId, isAdmin) },
    private val auditLoader: suspend (userId: String) -> Result<List<AdminAuditLogEntryDto>> =
        { userId -> SupabaseAdminClient.getAuditTrailForUser(userId) },
    private val auditLogger: suspend (action: String, targetId: String) -> Unit =
        { action, targetId -> planeF.logAdminAction(action, targetId) },
    private val currentUserIdProvider: () -> String? = { SupabaseClient.currentUser.value?.id },
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(AdminListenerDetailUiState())
    val uiState: StateFlow<AdminListenerDetailUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<AdminEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AdminEvent> = _events.asSharedFlow()

    fun updateUserId(userId: String) {
        if (userId == _uiState.value.userId && userId.isNotEmpty() && !_uiState.value.forbidden) return
        _uiState.update {
            it.copy(
                userId = userId,
                forbidden = false,
                isSelf = false,
                profile = AdminSectionState.Loading,
                profileNotFound = false,
                activity = AdminSectionState.Loading,
                history = AdminSectionState.Loading,
                historyLoadingMore = false,
                historyLoadMoreFailed = false,
                top = AdminSectionState.Loading,
                library = AdminSectionState.Loading,
                presence = AdminSectionState.Loading,
                auditTrail = AdminSectionState.Loading,
                devices = AdminSectionState.Loading,
                showAllDevices = false,
                pendingRoleChange = null,
            )
        }
        if (!isAdminProvider()) {
            _uiState.update { it.copy(forbidden = true) }
            return
        }
        viewModelScope.launch { loadProfile(userId) }
        viewModelScope.launch { loadActivity(userId, _uiState.value.activityWindowDays) }
        viewModelScope.launch { loadHistory(userId, offset = 0, append = false) }
        viewModelScope.launch { loadTop(userId, _uiState.value.topWindowDays) }
        viewModelScope.launch { loadLibrary(userId) }
        viewModelScope.launch { loadPresence(userId) }
        viewModelScope.launch { loadAuditTrail(userId) }
        viewModelScope.launch { loadDevices(userId) }
        // Viewing a listener is itself an auditable admin action; best-effort
        // and never allowed to block or fail the screen.
        viewModelScope.launch {
            try {
                auditLogger("listener_profile_viewed", userId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Profile view audit log failed", e)
            }
        }
    }

    fun refresh() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty() || state.isRefreshing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                loadProfile(state.userId)
                loadActivity(state.userId, state.activityWindowDays)
                loadHistory(state.userId, offset = 0, append = false)
                loadTop(state.userId, state.topWindowDays)
                loadLibrary(state.userId)
                loadPresence(state.userId)
                loadAuditTrail(state.userId)
                loadDevices(state.userId)
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun retryProfile() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadProfile(state.userId) }
    }

    fun retryDevices() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadDevices(state.userId) }
    }

    fun setActivityWindowDays(days: Int) {
        if (days == _uiState.value.activityWindowDays && _uiState.value.activity is AdminSectionState.Content) {
            return
        }
        _uiState.update { it.copy(activityWindowDays = days) }
        val userId = _uiState.value.userId
        if (userId.isEmpty() || _uiState.value.forbidden) return
        viewModelScope.launch { loadActivity(userId, days) }
    }

    fun retryActivity() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadActivity(state.userId, state.activityWindowDays) }
    }

    fun retryHistory() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadHistory(state.userId, offset = 0, append = false) }
    }

    fun loadMoreHistory() {
        val current = _uiState.value
        val content = current.history as? AdminSectionState.Content ?: return
        if (current.historyLoadingMore || content.data.items.size >= content.data.totalCount) return
        _uiState.update { it.copy(historyLoadingMore = true, historyLoadMoreFailed = false) }
        viewModelScope.launch {
            loadHistory(current.userId, offset = content.data.items.size, append = true)
        }
    }

    fun setTopWindowDays(days: Int) {
        if (days == _uiState.value.topWindowDays && _uiState.value.top is AdminSectionState.Content) {
            return
        }
        _uiState.update { it.copy(topWindowDays = days) }
        val userId = _uiState.value.userId
        if (userId.isEmpty() || _uiState.value.forbidden) return
        viewModelScope.launch { loadTop(userId, days) }
    }

    fun retryTop() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadTop(state.userId, state.topWindowDays) }
    }

    fun retryLibrary() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadLibrary(state.userId) }
    }

    fun retryPresence() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadPresence(state.userId) }
    }

    fun retryAuditTrail() {
        val state = _uiState.value
        if (state.forbidden || state.userId.isEmpty()) return
        viewModelScope.launch { loadAuditTrail(state.userId) }
    }

    fun setShowAllDevices(showAll: Boolean) {
        _uiState.update { it.copy(showAllDevices = showAll) }
    }

    fun requestRoleChange(newIsAdmin: Boolean) {
        val user = (_uiState.value.profile as? AdminSectionState.Content)?.data ?: return
        // Self-demotion is blocked here as well as in the UI and server-side.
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
                    next.copy(profile = flipAdminInProfile(next.profile, pending.user.id, pending.newIsAdmin))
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
                    next.copy(profile = flipAdminInProfile(next.profile, userId, false))
                } else {
                    next
                }
            }
            _events.tryEmit(
                if (updated) AdminEvent.RoleRemoved(name = name) else AdminEvent.RoleChangeFailed(name = name),
            )
        }
    }

    private fun flipAdminInProfile(
        profile: AdminSectionState<UserProfile>,
        userId: String,
        newIsAdmin: Boolean,
    ): AdminSectionState<UserProfile> {
        val content = profile as? AdminSectionState.Content ?: return profile
        if (content.data.id != userId) return profile
        return content.copy(data = content.data.copy(isAdmin = newIsAdmin))
    }

    private suspend fun loadProfile(userId: String) {
        val mark = TimeSource.Monotonic.markNow()
        val result = try {
            profileLoader(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Profile load failed", e)
            Result.failure(e)
        }
        if (_uiState.value.userId != userId) return
        result.fold(
            onSuccess = { user ->
                _uiState.update { state ->
                    if (user == null) {
                        state.copy(profileNotFound = true, profile = AdminSectionState.Loading)
                    } else {
                        state.copy(
                            profileNotFound = false,
                            isSelf = user.id == currentUserIdProvider(),
                            profile = AdminSectionState.Content(
                                data = user,
                                requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                            ),
                        )
                    }
                }
            },
            onFailure = { error ->
                if (error.message?.contains("Admin privileges required", ignoreCase = true) == true) {
                    _uiState.update { it.copy(forbidden = true) }
                    return@fold
                }
                val kind = error.toDetailErrorKind()
                _uiState.update { state ->
                    val current = state.profile
                    if (current is AdminSectionState.Content) {
                        state.copy(profile = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(profile = AdminSectionState.Error(kind), profileNotFound = false)
                    }
                }
            },
        )
    }

    private suspend fun loadDevices(userId: String) {
        val mark = TimeSource.Monotonic.markNow()
        try {
            when (val result = planeF.getAdminListenerDevices(userId)) {
                is RpcResult.Ok -> {
                    if (_uiState.value.userId != userId) return
                    _uiState.update {
                        it.copy(
                            devices = AdminSectionState.Content(
                                data = result.data.devices,
                                requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                            ),
                        )
                    }
                }
                else -> {
                    if (_uiState.value.userId != userId) return
                    if (result.isForbiddenFailure()) {
                        _uiState.update { it.copy(forbidden = true) }
                        return
                    }
                    val kind = result.toErrorKind()
                    _uiState.update { state ->
                        val current = state.devices
                        if (current is AdminSectionState.Content) {
                            state.copy(devices = current.copy(isStaleRefresh = true))
                        } else {
                            state.copy(devices = AdminSectionState.Error(kind))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Listener devices load failed", e)
            if (_uiState.value.userId == userId) {
                _uiState.update { state ->
                    val current = state.devices
                    if (current is AdminSectionState.Content) {
                        state.copy(devices = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(devices = AdminSectionState.Error(AdminErrorKind.Offline))
                    }
                }
            }
        }
    }

    private suspend fun loadActivity(userId: String, windowDays: Int) {
        val mark = TimeSource.Monotonic.markNow()
        try {
            when (val result = planeF.getAdminListenerActivity(userId, windowDays)) {
                is RpcResult.Ok -> {
                    if (_uiState.value.userId != userId || _uiState.value.activityWindowDays != windowDays) return
                    _uiState.update {
                        it.copy(
                            activity = AdminSectionState.Content(
                                data = result.data,
                                requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                            ),
                        )
                    }
                }
                else -> {
                    if (_uiState.value.userId != userId || _uiState.value.activityWindowDays != windowDays) return
                    if (result.isForbiddenFailure()) {
                        _uiState.update { it.copy(forbidden = true) }
                        return
                    }
                    val kind = result.toErrorKind()
                    _uiState.update { state ->
                        val current = state.activity
                        if (current is AdminSectionState.Content) {
                            state.copy(activity = current.copy(isStaleRefresh = true))
                        } else {
                            state.copy(activity = AdminSectionState.Error(kind))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Activity load failed", e)
            if (_uiState.value.userId == userId) {
                _uiState.update { state ->
                    val current = state.activity
                    if (current is AdminSectionState.Content) {
                        state.copy(activity = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(activity = AdminSectionState.Error(AdminErrorKind.Offline))
                    }
                }
            }
        }
    }

    private suspend fun loadHistory(userId: String, offset: Int, append: Boolean) {
        try {
            when (val result = planeF.getAdminListenerHistory(userId, AdminListenerDetailUiState.HISTORY_PAGE_SIZE, offset)) {
                is RpcResult.Ok -> {
                    if (_uiState.value.userId != userId) return
                    _uiState.update { state ->
                        val previous = state.history as? AdminSectionState.Content
                        val merged = if (append && previous != null) {
                            (previous.data.items + result.data.items).distinctBy { it.clientEventId }
                        } else {
                            result.data.items
                        }
                        state.copy(
                            history = AdminSectionState.Content(
                                AdminListenerHistoryContent(items = merged, totalCount = result.data.totalCount),
                            ),
                            historyLoadingMore = false,
                            historyLoadMoreFailed = false,
                        )
                    }
                }
                else -> {
                    if (_uiState.value.userId != userId) return
                    if (result.isForbiddenFailure()) {
                        _uiState.update { it.copy(forbidden = true) }
                        return
                    }
                    applyHistoryFailure(append, result.toErrorKind())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "History load failed", e)
            if (_uiState.value.userId == userId) {
                applyHistoryFailure(append, AdminErrorKind.Offline)
            }
        }
    }

    private fun applyHistoryFailure(append: Boolean, kind: AdminErrorKind) {
        _uiState.update { state ->
            val previous = state.history as? AdminSectionState.Content
            when {
                append && previous != null ->
                    state.copy(historyLoadingMore = false, historyLoadMoreFailed = true)
                !append && previous != null ->
                    state.copy(historyLoadingMore = false, historyLoadMoreFailed = false)
                else ->
                    state.copy(
                        history = AdminSectionState.Error(kind),
                        historyLoadingMore = false,
                        historyLoadMoreFailed = false,
                    )
            }
        }
    }

    private sealed interface RpcSectionOutcome<out T> {
        data class Ok<T>(val data: T, val durationMs: Long) : RpcSectionOutcome<T>
        data object Forbidden : RpcSectionOutcome<Nothing>
        data class Failed(val kind: AdminErrorKind) : RpcSectionOutcome<Nothing>
    }

    private suspend fun <T> runRpcSection(fetch: suspend () -> RpcResult<T>): RpcSectionOutcome<T> {
        val mark = TimeSource.Monotonic.markNow()
        return try {
            when (val result = fetch()) {
                is RpcResult.Ok -> RpcSectionOutcome.Ok(result.data, mark.elapsedNow().inWholeMilliseconds)
                else ->
                    if (result.isForbiddenFailure()) {
                        RpcSectionOutcome.Forbidden
                    } else {
                        RpcSectionOutcome.Failed(result.toErrorKind())
                    }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Section load failed", e)
            RpcSectionOutcome.Failed(AdminErrorKind.Offline)
        }
    }

    private suspend fun loadTop(userId: String, windowDays: Int) {
        when (val outcome = runRpcSection {
            planeF.getAdminListenerTop(userId, AdminListenerDetailUiState.TOP_TRACKS_LIMIT, windowDays)
        }) {
            is RpcSectionOutcome.Ok -> {
                if (_uiState.value.userId != userId || _uiState.value.topWindowDays != windowDays) return
                _uiState.update {
                    it.copy(top = AdminSectionState.Content(outcome.data, outcome.durationMs))
                }
            }
            RpcSectionOutcome.Forbidden -> _uiState.update { it.copy(forbidden = true) }
            is RpcSectionOutcome.Failed -> {
                if (_uiState.value.userId != userId || _uiState.value.topWindowDays != windowDays) return
                _uiState.update { state ->
                    val current = state.top
                    if (current is AdminSectionState.Content) {
                        state.copy(top = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(top = AdminSectionState.Error(outcome.kind))
                    }
                }
            }
        }
    }

    private suspend fun loadLibrary(userId: String) {
        when (val outcome = runRpcSection { planeF.getAdminListenerLibrary(userId) }) {
            is RpcSectionOutcome.Ok -> {
                if (_uiState.value.userId != userId) return
                _uiState.update {
                    it.copy(library = AdminSectionState.Content(outcome.data, outcome.durationMs))
                }
            }
            RpcSectionOutcome.Forbidden -> _uiState.update { it.copy(forbidden = true) }
            is RpcSectionOutcome.Failed -> {
                if (_uiState.value.userId != userId) return
                _uiState.update { state ->
                    val current = state.library
                    if (current is AdminSectionState.Content) {
                        state.copy(library = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(library = AdminSectionState.Error(outcome.kind))
                    }
                }
            }
        }
    }

    private suspend fun loadPresence(userId: String) {
        when (val outcome = runRpcSection { planeF.getAdminListenerPresence(userId) }) {
            is RpcSectionOutcome.Ok -> {
                if (_uiState.value.userId != userId) return
                _uiState.update {
                    it.copy(presence = AdminSectionState.Content(outcome.data, outcome.durationMs))
                }
            }
            RpcSectionOutcome.Forbidden -> _uiState.update { it.copy(forbidden = true) }
            is RpcSectionOutcome.Failed -> {
                if (_uiState.value.userId != userId) return
                _uiState.update { state ->
                    val current = state.presence
                    if (current is AdminSectionState.Content) {
                        state.copy(presence = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(presence = AdminSectionState.Error(outcome.kind))
                    }
                }
            }
        }
    }

    private suspend fun loadAuditTrail(userId: String) {
        val mark = TimeSource.Monotonic.markNow()
        val result = try {
            auditLoader(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Audit trail load failed", e)
            Result.failure(e)
        }
        if (_uiState.value.userId != userId) return
        result.fold(
            onSuccess = { entries ->
                _uiState.update {
                    it.copy(
                        auditTrail = AdminSectionState.Content(
                            data = entries,
                            requestDurationMs = mark.elapsedNow().inWholeMilliseconds,
                        ),
                    )
                }
            },
            onFailure = { error ->
                if (error.message?.contains("Admin privileges required", ignoreCase = true) == true) {
                    _uiState.update { it.copy(forbidden = true) }
                    return@fold
                }
                val kind = error.toDetailErrorKind()
                _uiState.update { state ->
                    val current = state.auditTrail
                    if (current is AdminSectionState.Content) {
                        state.copy(auditTrail = current.copy(isStaleRefresh = true))
                    } else {
                        state.copy(auditTrail = AdminSectionState.Error(kind))
                    }
                }
            },
        )
    }

    private fun Throwable.toDetailErrorKind(): AdminErrorKind {
        val message = message.orEmpty()
        return when {
            message.contains("429") -> AdminErrorKind.RateLimited
            message.contains("HTTP 5") -> AdminErrorKind.Server
            message.startsWith("HTTP ") -> AdminErrorKind.Unknown
            else -> AdminErrorKind.Offline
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
        const val TAG = "AdminListenerDetailViewModel"
    }
}
