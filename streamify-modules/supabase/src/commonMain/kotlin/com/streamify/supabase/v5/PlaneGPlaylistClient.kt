package com.streamify.supabase.v5

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
data class PlaneGPlaylistHeadDto(
    @SerialName("playlist_id") val playlistId: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("head_seq") val headSeq: Long,
    @SerialName("role") val role: String,
    @SerialName("is_collaborative") val isCollaborative: Boolean = false,
    @SerialName("deleted") val deleted: Boolean = false,
    @SerialName("member_count") val memberCount: Int = 1,
)

@Serializable
data class PlaneGHeadsResponse(
    @SerialName("status") val status: String,
    @SerialName("min_contract_version") val minContractVersion: Int = 1,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
    @SerialName("heads") val heads: List<PlaneGPlaylistHeadDto> = emptyList(),
)

@Serializable
data class PlaneGMemberDto(
    @SerialName("user_id") val userId: String,
    @SerialName("role") val role: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("added_by") val addedBy: String? = null,
    @SerialName("joined_at") val joinedAt: String? = null,
)

@Serializable
data class PlaneGTrackDto(
    @SerialName("track_id") val trackId: String,
    @SerialName("sort_key") val sortKey: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("entry_epoch") val entryEpoch: Long,
    @SerialName("added_by") val addedBy: String? = null,
    @SerialName("added_at") val addedAt: String? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("modified_hlc") val modifiedHlc: Long? = null,
    @SerialName("modified_by") val modifiedBy: String? = null,
)

@Serializable
data class PlaneGPlaylistMetaDto(
    @SerialName("id") val id: String,
    @SerialName("owner_id") val ownerId: String,
    @SerialName("owner_display_name") val ownerDisplayName: String? = null,
    @SerialName("owner_avatar_url") val ownerAvatarUrl: String? = null,
    @SerialName("name") val name: String,
    @SerialName("description") val description: String = "",
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("is_public") val isPublic: Boolean = false,
    @SerialName("is_collaborative") val isCollaborative: Boolean = false,
    @SerialName("playlist_kind") val playlistKind: String = "standard",
    @SerialName("member_count") val memberCount: Int = 1,
    @SerialName("youtube_playlist_id") val youtubePlaylistId: String? = null,
    @SerialName("deleted") val deleted: Boolean = false,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class PlaneGSnapshotResponse(
    @SerialName("status") val status: String,
    @SerialName("role") val role: String? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("snapshot_seq") val snapshotSeq: Long = 0L,
    @SerialName("playlist") val playlist: PlaneGPlaylistMetaDto? = null,
    @SerialName("members") val members: List<PlaneGMemberDto> = emptyList(),
    @SerialName("tracks") val tracks: List<PlaneGTrackDto> = emptyList(),
)

@Serializable
data class PlaneGOplogEntryDto(
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("seq") val seq: Long,
    @SerialName("mutation_id") val mutationId: String? = null,
    @SerialName("actor_id") val actorId: String? = null,
    @SerialName("op_kind") val opKind: String,
    @SerialName("target_key") val targetKey: String = "",
    @SerialName("payload") val payload: JsonObject = buildJsonObject {},
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("occurred_hlc") val occurredHlc: Long = 0L,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class PlaneGDeltaResponse(
    @SerialName("status") val status: String,
    @SerialName("role") val role: String? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("head_seq") val headSeq: Long = 0L,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("min_available_seq") val minAvailableSeq: Long = 0L,
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("ops") val ops: List<PlaneGOplogEntryDto> = emptyList(),
)

@Serializable
data class PlaneGPushOpDto(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("op_kind") val opKind: String,
    @SerialName("target_key") val targetKey: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("hlc") val hlc: Long,
    @SerialName("payload") val payload: JsonObject,
    @SerialName("expected_entry_epoch") val expectedEntryEpoch: String? = null,
)

@Serializable
data class PlaneGPushOpResultDto(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("status") val status: String,
    @SerialName("error_code") val errorCode: String? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("seq") val seq: Long? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("entry_epoch") val entryEpoch: Long? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
)

@Serializable
data class PlaneGPushResponse(
    @SerialName("status") val status: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("head_seq") val headSeq: Long = 0L,
    @SerialName("rebalanced") val rebalanced: Boolean = false,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
    @SerialName("results") val results: List<PlaneGPushOpResultDto> = emptyList(),
)

@Serializable
data class PlaneGInvitePreviewCardDto(
    @SerialName("playlist_name") val playlistName: String,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("owner_display_name") val ownerDisplayName: String = "",
    @SerialName("owner_avatar_url") val ownerAvatarUrl: String? = null,
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("member_count") val memberCount: Int = 1,
    @SerialName("granted_role") val grantedRole: String,
    @SerialName("expires_at") val expiresAt: String,
)

@Serializable
data class PlaneGInvitePreviewResponse(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("playlist_kind") val playlistKind: String = "standard",
    @SerialName("role") val role: String? = null,
    @SerialName("preview") val preview: PlaneGInvitePreviewCardDto? = null,
)

@Serializable
data class PlaneGCreateInviteResponse(
    @SerialName("status") val status: String,
    @SerialName("invite_id") val inviteId: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class PlaneGAcceptInviteResponse(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("role") val role: String? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("head_seq") val headSeq: Long = 0L,
)

@Serializable
data class PlaneGSimpleSeqResponse(
    @SerialName("status") val status: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("head_seq") val headSeq: Long = 0L,
    @SerialName("removed_tracks") val removedTracks: Int = 0,
    @SerialName("invite_id") val inviteId: String? = null,
)

@Serializable
data class PlaneGActivityEntryDto(
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("seq") val seq: Long,
    @SerialName("actor_id") val actorId: String? = null,
    @SerialName("actor_name") val actorName: String? = null,
    @SerialName("actor_avatar_url") val actorAvatarUrl: String? = null,
    @SerialName("op_kind") val opKind: String,
    @SerialName("target_key") val targetKey: String = "",
    @SerialName("payload") val payload: JsonObject = buildJsonObject {},
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("occurred_hlc") val occurredHlc: Long = 0L,
)

@Serializable
data class PlaneGActivityResponse(
    @SerialName("status") val status: String,
    @SerialName("entries") val entries: List<PlaneGActivityEntryDto> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("next_before_seq") val nextBeforeSeq: String? = null,
)

@Serializable
data class PlaneGCollaboratorCandidateDto(
    @SerialName("user_id") val userId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
)

@Serializable
data class PlaneGSearchCandidatesResponse(
    @SerialName("status") val status: String,
    @SerialName("candidates") val candidates: List<PlaneGCollaboratorCandidateDto> = emptyList(),
)

@Serializable
data class PlaneGPendingInviteDto(
    @SerialName("invite_id") val inviteId: String,
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("playlist_title") val playlistTitle: String,
    @SerialName("playlist_cover_url") val playlistCoverUrl: String? = null,
    @SerialName("playlist_kind") val playlistKind: String = "standard",
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("role") val role: String,
    @SerialName("inviter_id") val inviterId: String? = null,
    @SerialName("inviter_name") val inviterName: String? = null,
    @SerialName("inviter_avatar_url") val inviterAvatarUrl: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class PlaneGMyInvitesResponse(
    @SerialName("status") val status: String,
    @SerialName("invites") val invites: List<PlaneGPendingInviteDto> = emptyList(),
)

@Serializable
data class PlaneGDeletedPlaylistDto(
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("title") val title: String,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("member_count") val memberCount: Int = 1,
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class PlaneGDeletedPlaylistsResponse(
    @SerialName("status") val status: String,
    @SerialName("playlists") val playlists: List<PlaneGDeletedPlaylistDto> = emptyList(),
)

@Serializable
data class PlaneGReportResponse(
    @SerialName("status") val status: String,
    @SerialName("report_id") val reportId: String? = null,
)

/**
 * Plane G Supabase RPC transport for unified solo + collaborative playlist sync.
 */
class PlaneGPlaylistClient(
    private val executor: SupabaseRpcExecutor,
    private val json: Json = SupabaseRpcExecutor.DefaultJson,
) {
    suspend fun syncPlaylistHeads(): RpcResult<PlaneGHeadsResponse> =
        executor.invoke("sync_playlist_heads", "{}") { root ->
            json.decodeFromJsonElement<PlaneGHeadsResponse>(root)
        }

    suspend fun pullPlaylistSnapshot(playlistId: String): RpcResult<PlaneGSnapshotResponse> {
        val body = buildJsonObject { put("p_playlist_id", playlistId) }
        return executor.invoke("pull_playlist_snapshot", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSnapshotResponse>(root)
        }
    }

    suspend fun pullPlaylistDelta(
        playlistId: String,
        sinceSeq: Long,
        limit: Int = 500,
    ): RpcResult<PlaneGDeltaResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_since_seq", sinceSeq.toString())
                put("p_limit", limit)
            }
        return executor.invoke("pull_playlist_delta", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGDeltaResponse>(root)
        }
    }

    suspend fun pushPlaylistOps(
        playlistId: String,
        deviceId: String,
        ops: List<PlaneGPushOpDto>,
    ): RpcResult<PlaneGPushResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_device_id", deviceId)
                put("p_ops", json.encodeToJsonElement(ops))
            }
        return executor.invoke("push_playlist_ops", json.encodeToString(body), deviceId) { root ->
            json.decodeFromJsonElement<PlaneGPushResponse>(root)
        }
    }

    suspend fun createPlaylistInvite(
        playlistId: String,
        role: String,
        ttlDays: Int = 7,
        maxUses: Int? = null,
        tokenHash: String,
    ): RpcResult<PlaneGCreateInviteResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_role", role)
                put("p_ttl_days", ttlDays)
                if (maxUses != null) put("p_max_uses", maxUses) else put("p_max_uses", null as String?)
                put("p_token_hash", tokenHash)
            }
        return executor.invoke("create_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGCreateInviteResponse>(root)
        }
    }

    suspend fun previewPlaylistInvite(tokenHash: String): RpcResult<PlaneGInvitePreviewResponse> {
        val body = buildJsonObject { put("p_token_hash", tokenHash) }
        return executor.invoke("preview_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGInvitePreviewResponse>(root)
        }
    }

    suspend fun acceptPlaylistInvite(tokenHash: String): RpcResult<PlaneGAcceptInviteResponse> {
        val body = buildJsonObject { put("p_token_hash", tokenHash) }
        return executor.invoke("accept_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGAcceptInviteResponse>(root)
        }
    }

    suspend fun revokePlaylistInvite(inviteId: String): RpcResult<PlaneGSimpleSeqResponse> {
        val body = buildJsonObject { put("p_invite_id", inviteId) }
        return executor.invoke("revoke_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun setMemberRole(
        playlistId: String,
        targetUserId: String,
        role: String,
    ): RpcResult<PlaneGSimpleSeqResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_target_user_id", targetUserId)
                put("p_role", role)
            }
        return executor.invoke("set_member_role", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun removeMember(
        playlistId: String,
        targetUserId: String,
        removeTracks: Boolean = false,
    ): RpcResult<PlaneGSimpleSeqResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_target_user_id", targetUserId)
                put("p_remove_tracks", removeTracks)
            }
        return executor.invoke("remove_member", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun leavePlaylist(playlistId: String): RpcResult<PlaneGSimpleSeqResponse> {
        val body = buildJsonObject { put("p_playlist_id", playlistId) }
        return executor.invoke("leave_playlist", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun restorePlaylist(playlistId: String): RpcResult<PlaneGSimpleSeqResponse> {
        val body = buildJsonObject { put("p_playlist_id", playlistId) }
        return executor.invoke("restore_playlist", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun pullPlaylistActivity(
        playlistId: String,
        beforeSeq: Long? = null,
        limit: Int = 50,
    ): RpcResult<PlaneGActivityResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                if (beforeSeq != null) put("p_before_seq", beforeSeq) else put("p_before_seq", null as String?)
                put("p_limit", limit)
            }
        return executor.invoke("pull_playlist_activity", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGActivityResponse>(root)
        }
    }

    suspend fun searchCollaboratorCandidates(
        playlistId: String,
        query: String,
        limit: Int = 15,
    ): RpcResult<PlaneGSearchCandidatesResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_query", query)
                put("p_limit", limit)
            }
        return executor.invoke("search_collaborator_candidates", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSearchCandidatesResponse>(root)
        }
    }

    suspend fun createTargetedPlaylistInvite(
        playlistId: String,
        inviteeUserId: String,
        role: String = "editor",
        expiresInDays: Int = 7,
    ): RpcResult<PlaneGCreateInviteResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_invitee_user_id", inviteeUserId)
                put("p_role", role)
                put("p_expires_in_days", expiresInDays)
            }
        return executor.invoke("create_targeted_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGCreateInviteResponse>(root)
        }
    }

    suspend fun getMyPlaylistInvites(includeBlend: Boolean = true): RpcResult<PlaneGMyInvitesResponse> {
        val body = buildJsonObject { put("p_include_blend", includeBlend) }
        return executor.invoke("get_my_playlist_invites", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGMyInvitesResponse>(root)
        }
    }

    suspend fun acceptTargetedPlaylistInvite(inviteId: String): RpcResult<PlaneGAcceptInviteResponse> {
        val body = buildJsonObject { put("p_invite_id", inviteId) }
        return executor.invoke("accept_targeted_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGAcceptInviteResponse>(root)
        }
    }

    suspend fun declinePlaylistInvite(inviteId: String): RpcResult<PlaneGSimpleSeqResponse> {
        val body = buildJsonObject { put("p_invite_id", inviteId) }
        return executor.invoke("decline_playlist_invite", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGSimpleSeqResponse>(root)
        }
    }

    suspend fun getDeletedCollaborativePlaylists(): RpcResult<PlaneGDeletedPlaylistsResponse> =
        executor.invoke("get_deleted_collaborative_playlists", "{}") { root ->
            json.decodeFromJsonElement<PlaneGDeletedPlaylistsResponse>(root)
        }

    suspend fun reportPlaylist(
        playlistId: String,
        reason: String,
        details: String? = null,
    ): RpcResult<PlaneGReportResponse> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_reason", reason)
                if (details != null) put("p_details", details) else put("p_details", null as String?)
            }
        return executor.invoke("report_playlist", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<PlaneGReportResponse>(root)
        }
    }
}
