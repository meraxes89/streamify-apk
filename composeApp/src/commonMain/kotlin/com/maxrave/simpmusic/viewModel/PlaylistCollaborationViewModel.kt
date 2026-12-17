package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.simpmusic.utils.PlaylistJoinDeepLink
import com.streamify.supabase.v5.PlaneGActivityEntryDto
import com.streamify.supabase.v5.PlaneGCollaboratorCandidateDto
import com.streamify.supabase.v5.PlaneGDeletedPlaylistDto
import com.streamify.supabase.v5.PlaneGInvitePreviewCardDto
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGPendingInviteDto
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.playlist.CollabFeatureFlags
import com.streamify.sync.playlist.PlaylistSyncAccessState
import com.streamify.sync.playlist.PlaylistSyncEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8
import kotlin.random.Random

data class AddedByUi(
    val userId: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

data class PlaylistCollabUiState(
    val playlistSyncId: String? = null,
    val role: String = "owner",
    val isCollaborative: Boolean = false,
    val memberCount: Int = 1,
    val members: List<PlaneGMemberDto> = emptyList(),
    val accessState: PlaylistSyncAccessState = PlaylistSyncAccessState.ACTIVE,
    val deadLetterCount: Int = 0,
    val isSyncing: Boolean = false,
    val generatedInviteUrl: String? = null,
    val previewCard: PlaneGInvitePreviewCardDto? = null,
    val previewPlaylistId: String? = null,
    val previewError: String? = null,
    val pendingJoinStash: PlaylistJoinDeepLink? = null,
    val statusMessage: String? = null,
    val activityEntries: List<PlaneGActivityEntryDto> = emptyList(),
    val activityHasMore: Boolean = false,
    val activityNextBeforeSeq: Long? = null,
    val isLoadingActivity: Boolean = false,
    val candidates: List<PlaneGCollaboratorCandidateDto> = emptyList(),
    val invitedUserIds: Set<String> = emptySet(),
    val pendingInvites: List<PlaneGPendingInviteDto> = emptyList(),
    val trashedPlaylists: List<PlaneGDeletedPlaylistDto> = emptyList(),
    val reportSubmitted: Boolean = false,
    val inFlightActions: Set<String> = emptySet(),
) {
    val canEditTracks: Boolean
        get() = role == "owner" || role == "editor"

    val canEditMeta: Boolean
        get() = role == "owner"

    val canManageMembers: Boolean
        get() = role == "owner"

    val show50EditorWarning: Boolean
        get() = memberCount > 50

    val isAcceptingInvite: Boolean
        get() = inFlightActions.any { it.startsWith("accept_invite:") }

    fun canRemoveMember(member: PlaneGMemberDto): Boolean =
        canManageMembers && member.role != "owner"

    fun canChangeMemberRole(member: PlaneGMemberDto): Boolean =
        canManageMembers && member.role != "owner"
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class PlaylistCollaborationViewModel(
    private val client: PlaneGPlaylistClient,
    private val syncEngine: PlaylistSyncEngine,
) : ViewModel() {
    private val _uiState = MutableStateFlow(PlaylistCollabUiState())
    val uiState: StateFlow<PlaylistCollabUiState> = _uiState.asStateFlow()

    private val _addedByMap = MutableStateFlow<Map<String, AddedByUi>>(emptyMap())
    val addedByMap: StateFlow<Map<String, AddedByUi>> = _addedByMap.asStateFlow()

    private var observeJob: Job? = null
    private var refreshJob: Job? = null
    private val searchQueryFlow = MutableStateFlow("" to "")

    init {
        viewModelScope.launch {
            searchQueryFlow
                .debounce(300L)
                .flatMapLatest { (playlistSyncId, rawQuery) ->
                    val trimmed = rawQuery.trim()
                    if (playlistSyncId.isBlank() || trimmed.length < 2) {
                        flowOf(emptyList())
                    } else {
                        flow {
                            val res = client.searchCollaboratorCandidates(playlistSyncId, trimmed)
                            if (res is RpcResult.Ok && res.data.status == "OK") {
                                emit(res.data.candidates)
                            } else {
                                emit(emptyList())
                            }
                        }
                    }
                }.collectLatest { results ->
                    _uiState.update { it.copy(candidates = results) }
                }
        }
    }

    private fun runGuardedAction(
        actionKey: String,
        block: suspend () -> Unit,
    ) {
        var acquired = false
        _uiState.update { state ->
            acquired = false
            if (actionKey in state.inFlightActions) {
                state
            } else {
                acquired = true
                state.copy(inFlightActions = state.inFlightActions + actionKey)
            }
        }
        if (!acquired) return
        viewModelScope.launch {
            try {
                block()
            } finally {
                _uiState.update { it.copy(inFlightActions = it.inFlightActions - actionKey) }
            }
        }
    }

    fun isCollabAvailable(): Boolean = CollabFeatureFlags.isCollabAvailable()

    fun observeLocalCollabState(playlistSyncId: String) {
        if (!isCollabAvailable()) return
        if (observeJob?.isActive == true && _uiState.value.playlistSyncId == playlistSyncId) return
        observeJob?.cancel()
        _uiState.update { it.copy(playlistSyncId = playlistSyncId) }
        observeJob =
            viewModelScope.launch {
                syncEngine.observeCollabState(playlistSyncId).collectLatest { localState ->
                    if (localState != null) {
                        _uiState.update {
                            it.copy(
                                role = localState.role,
                                isCollaborative = localState.isCollaborative,
                                memberCount = localState.memberCount,
                                members = localState.members,
                                accessState = localState.accessState,
                                deadLetterCount = localState.deadLetterCount,
                            )
                        }
                    }
                }
            }
    }

    fun refreshPlaylist(playlistSyncId: String) {
        if (!isCollabAvailable()) return
        if (refreshJob?.isActive == true) return
        observeLocalCollabState(playlistSyncId)
        refreshJob =
            viewModelScope.launch {
                _uiState.update { it.copy(isSyncing = true) }
                try {
                    syncEngine.pushPendingForPlaylist(playlistSyncId)
                    syncEngine.syncPlaylist(playlistSyncId)
                } finally {
                    _uiState.update { it.copy(isSyncing = false) }
                }
            }
    }

    fun loadPlaylistCollabState(playlistSyncId: String) {
        if (!isCollabAvailable()) return
        observeLocalCollabState(playlistSyncId)
        viewModelScope.launch {
            _uiState.update { it.copy(playlistSyncId = playlistSyncId, isSyncing = true) }
            when (val res = client.pullPlaylistSnapshot(playlistSyncId)) {
                is RpcResult.Ok -> {
                    val data = res.data
                    if (data.status == "ACCESS_REVOKED") {
                        _uiState.update {
                            it.copy(
                                isSyncing = false,
                                accessState = PlaylistSyncAccessState.REVOKED,
                            )
                        }
                        return@launch
                    }
                    val pl = data.playlist
                    val memberById =
                        buildMap {
                            if (pl != null) {
                                put(
                                    pl.ownerId,
                                    AddedByUi(
                                        userId = pl.ownerId,
                                        displayName = pl.ownerDisplayName ?: "Owner",
                                        avatarUrl = pl.ownerAvatarUrl,
                                    ),
                                )
                            }
                            data.members.forEach { m ->
                                put(
                                    m.userId,
                                    AddedByUi(
                                        userId = m.userId,
                                        displayName = m.displayName ?: "Member",
                                        avatarUrl = m.avatarUrl,
                                    ),
                                )
                            }
                        }
                    _addedByMap.value =
                        data.tracks.associate { trk ->
                            val adder = trk.addedBy?.let { memberById[it] } ?: AddedByUi(trk.addedBy ?: "", "Member")
                            trk.trackId to adder
                        }
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            role = data.role ?: it.role,
                            isCollaborative = pl?.isCollaborative ?: false,
                            memberCount = pl?.memberCount ?: 1,
                            members = data.members,
                            accessState =
                                if (pl?.deleted == true) {
                                    PlaylistSyncAccessState.TRASHED
                                } else {
                                    PlaylistSyncAccessState.ACTIVE
                                },
                        )
                    }
                }
                else -> _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun createInviteLink(
        playlistSyncId: String,
        role: String = "editor",
        ttlDays: Int = 7,
        maxUses: Int? = null,
    ) {
        if (!isCollabAvailable()) return
        val rawToken = generateRawInviteToken()
        val tokenHash = sha256Hex(rawToken)
        runGuardedAction("create_invite:$role") {
            when (val res = client.createPlaylistInvite(playlistSyncId, role, ttlDays, maxUses, tokenHash)) {
                is RpcResult.Ok -> {
                    if (res.data.status == "OK") {
                        _uiState.update {
                            it.copy(
                                generatedInviteUrl = "https://simpmusic.org/app/join/$playlistSyncId#t=$rawToken",
                                isCollaborative = true,
                            )
                        }
                    } else {
                        _uiState.update { it.copy(statusMessage = res.data.status) }
                    }
                }
                else -> _uiState.update { it.copy(statusMessage = "INVITE_FAILED") }
            }
        }
    }

    fun handleIncomingJoinLink(
        deepLink: PlaylistJoinDeepLink,
        isAuthenticated: Boolean,
    ) {
        if (!isAuthenticated) {
            _uiState.update { it.copy(pendingJoinStash = deepLink) }
            return
        }
        _uiState.update { it.copy(pendingJoinStash = null) }
        previewInvite(deepLink)
    }

    fun resumePendingJoinIfSignedIn(isAuthenticated: Boolean) {
        val stashed = _uiState.value.pendingJoinStash ?: return
        if (isAuthenticated) {
            handleIncomingJoinLink(stashed, isAuthenticated = true)
        }
    }

    fun previewInvite(deepLink: PlaylistJoinDeepLink) {
        val tokenHash = sha256Hex(deepLink.rawToken)
        viewModelScope.launch {
            when (val res = client.previewPlaylistInvite(tokenHash)) {
                is RpcResult.Ok -> {
                    if (res.data.status == "OK" && res.data.preview != null) {
                        _uiState.update {
                            it.copy(
                                previewCard = res.data.preview,
                                previewPlaylistId = res.data.playlistId ?: deepLink.playlistId,
                                previewError = null,
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                previewCard = null,
                                previewPlaylistId = res.data.playlistId,
                                previewError = res.data.status,
                            )
                        }
                    }
                }
                else -> _uiState.update { it.copy(previewError = "PREVIEW_FAILED") }
            }
        }
    }

    fun acceptInvite(
        deepLink: PlaylistJoinDeepLink,
        onJoined: (String) -> Unit = {},
    ) {
        val tokenHash = sha256Hex(deepLink.rawToken)
        runGuardedAction("accept_invite:${deepLink.playlistId}") {
            when (val res = client.acceptPlaylistInvite(tokenHash)) {
                is RpcResult.Ok -> {
                    val plId = res.data.playlistId
                    if (res.data.status == "OK" && plId != null) {
                        syncEngine.syncPlaylist(plId)
                        _uiState.update { it.copy(previewCard = null, previewPlaylistId = null, previewError = null) }
                        onJoined(plId)
                    } else {
                        _uiState.update { it.copy(previewError = res.data.status) }
                    }
                }
                else -> _uiState.update { it.copy(previewError = "ACCEPT_FAILED") }
            }
        }
    }

    fun dismissPreview() {
        _uiState.update { it.copy(previewCard = null, previewPlaylistId = null, previewError = null) }
    }

    fun setMemberRole(
        playlistSyncId: String,
        targetUserId: String,
        role: String,
    ) {
        runGuardedAction("set_role:$targetUserId") {
            when (val res = client.setMemberRole(playlistSyncId, targetUserId, role)) {
                is RpcResult.Ok -> {
                    if (res.data.status == "OK") {
                        loadPlaylistCollabState(playlistSyncId)
                    } else {
                        _uiState.update { it.copy(statusMessage = res.data.status) }
                    }
                }
                else -> _uiState.update { it.copy(statusMessage = "ROLE_UPDATE_FAILED") }
            }
        }
    }

    fun removeMember(
        playlistSyncId: String,
        targetUserId: String,
        removeTracks: Boolean,
    ) {
        runGuardedAction("remove_member:$targetUserId") {
            when (val res = client.removeMember(playlistSyncId, targetUserId, removeTracks)) {
                is RpcResult.Ok -> {
                    if (res.data.status == "OK") {
                        loadPlaylistCollabState(playlistSyncId)
                    } else {
                        _uiState.update { it.copy(statusMessage = res.data.status) }
                    }
                }
                else -> _uiState.update { it.copy(statusMessage = "REMOVE_MEMBER_FAILED") }
            }
        }
    }

    fun leavePlaylist(
        playlistSyncId: String,
        onLeft: () -> Unit = {},
    ) {
        runGuardedAction("leave:$playlistSyncId") {
            when (val res = client.leavePlaylist(playlistSyncId)) {
                is RpcResult.Ok -> {
                    if (res.data.status == "OK") {
                        syncEngine.discardRevokedPlaylist(playlistSyncId)
                        onLeft()
                    } else {
                        _uiState.update { it.copy(statusMessage = res.data.status) }
                    }
                }
                else -> _uiState.update { it.copy(statusMessage = "LEAVE_FAILED") }
            }
        }
    }

    fun keepCopyOfRevoked(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            if (syncEngine.keepCopyOfRevokedPlaylist(revokedSyncId, newSyncId, newOwnerId, newTitle)) {
                _uiState.update { it.copy(accessState = PlaylistSyncAccessState.ACTIVE, deadLetterCount = 0) }
                onDone()
            }
        }
    }

    fun discardRevoked(
        revokedSyncId: String,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            syncEngine.discardRevokedPlaylist(revokedSyncId)
            _uiState.update { it.copy(accessState = PlaylistSyncAccessState.ACTIVE, deadLetterCount = 0) }
            onDone()
        }
    }

    fun loadActivity(
        playlistSyncId: String,
        reset: Boolean = true,
    ) {
        if (!isCollabAvailable()) return
        viewModelScope.launch {
            val beforeSeq = if (reset) null else _uiState.value.activityNextBeforeSeq
            _uiState.update { it.copy(isLoadingActivity = true) }
            when (val res = client.pullPlaylistActivity(playlistSyncId, beforeSeq = beforeSeq)) {
                is RpcResult.Ok -> {
                    val data = res.data
                    if (data.status == "OK") {
                        _uiState.update { state ->
                            val merged = if (reset) data.entries else state.activityEntries + data.entries
                            state.copy(
                                activityEntries = merged,
                                activityHasMore = data.hasMore,
                                activityNextBeforeSeq = data.nextBeforeSeq?.toLongOrNull(),
                                isLoadingActivity = false,
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isLoadingActivity = false) }
                    }
                }
                else -> _uiState.update { it.copy(isLoadingActivity = false) }
            }
        }
    }

    fun searchCandidates(
        playlistSyncId: String,
        query: String,
    ) {
        if (!isCollabAvailable()) return
        if (query.trim().length < 2) {
            _uiState.update { it.copy(candidates = emptyList()) }
        }
        searchQueryFlow.value = playlistSyncId to query
    }

    fun inviteCandidate(
        playlistSyncId: String,
        inviteeUserId: String,
        role: String = "editor",
    ) {
        if (!isCollabAvailable()) return
        runGuardedAction("invite:$inviteeUserId") {
            val res = client.createTargetedPlaylistInvite(playlistSyncId, inviteeUserId, role)
            if (res is RpcResult.Ok && (res.data.status == "OK" || res.data.status == "ALREADY_INVITED")) {
                _uiState.update { it.copy(invitedUserIds = it.invitedUserIds + inviteeUserId) }
            } else {
                _uiState.update { it.copy(statusMessage = "INVITE_FAILED") }
            }
        }
    }

    fun loadPendingInvites() {
        if (!isCollabAvailable()) return
        viewModelScope.launch {
            val res = client.getMyPlaylistInvites()
            if (res is RpcResult.Ok && res.data.status == "OK") {
                _uiState.update { it.copy(pendingInvites = res.data.invites) }
            }
        }
    }

    fun acceptTargetedInvite(
        inviteId: String,
        onJoined: (playlistId: String) -> Unit = {},
    ) {
        if (!isCollabAvailable()) return
        runGuardedAction("accept_targeted:$inviteId") {
            val res = client.acceptTargetedPlaylistInvite(inviteId)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                val plId = res.data.playlistId ?: return@runGuardedAction
                syncEngine.syncPlaylist(plId)
                _uiState.update { state ->
                    state.copy(pendingInvites = state.pendingInvites.filterNot { it.inviteId == inviteId })
                }
                onJoined(plId)
            } else {
                _uiState.update { it.copy(statusMessage = "ACCEPT_FAILED") }
            }
        }
    }

    fun declineTargetedInvite(inviteId: String) {
        if (!isCollabAvailable()) return
        runGuardedAction("decline_targeted:$inviteId") {
            val res = client.declinePlaylistInvite(inviteId)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                _uiState.update { state ->
                    state.copy(pendingInvites = state.pendingInvites.filterNot { it.inviteId == inviteId })
                }
            } else {
                _uiState.update { it.copy(statusMessage = "DECLINE_FAILED") }
            }
        }
    }

    fun loadTrashedPlaylists() {
        if (!isCollabAvailable()) return
        viewModelScope.launch {
            val res = client.getDeletedCollaborativePlaylists()
            if (res is RpcResult.Ok && res.data.status == "OK") {
                _uiState.update { it.copy(trashedPlaylists = res.data.playlists) }
            }
        }
    }

    fun restoreTrashedPlaylist(
        playlistSyncId: String,
        onRestored: () -> Unit = {},
    ) {
        if (!isCollabAvailable()) return
        runGuardedAction("restore:$playlistSyncId") {
            val res = client.restorePlaylist(playlistSyncId)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                syncEngine.syncPlaylist(playlistSyncId)
                _uiState.update { state ->
                    state.copy(trashedPlaylists = state.trashedPlaylists.filterNot { it.playlistId == playlistSyncId })
                }
                onRestored()
            } else {
                _uiState.update { it.copy(statusMessage = "RESTORE_FAILED") }
            }
        }
    }

    fun reportPlaylist(
        playlistSyncId: String,
        reason: String,
        details: String? = null,
    ) {
        if (!isCollabAvailable()) return
        runGuardedAction("report:$playlistSyncId") {
            val res = client.reportPlaylist(playlistSyncId, reason, details)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                _uiState.update { it.copy(reportSubmitted = true) }
            } else {
                _uiState.update { it.copy(statusMessage = "REPORT_FAILED") }
            }
        }
    }

    fun clearReportStatus() {
        _uiState.update { it.copy(reportSubmitted = false) }
    }

    companion object {
        internal fun sha256Hex(rawToken: String): String = rawToken.encodeUtf8().sha256().hex()

        internal fun generateRawInviteToken(): String {
            val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_"
            return buildString(43) {
                repeat(43) {
                    append(alphabet[Random.nextInt(alphabet.length)])
                }
            }
        }
    }
}
