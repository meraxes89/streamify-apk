package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.simpmusic.utils.PlaylistJoinDeepLink
import com.maxrave.simpmusic.utils.buildBlendInviteUrl
import com.maxrave.simpmusic.utils.buildPlaylistJoinUrl
import com.streamify.blend.contract.BlendOverlayV1
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.TrackKey
import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.v5.BlendAcceptResponseDto
import com.streamify.supabase.v5.PlaneGActivityEntryDto
import com.streamify.supabase.v5.PlaneGCollaboratorCandidateDto
import com.streamify.supabase.v5.PlaneGDeletedPlaylistDto
import com.streamify.supabase.v5.PlaneGInvitePreviewCardDto
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGPendingInviteDto
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.blend.BlendAssemblyCoordinator
import com.streamify.sync.blend.BlendAssemblyOutcome
import com.streamify.sync.blend.BlendOverlayStore
import com.streamify.sync.playlist.CollabFeatureFlags
import com.streamify.sync.playlist.PlaylistSyncAccessState
import com.streamify.sync.playlist.PlaylistSyncEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.time.Clock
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

data class ContributorBadgeUi(
    val userId: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

data class AddedByUi(
    val contributors: List<ContributorBadgeUi>,
    val isBlendAttribution: Boolean = false,
) {
    constructor(
        userId: String,
        displayName: String,
        avatarUrl: String? = null,
    ) : this(
        contributors = listOf(ContributorBadgeUi(userId, displayName, avatarUrl)),
        isBlendAttribution = false,
    )

    val primary: ContributorBadgeUi? get() = contributors.firstOrNull()
    val userId: String get() = primary?.userId ?: ""
    val displayName: String get() = primary?.displayName ?: ""
    val avatarUrl: String? get() = primary?.avatarUrl
}

enum class BlendJoinStep {
    IDLE,
    SYNCING_TASTE,
    JOINING_INVITE,
    BLENDING_TASTES,
    FAILED,
}

data class BlendTrackWhyUi(
    val videoId: String,
    val title: String,
    val artistName: String,
    val contributors: List<ContributorBadgeUi>,
    val isMutualFavorite: Boolean,
)

sealed interface BlendInviteUiState {
    data object Idle : BlendInviteUiState

    data object MintingLink : BlendInviteUiState

    data class Ready(
        val webUrl: String,
        val playlistId: String? = null,
        val capsuleSyncingInBackground: Boolean = false,
    ) : BlendInviteUiState

    data class Error(
        val reason: String,
    ) : BlendInviteUiState
}

data class BlendCandidateInviteUiState(
    val playlistId: String? = null,
    val query: String = "",
    val candidates: List<PlaneGCollaboratorCandidateDto> = emptyList(),
    val isSearching: Boolean = false,
    val invitingUserIds: Set<String> = emptySet(),
    val invitedUserIds: Set<String> = emptySet(),
    val statusMessage: String? = null,
)

data class BlendScreenUiState(
    val isBlend: Boolean = false,
    val overlay: BlendOverlayV1? = null,
    val matchPct: Int? = null,
    val epochSeedHex: String? = null,
    val selectedMemberId: String? = null,
    val displayedMatchPct: Int? = null,
    val selectedPairSharedArtists: List<String> = emptyList(),
    val hiddenTrackIds: Set<String> = emptySet(),
    val pendingUndoVetoTrackId: String? = null,
    val showStoryModal: Boolean = false,
    val selectedTrackWhy: BlendTrackWhyUi? = null,
    val joinStep: BlendJoinStep = BlendJoinStep.IDLE,
    val joinError: String? = null,
    val memberDirectory: Map<String, ContributorBadgeUi> = emptyMap(),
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
    val previewPlaylistKind: String = "standard",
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
    private val blendClient: PlaneHBlendClient? = null,
    private val blendOverlayStore: BlendOverlayStore? = null,
    private val blendAssemblyCoordinator: BlendAssemblyCoordinator? = null,
    private val capsuleExportCoordinator: CapsuleExportCoordinator? = null,
    private val homeBrain: HomeBrain? = null,
    private val genericBlendInviteCache: GenericBlendInviteCache = InMemoryGenericBlendInviteCache(),
    private val currentUserIdProvider: () -> String? = { null },
) : ViewModel() {
    private val _uiState = MutableStateFlow(PlaylistCollabUiState())
    val uiState: StateFlow<PlaylistCollabUiState> = _uiState.asStateFlow()

    private val _addedByMap = MutableStateFlow<Map<String, AddedByUi>>(emptyMap())
    val addedByMap: StateFlow<Map<String, AddedByUi>> = _addedByMap.asStateFlow()

    private val _blendState = MutableStateFlow(BlendScreenUiState())
    val blendState: StateFlow<BlendScreenUiState> = _blendState.asStateFlow()

    private val _blendInviteState = MutableStateFlow<BlendInviteUiState>(BlendInviteUiState.Idle)
    val blendInviteState: StateFlow<BlendInviteUiState> = _blendInviteState.asStateFlow()

    private val _blendCandidateState = MutableStateFlow(BlendCandidateInviteUiState())
    val blendCandidateState: StateFlow<BlendCandidateInviteUiState> = _blendCandidateState.asStateFlow()

    private var observeJob: Job? = null
    private var blendObserveJob: Job? = null
    private var refreshJob: Job? = null
    private val pendingVetoJobs = mutableMapOf<String, Job>()
    private var joinBlendJob: Job? = null
    private val inFlightBlendInvites = mutableMapOf<String, Job>()
    private var cachedOwnerUserId: String? = null
    private var blendInviteSheetGeneration: Long = 0L
    private var lastTouchOpenedMsByPlaylist = mutableMapOf<String, Long>()
    private var latestMemberDirectory: Map<String, ContributorBadgeUi> = emptyMap()
    private var latestTrackAdders: Map<String, String?> = emptyMap()
    private val searchQueryFlow = MutableStateFlow("" to "")
    private val blendCandidateQueryFlow = MutableStateFlow("")
    private val overlayJson = Json { ignoreUnknownKeys = true }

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
        viewModelScope.launch {
            blendCandidateQueryFlow
                .debounce(250L)
                .flatMapLatest { rawQuery ->
                    val trimmed = rawQuery.trim()
                    val bClient = blendClient
                    if (bClient == null || trimmed.length < 2) {
                        _blendCandidateState.update { it.copy(isSearching = false) }
                        flowOf(emptyList())
                    } else {
                        flow {
                            _blendCandidateState.update { it.copy(isSearching = true, statusMessage = null) }
                            val res =
                                bClient.searchBlendInviteCandidates(
                                    playlistId = _blendCandidateState.value.playlistId,
                                    query = trimmed,
                                )
                            if (res is RpcResult.Ok && res.data.status == "OK") {
                                emit(res.data.candidates)
                            } else {
                                emit(emptyList())
                            }
                        }
                    }
                }.collectLatest { results ->
                    _blendCandidateState.update { it.copy(candidates = results, isSearching = false) }
                }
        }
    }

    private var loadPendingInvitesJob: Job? = null
    private var invitesVersion: Long = 0L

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
                        latestMemberDirectory =
                            buildMap {
                                val oid = localState.ownerId
                                if (!oid.isNullOrBlank()) {
                                    put(
                                        oid,
                                        ContributorBadgeUi(
                                            userId = oid,
                                            displayName = localState.ownerDisplayName ?: "Owner",
                                            avatarUrl = localState.ownerAvatarUrl,
                                        ),
                                    )
                                }
                                localState.members.forEach { m ->
                                    put(
                                        m.userId,
                                        ContributorBadgeUi(
                                            userId = m.userId,
                                            displayName = m.displayName ?: "Member",
                                            avatarUrl = m.avatarUrl,
                                        ),
                                    )
                                }
                            }
                        if (localState.trackAdders.isNotEmpty()) {
                            latestTrackAdders = localState.trackAdders
                        }
                        _blendState.update { it.copy(memberDirectory = latestMemberDirectory) }
                        _addedByMap.value =
                            buildAddedByMap(
                                trackPrimaryAdders = latestTrackAdders,
                                memberDirectory = latestMemberDirectory,
                                isBlend = _blendState.value.isBlend,
                                overlay = _blendState.value.overlay,
                            )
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
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort refresh; keep UI responsive without crashing viewModelScope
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
            try {
                syncEngine.syncPlaylist(playlistSyncId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Best-effort load; local observer continues to surface cached state
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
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
                                generatedInviteUrl = buildPlaylistJoinUrl(playlistSyncId, rawToken),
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
                                previewPlaylistKind = res.data.playlistKind,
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
        if (loadPendingInvitesJob?.isActive == true) return
        val reqVersion = invitesVersion
        loadPendingInvitesJob =
            viewModelScope.launch {
                val res = client.getMyPlaylistInvites()
                if (res is RpcResult.Ok && res.data.status == "OK" && invitesVersion == reqVersion) {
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
                invitesVersion++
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
                invitesVersion++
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

    fun observeBlendState(playlistSyncId: String) {
        val store = blendOverlayStore ?: return
        if (blendObserveJob?.isActive == true && _uiState.value.playlistSyncId == playlistSyncId) return
        blendObserveJob?.cancel()
        blendObserveJob =
            viewModelScope.launch {
                combine(
                    store.observeOverlay(playlistSyncId),
                    store.observeHiddenTracks(playlistSyncId),
                ) { sessionOverlay, hiddenIds ->
                    sessionOverlay to hiddenIds
                }.collectLatest { (sessionOverlay, hiddenIds) ->
                    val parsedOverlay = sessionOverlay?.let { parseOverlayV1(it.overlayV1.toString(), overlayJson) }
                    val isBlend = sessionOverlay != null && sessionOverlay.status != "archived"
                    _blendState.update { prev ->
                        val selectedPeer = prev.selectedMemberId
                        val currentUid = SupabaseClient.currentUser.value?.id
                        val pairInfo =
                            if (selectedPeer != null && currentUid != null && parsedOverlay != null) {
                                findPairwiseMatch(parsedOverlay, currentUid, selectedPeer)
                            } else {
                                null
                            }
                        prev.copy(
                            isBlend = isBlend,
                            overlay = parsedOverlay,
                            matchPct = sessionOverlay?.matchPct ?: parsedOverlay?.groupMatchPct,
                            epochSeedHex = parsedOverlay?.epochSeedHex,
                            displayedMatchPct = pairInfo?.matchPct ?: (sessionOverlay?.matchPct ?: parsedOverlay?.groupMatchPct),
                            selectedPairSharedArtists = pairInfo?.sharedArtistNames.orEmpty(),
                            hiddenTrackIds = hiddenIds,
                        )
                    }
                    if (latestTrackAdders.isNotEmpty()) {
                        _addedByMap.value =
                            buildAddedByMap(
                                trackPrimaryAdders = latestTrackAdders,
                                memberDirectory = latestMemberDirectory,
                                isBlend = isBlend,
                                overlay = parsedOverlay,
                            )
                    }
                }
            }
    }

    fun touchBlendOpenedIfNeeded(playlistSyncId: String) {
        val bClient = blendClient ?: return
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val lastMs = lastTouchOpenedMsByPlaylist[playlistSyncId] ?: 0L
        if (nowMs - lastMs < 24L * 60L * 60L * 1000L) return
        lastTouchOpenedMsByPlaylist[playlistSyncId] = nowMs
        viewModelScope.launch {
            bClient.touchBlendOpened(playlistSyncId)
            blendOverlayStore?.refreshFromServer(listOf(playlistSyncId))
        }
    }

    fun selectMemberFilter(userId: String?) {
        _blendState.update { prev ->
            val nextSelected = if (prev.selectedMemberId == userId) null else userId
            val overlay = prev.overlay
            val currentUid = SupabaseClient.currentUser.value?.id
            val pairInfo =
                if (nextSelected != null && currentUid != null && overlay != null) {
                    findPairwiseMatch(overlay, currentUid, nextSelected)
                } else {
                    null
                }
            prev.copy(
                selectedMemberId = nextSelected,
                displayedMatchPct = pairInfo?.matchPct ?: prev.matchPct,
                selectedPairSharedArtists = pairInfo?.sharedArtistNames.orEmpty(),
            )
        }
    }

    fun requestHideTrackFromBlend(
        playlistSyncId: String,
        videoId: String,
    ) {
        val key = "$playlistSyncId:$videoId"
        blendOverlayStore?.hideTrackLocally(playlistSyncId, videoId)
        _blendState.update { it.copy(pendingUndoVetoTrackId = videoId) }
        pendingVetoJobs.remove(key)?.cancel()
        pendingVetoJobs[key] =
            viewModelScope.launch {
                try {
                    delay(4_000L)
                    commitPendingVeto(playlistSyncId, videoId)
                } finally {
                    pendingVetoJobs.remove(key)
                }
            }
    }

    fun undoHideTrackFromBlend(
        playlistSyncId: String,
        videoId: String,
    ) {
        val key = "$playlistSyncId:$videoId"
        pendingVetoJobs.remove(key)?.cancel()
        blendOverlayStore?.unhideTrackLocally(playlistSyncId, videoId)
        _blendState.update { state ->
            if (state.pendingUndoVetoTrackId == videoId) {
                state.copy(pendingUndoVetoTrackId = null)
            } else {
                state
            }
        }
    }

    private suspend fun commitPendingVeto(
        playlistSyncId: String,
        videoId: String,
    ) {
        _blendState.update { state ->
            if (state.pendingUndoVetoTrackId == videoId) state.copy(pendingUndoVetoTrackId = null) else state
        }
        val bClient = blendClient
        if (bClient == null) {
            blendOverlayStore?.unhideTrackLocally(playlistSyncId, videoId)
            _uiState.update { it.copy(statusMessage = "VETO_FAILED") }
            return
        }
        when (val res = bClient.vetoBlendTrack(playlistSyncId, videoId)) {
            is RpcResult.Ok -> {
                if (res.data.status == "OK" || res.data.status == "ALREADY_VETOED") {
                    homeBrain?.onEvent(HomeEvent.TrackVetoed(TrackKey(videoId)))
                } else {
                    blendOverlayStore?.unhideTrackLocally(playlistSyncId, videoId)
                    _uiState.update { it.copy(statusMessage = "VETO_FAILED:${res.data.status}") }
                }
            }
            else -> {
                blendOverlayStore?.unhideTrackLocally(playlistSyncId, videoId)
                _uiState.update { it.copy(statusMessage = "VETO_FAILED") }
            }
        }
    }

    private fun syncGenericInviteCacheWithActiveUser(): String? {
        val activeUserId = currentUserIdProvider()
        if (cachedOwnerUserId != activeUserId) {
            genericBlendInviteCache.clear()
            cachedOwnerUserId = activeUserId
        }
        return activeUserId
    }

    fun clearGenericBlendInviteCache() {
        genericBlendInviteCache.clear()
        cachedOwnerUserId = null
    }

    fun createBlendInvite() {
        requestGenericBlendInvite()
    }

    fun requestGenericBlendInvite(onReady: (inviteUrl: String) -> Unit = {}) {
        val bClient =
            blendClient ?: run {
                _blendInviteState.value = BlendInviteUiState.Error("Blend service unavailable. Check connection.")
                return
            }
        val singleFlightKey = "generic"
        if (inFlightBlendInvites[singleFlightKey]?.isActive == true) return

        val requestGeneration = blendInviteSheetGeneration
        val activeUserId = syncGenericInviteCacheWithActiveUser()
        val existingPlaylistId = _blendCandidateState.value.playlistId
        val cached =
            if (existingPlaylistId == null && !activeUserId.isNullOrBlank()) {
                genericBlendInviteCache.get(activeUserId)
            } else {
                null
            }

        _blendInviteState.value = BlendInviteUiState.MintingLink
        val syncDeferred = capsuleExportCoordinator?.triggerCapsuleSyncAsync()

        val job =
            viewModelScope.launch {
                try {
                    var res =
                        withTimeoutOrNull(INVITE_MINT_TIMEOUT_MS) {
                            bClient.createBlendInvite(
                                playlistId = existingPlaylistId,
                                existingInviteId = cached?.inviteId,
                                existingTokenHash = cached?.tokenHash,
                            )
                        }
                    // If server confirmed reuse of a row whose URL is no longer in local cache,
                    // clear the stale entry and mint a fresh unmaterialized invite once.
                    if (res is RpcResult.Ok && res.data.status == "OK" && res.data.reused && cached == null) {
                        genericBlendInviteCache.clear(activeUserId)
                        res =
                            withTimeoutOrNull(INVITE_MINT_TIMEOUT_MS) {
                                bClient.createBlendInvite(
                                    playlistId = existingPlaylistId,
                                    existingInviteId = null,
                                    existingTokenHash = null,
                                )
                            }
                    }

                    val isSheetStillActive = blendInviteSheetGeneration == requestGeneration
                    when (res) {
                        null -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value = BlendInviteUiState.Error("Connection timed out. Tap to retry.")
                            }
                        }
                        is RpcResult.Ok -> {
                            val data = res.data
                            val rawToken = data.rawToken
                            val inviteId = data.inviteId
                            if (data.status == "OK") {
                                val resolvedUrl =
                                    when {
                                        data.reused && cached != null -> cached.inviteUrl
                                        !rawToken.isNullOrBlank() -> buildBlendInviteUrl(rawToken)
                                        else -> null
                                    }
                                if (!resolvedUrl.isNullOrBlank()) {
                                    val pid = data.playlistId ?: existingPlaylistId
                                    // Always persist freshly minted unmaterialized credentials even if
                                    // the sheet was dismissed mid-flight, preventing another rotation.
                                    if (pid.isNullOrBlank() && !data.reused && !activeUserId.isNullOrBlank() && !inviteId.isNullOrBlank() && !rawToken.isNullOrBlank()) {
                                        genericBlendInviteCache.put(
                                            CachedGenericBlendInvite(
                                                userId = activeUserId,
                                                inviteId = inviteId,
                                                inviteUrl = resolvedUrl,
                                                tokenHash = rawToken.encodeUtf8().sha256().hex(),
                                                expiresAtIso = data.expiresAt,
                                            ),
                                        )
                                    }
                                    if (isSheetStillActive) {
                                        if (!pid.isNullOrBlank()) {
                                            _blendCandidateState.update { it.copy(playlistId = pid) }
                                        }
                                        val syncing = syncDeferred?.isActive == true
                                        _blendInviteState.value =
                                            BlendInviteUiState.Ready(
                                                webUrl = resolvedUrl,
                                                playlistId = pid,
                                                capsuleSyncingInBackground = syncing,
                                            )
                                        onReady(resolvedUrl)
                                        if (syncing) {
                                            syncDeferred?.invokeOnCompletion {
                                                _blendInviteState.update { current ->
                                                    if (current is BlendInviteUiState.Ready && current.webUrl == resolvedUrl) {
                                                        current.copy(capsuleSyncingInBackground = false)
                                                    } else {
                                                        current
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else if (isSheetStillActive) {
                                    _blendInviteState.value =
                                        BlendInviteUiState.Error("Could not create invite link (${data.status}).")
                                }
                            } else if (isSheetStillActive) {
                                _blendInviteState.value =
                                    BlendInviteUiState.Error("Could not create invite link (${data.status}).")
                            }
                        }
                        is RpcResult.Unauthorized -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value = BlendInviteUiState.Error("Sign in required to create a Blend.")
                            }
                        }
                        is RpcResult.RateLimited -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value = BlendInviteUiState.Error("Too many requests. Please wait and retry.")
                            }
                        }
                        is RpcResult.TransientFailure -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value = BlendInviteUiState.Error("Network error. Check connection and retry.")
                            }
                        }
                        is RpcResult.TerminalError -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value =
                                    BlendInviteUiState.Error(
                                        formatBlendRpcError(res, fallback = "Could not create invite link. Please try again."),
                                    )
                            }
                        }
                        else -> {
                            if (isSheetStillActive) {
                                _blendInviteState.value = BlendInviteUiState.Error("Could not create invite link.")
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    if (blendInviteSheetGeneration == requestGeneration) {
                        _blendInviteState.value = BlendInviteUiState.Error("Could not create invite link.")
                    }
                } finally {
                    inFlightBlendInvites.remove(singleFlightKey)
                }
            }
        inFlightBlendInvites[singleFlightKey] = job
    }

    fun searchBlendCandidates(query: String) {
        _blendCandidateState.update {
            it.copy(
                query = query,
                candidates = if (query.trim().length < 2) emptyList() else it.candidates,
                statusMessage = null,
            )
        }
        blendCandidateQueryFlow.value = query
    }

    fun inviteBlendCandidate(inviteeUserId: String) {
        sendDirectBlendInvite(inviteeUserId)
    }

    fun sendDirectBlendInvite(
        inviteeUserId: String,
        onAlreadyExists: ((playlistId: String) -> Unit)? = null,
    ) {
        val bClient = blendClient ?: return
        val current = _blendCandidateState.value
        val singleFlightKey = "direct:$inviteeUserId"
        if (inFlightBlendInvites[singleFlightKey]?.isActive == true) return
        if (inviteeUserId in current.invitingUserIds || inviteeUserId in current.invitedUserIds) return
        val existingPlaylistId =
            current.playlistId ?: (_blendInviteState.value as? BlendInviteUiState.Ready)?.playlistId

        _blendCandidateState.update {
            it.copy(
                invitingUserIds = it.invitingUserIds + inviteeUserId,
                statusMessage = null,
            )
        }
        capsuleExportCoordinator?.triggerCapsuleSyncAsync()

        val job =
            viewModelScope.launch {
                try {
                    val res =
                        withTimeoutOrNull(INVITE_MINT_TIMEOUT_MS) {
                            bClient.createTargetedBlendInvite(
                                playlistId = existingPlaylistId,
                                inviteeUserId = inviteeUserId,
                            )
                        }
                    when (res) {
                        is RpcResult.Ok -> {
                            val status = res.data.status
                            val pid = res.data.playlistId ?: existingPlaylistId
                            when (status) {
                                "OK", "ALREADY_INVITED" -> {
                                    _blendCandidateState.update { state ->
                                        state.copy(
                                            playlistId = pid ?: state.playlistId,
                                            invitingUserIds = state.invitingUserIds - inviteeUserId,
                                            invitedUserIds = state.invitedUserIds + inviteeUserId,
                                        )
                                    }
                                    if (!pid.isNullOrBlank()) {
                                        _blendInviteState.update { state ->
                                            if (state is BlendInviteUiState.Ready && state.playlistId == null) {
                                                state.copy(playlistId = pid)
                                            } else {
                                                state
                                            }
                                        }
                                    }
                                }
                                "ALREADY_EXISTS" -> {
                                    _blendCandidateState.update { state ->
                                        state.copy(
                                            invitingUserIds = state.invitingUserIds - inviteeUserId,
                                            statusMessage = "Blend already exists with this friend.",
                                        )
                                    }
                                    if (!pid.isNullOrBlank()) {
                                        onAlreadyExists?.invoke(pid)
                                    }
                                }
                                else -> {
                                    _blendCandidateState.update { state ->
                                        state.copy(
                                            invitingUserIds = state.invitingUserIds - inviteeUserId,
                                            statusMessage = status,
                                        )
                                    }
                                }
                            }
                        }
                        is RpcResult.TerminalError -> {
                            _blendCandidateState.update { state ->
                                state.copy(
                                    invitingUserIds = state.invitingUserIds - inviteeUserId,
                                    statusMessage = formatBlendRpcError(res, fallback = "Could not send invite."),
                                )
                            }
                        }
                        else -> {
                            _blendCandidateState.update { state ->
                                state.copy(
                                    invitingUserIds = state.invitingUserIds - inviteeUserId,
                                    statusMessage = "Could not send invite. Please try again.",
                                )
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _blendCandidateState.update { state ->
                        state.copy(
                            invitingUserIds = state.invitingUserIds - inviteeUserId,
                            statusMessage = "Could not send invite. Please try again.",
                        )
                    }
                } finally {
                    inFlightBlendInvites.remove(singleFlightKey)
                }
            }
        inFlightBlendInvites[singleFlightKey] = job
    }

    fun clearBlendInviteState() {
        blendInviteSheetGeneration++
        _blendInviteState.value = BlendInviteUiState.Idle
        _blendCandidateState.value = BlendCandidateInviteUiState()
        blendCandidateQueryFlow.value = ""
    }

    private fun formatBlendRpcError(
        error: RpcResult.TerminalError,
        fallback: String,
    ): String {
        val trimmed = error.message.trim()
        val looksLikeRawJson =
            trimmed.startsWith("{") ||
                trimmed.startsWith("[") ||
                trimmed.contains("\"code\":") ||
                trimmed.contains("\"hint\":") ||
                trimmed.contains("\"details\":")
        if (trimmed.isBlank() || looksLikeRawJson || error.errorCode.startsWith("HTTP_")) {
            return fallback
        }
        return trimmed
    }

    fun acceptPendingInvite(
        invite: PlaneGPendingInviteDto,
        onJoined: (playlistId: String, isBlend: Boolean, isFirstOpen: Boolean, redirectedNotice: Boolean) -> Unit = { _, _, _, _ -> },
    ) {
        if (invite.playlistKind == "blend") {
            val bClient = blendClient ?: return
            if (joinBlendJob?.isActive == true) return
            joinBlendJob =
                viewModelScope.launch {
                    try {
                        _blendState.update { it.copy(joinStep = BlendJoinStep.SYNCING_TASTE, joinError = null) }
                        capsuleExportCoordinator?.ensureFreshCapsuleForBlend()

                        _blendState.update { it.copy(joinStep = BlendJoinStep.JOINING_INVITE) }
                        val res = bClient.acceptTargetedBlendInvite(invite.inviteId)
                        handleBlendJoinResult(res) { pid, isFirstOpen, redirected ->
                            invitesVersion++
                            _uiState.update { state ->
                                state.copy(pendingInvites = state.pendingInvites.filterNot { it.inviteId == invite.inviteId })
                            }
                            onJoined(pid, true, isFirstOpen, redirected)
                        }
                    } catch (ce: CancellationException) {
                        _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE, joinError = null) }
                        throw ce
                    } catch (t: Throwable) {
                        _blendState.update {
                            it.copy(
                                joinStep = BlendJoinStep.FAILED,
                                joinError = t.message ?: "Unexpected error joining Blend",
                            )
                        }
                    }
                }
        } else {
            acceptTargetedInvite(invite.inviteId) { plId ->
                onJoined(plId, false, false, false)
            }
        }
    }

    fun joinBlendWithToken(
        rawToken: String,
        onJoined: (playlistId: String, isFirstOpen: Boolean, redirectedNotice: Boolean) -> Unit,
    ) {
        val bClient = blendClient ?: return
        if (joinBlendJob?.isActive == true) return
        joinBlendJob =
            viewModelScope.launch {
                try {
                    _blendState.update { it.copy(joinStep = BlendJoinStep.SYNCING_TASTE, joinError = null) }
                    capsuleExportCoordinator?.ensureFreshCapsuleForBlend()

                    _blendState.update { it.copy(joinStep = BlendJoinStep.JOINING_INVITE) }
                    val res = bClient.acceptBlendInvite(rawToken)
                    handleBlendJoinResult(res, onJoined)
                } catch (ce: CancellationException) {
                    _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE, joinError = null) }
                    throw ce
                } catch (t: Throwable) {
                    _blendState.update {
                        it.copy(
                            joinStep = BlendJoinStep.FAILED,
                            joinError = t.message ?: "Unexpected error joining Blend",
                        )
                    }
                }
            }
    }

    private suspend fun handleBlendJoinResult(
        res: RpcResult<BlendAcceptResponseDto>,
        onJoined: (playlistId: String, isFirstOpen: Boolean, redirectedNotice: Boolean) -> Unit,
    ) {
        when (res) {
            is RpcResult.Ok -> {
                val data = res.data
                val pid = data.playlistId
                when (data.status) {
                    "REDIRECTED_EXISTING", "ALREADY_MEMBER" -> {
                        if (!pid.isNullOrBlank()) {
                            syncEngine.syncPlaylist(pid)
                            blendOverlayStore?.refreshFromServer(listOf(pid))
                            _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE) }
                            onJoined(pid, false, data.status == "REDIRECTED_EXISTING")
                        } else {
                            _blendState.update {
                                it.copy(joinStep = BlendJoinStep.FAILED, joinError = "Missing Blend ID")
                            }
                        }
                    }
                    "ACCEPTED_NEEDS_ASSEMBLY" -> {
                        if (pid.isNullOrBlank()) {
                            _blendState.update {
                                it.copy(joinStep = BlendJoinStep.FAILED, joinError = "Missing Blend ID")
                            }
                            return
                        }
                        _blendState.update { it.copy(joinStep = BlendJoinStep.BLENDING_TASTES) }
                        val coordinator = blendAssemblyCoordinator
                        if (coordinator != null) {
                            when (val outcome = coordinator.assembleAndCommit(pid)) {
                                is BlendAssemblyOutcome.Committed,
                                is BlendAssemblyOutcome.AlreadyFresh,
                                is BlendAssemblyOutcome.InsufficientSignal,
                                -> {
                                    syncEngine.syncPlaylist(pid)
                                    _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE, showStoryModal = true) }
                                    onJoined(pid, true, false)
                                }
                                is BlendAssemblyOutcome.Failed -> {
                                    _blendState.update {
                                        it.copy(joinStep = BlendJoinStep.FAILED, joinError = outcome.message)
                                    }
                                }
                            }
                        } else {
                            syncEngine.syncPlaylist(pid)
                            _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE, showStoryModal = true) }
                            onJoined(pid, true, false)
                        }
                    }
                    else -> {
                        _blendState.update {
                            it.copy(joinStep = BlendJoinStep.FAILED, joinError = data.status)
                        }
                    }
                }
            }
            is RpcResult.TransientFailure -> {
                _blendState.update {
                    it.copy(joinStep = BlendJoinStep.FAILED, joinError = res.message)
                }
            }
            is RpcResult.TerminalError -> {
                _blendState.update {
                    it.copy(
                        joinStep = BlendJoinStep.FAILED,
                        joinError = formatBlendRpcError(res, fallback = "Failed to join Blend. Please try again."),
                    )
                }
            }
            is RpcResult.Unauthorized -> {
                _blendState.update {
                    it.copy(joinStep = BlendJoinStep.FAILED, joinError = "Unauthorized: ${res.reason}")
                }
            }
            else -> {
                _blendState.update {
                    it.copy(joinStep = BlendJoinStep.FAILED, joinError = "Failed to join Blend")
                }
            }
        }
    }

    fun dismissBlendJoinOverlay() {
        joinBlendJob?.cancel()
        joinBlendJob = null
        _blendState.update { it.copy(joinStep = BlendJoinStep.IDLE, joinError = null) }
    }

    fun leaveBlend(
        playlistSyncId: String,
        onLeft: () -> Unit,
    ) {
        val bClient = blendClient ?: return
        runGuardedAction("leave_blend:$playlistSyncId") {
            when (val res = bClient.leaveBlend(playlistSyncId)) {
                is RpcResult.Ok -> {
                    when (res.data.status) {
                        "OK", "ARCHIVED", "LEFT_NEEDS_ASSEMBLY", "ARCHIVED_DUPLICATE" -> {
                            blendOverlayStore?.removeOverlay(playlistSyncId)
                            onLeft()
                        }
                        else -> {
                            _uiState.update { it.copy(statusMessage = "LEAVE_BLEND_FAILED:${res.data.status}") }
                        }
                    }
                }
                else -> _uiState.update { it.copy(statusMessage = "LEAVE_BLEND_FAILED") }
            }
        }
    }

    fun openStoryModal() {
        _blendState.update { it.copy(showStoryModal = true) }
    }

    fun dismissStoryModal() {
        _blendState.update { it.copy(showStoryModal = false) }
    }

    fun openTrackWhySheet(
        videoId: String,
        title: String,
        artistName: String,
    ) {
        val contributors = _addedByMap.value[videoId]?.contributors.orEmpty()
        _blendState.update {
            it.copy(
                selectedTrackWhy =
                    BlendTrackWhyUi(
                        videoId = videoId,
                        title = title,
                        artistName = artistName,
                        contributors = contributors,
                        isMutualFavorite = contributors.size >= 2,
                    ),
            )
        }
    }

    fun dismissTrackWhySheet() {
        _blendState.update { it.copy(selectedTrackWhy = null) }
    }

    companion object {
        private const val INVITE_MINT_TIMEOUT_MS = 8_000L

        internal fun sha256Hex(rawToken: String): String = rawToken.encodeUtf8().sha256().hex()

        internal fun generateRawInviteToken(): String {
            val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_"
            return buildString(43) {
                repeat(43) {
                    append(alphabet[Random.nextInt(alphabet.length)])
                }
            }
        }

        internal fun parseOverlayV1(
            rawJson: String,
            json: Json = Json { ignoreUnknownKeys = true },
        ): BlendOverlayV1? =
            runCatching {
                json.decodeFromString<BlendOverlayV1>(rawJson)
            }.getOrNull()

        internal fun buildAddedByMap(
            trackPrimaryAdders: Map<String, String?>,
            memberDirectory: Map<String, ContributorBadgeUi>,
            isBlend: Boolean,
            overlay: BlendOverlayV1?,
        ): Map<String, AddedByUi> =
            trackPrimaryAdders.mapValues { (trackId, primaryUid) ->
                if (!isBlend) {
                    val badge =
                        primaryUid?.let { memberDirectory[it] }
                            ?: ContributorBadgeUi(userId = primaryUid ?: "", displayName = "Member")
                    AddedByUi(contributors = listOf(badge), isBlendAttribution = false)
                } else {
                    val attributedUids =
                        overlay
                            ?.trackAttributions
                            ?.get(trackId)
                            ?.takeIf { it.isNotEmpty() }
                            ?: listOfNotNull(primaryUid)
                    val contributors =
                        attributedUids.mapNotNull { uid ->
                            memberDirectory[uid] ?: uid.takeIf { it.isNotBlank() }?.let {
                                ContributorBadgeUi(userId = it, displayName = "Friend")
                            }
                        }
                    AddedByUi(contributors = contributors, isBlendAttribution = true)
                }
            }

        internal fun findPairwiseMatch(
            overlay: BlendOverlayV1,
            uidA: String,
            uidB: String,
        ) = overlay.pairwiseScores.firstOrNull {
            (it.userA == uidA && it.userB == uidB) || (it.userA == uidB && it.userB == uidA)
        }

        internal fun formatBlendBylineLabel(contributors: List<ContributorBadgeUi>): String {
            if (contributors.isEmpty()) return ""
            val firstNames = contributors.map { it.displayName.trim().substringBefore(' ').ifBlank { it.displayName } }
            return when (firstNames.size) {
                1 -> firstNames[0]
                2 -> "${firstNames[0]} & ${firstNames[1]}"
                else -> "${firstNames[0]}, ${firstNames[1]} +${firstNames.size - 2}"
            }
        }
    }
}
