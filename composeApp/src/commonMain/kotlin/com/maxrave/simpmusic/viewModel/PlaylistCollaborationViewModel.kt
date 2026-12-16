package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.simpmusic.utils.PlaylistJoinDeepLink
import com.streamify.supabase.v5.PlaneGInvitePreviewCardDto
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGPlaylistClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.playlist.CollabFeatureFlags
import com.streamify.sync.playlist.PlaylistSyncAccessState
import com.streamify.sync.playlist.PlaylistSyncEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
) {
    val canEditTracks: Boolean
        get() = role == "owner" || role == "editor"

    val canEditMeta: Boolean
        get() = role == "owner"

    val canManageMembers: Boolean
        get() = role == "owner"

    val show50EditorWarning: Boolean
        get() = memberCount > 50
}

class PlaylistCollaborationViewModel(
    private val client: PlaneGPlaylistClient,
    private val syncEngine: PlaylistSyncEngine,
) : ViewModel() {
    private val _uiState = MutableStateFlow(PlaylistCollabUiState())
    val uiState: StateFlow<PlaylistCollabUiState> = _uiState.asStateFlow()

    private val _addedByMap = MutableStateFlow<Map<String, AddedByUi>>(emptyMap())
    val addedByMap: StateFlow<Map<String, AddedByUi>> = _addedByMap.asStateFlow()

    fun isCollabAvailable(): Boolean = CollabFeatureFlags.isCollabAvailable()

    fun refreshPlaylist(playlistSyncId: String) {
        if (!isCollabAvailable()) return
        viewModelScope.launch {
            syncEngine.pushPendingForPlaylist(playlistSyncId)
            syncEngine.syncPlaylist(playlistSyncId)
            loadPlaylistCollabState(playlistSyncId)
        }
    }

    fun loadPlaylistCollabState(playlistSyncId: String) {
        if (!isCollabAvailable()) return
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
        viewModelScope.launch {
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
        viewModelScope.launch {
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
        viewModelScope.launch {
            val res = client.setMemberRole(playlistSyncId, targetUserId, role)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                loadPlaylistCollabState(playlistSyncId)
            }
        }
    }

    fun removeMember(
        playlistSyncId: String,
        targetUserId: String,
        removeTracks: Boolean,
    ) {
        viewModelScope.launch {
            val res = client.removeMember(playlistSyncId, targetUserId, removeTracks)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                loadPlaylistCollabState(playlistSyncId)
            }
        }
    }

    fun leavePlaylist(
        playlistSyncId: String,
        onLeft: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val res = client.leavePlaylist(playlistSyncId)
            if (res is RpcResult.Ok && res.data.status == "OK") {
                syncEngine.discardRevokedPlaylist(playlistSyncId)
                onLeft()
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
