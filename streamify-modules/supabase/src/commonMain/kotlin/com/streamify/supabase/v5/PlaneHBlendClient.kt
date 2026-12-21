package com.streamify.supabase.v5

import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.SupabaseConfig
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

@Serializable
data class BlendInviteResponseDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("invite_id") val inviteId: String? = null,
    @SerialName("raw_token") val rawToken: String? = null,
    @SerialName("reused") val reused: Boolean = false,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class BlendTargetedInviteResponseDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("invite_id") val inviteId: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class BlendAcceptResponseDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("blend_epoch") val blendEpoch: Long? = null,
    @SerialName("requires_assembly") val requiresAssembly: Boolean = true,
)

@Serializable
data class BlendLeaveResponseDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("blend_epoch") val blendEpoch: Long? = null,
    @SerialName("redirect_playlist_id") val redirectPlaylistId: String? = null,
)

@Serializable
data class BlendMemberHeadDto(
    @SerialName("user_id") val userId: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("capsule_rev") val capsuleRev: Long? = null,
    @SerialName("storage_path") val storagePath: String? = null,
)

@Serializable
data class BlendImpressionEntryDto(
    @SerialName("track_id") val trackId: String,
    @SerialName("last_served_date") val lastServedDate: String,
    @SerialName("serve_streak") val serveStreak: Int = 1,
)

@Serializable
data class BlendBootstrapDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("blend_epoch") val blendEpoch: Long = 0L,
    @SerialName("member_set_hash") val memberSetHash: String? = null,
    @SerialName("members") val members: List<BlendMemberHeadDto> = emptyList(),
    @SerialName("impression_history") val impressionHistory: List<BlendImpressionEntryDto> = emptyList(),
    @SerialName("vetoed_track_ids") val vetoedTrackIds: List<String> = emptyList(),
)

@Serializable
data class BlendSlateTrackPayloadDto(
    @SerialName("video_id") val videoId: String,
    @SerialName("title") val title: String,
    @SerialName("artist_name") val artistName: String? = null,
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("duration_sec") val durationSec: Int,
    @SerialName("thumb_url") val thumbUrl: String? = null,
    @SerialName("primary_contributor") val primaryContributor: String? = null,
)

@Serializable
data class BlendCommitResponseDto(
    @SerialName("status") val status: String,
    @SerialName("playlist_id") val playlistId: String? = null,
    @SerialName("blend_epoch") val blendEpoch: Long? = null,
    @SerialName("head_seq") val headSeq: String? = null,
)

@Serializable
data class BlendOverlayRowDto(
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("status") val status: String = "active",
    @SerialName("blend_epoch") val blendEpoch: Long = 0L,
    @SerialName("match_pct") val matchPct: Int? = null,
    @SerialName("overlay_v1") val overlayV1: JsonObject = JsonObject(emptyMap()),
    @SerialName("last_assembled_at") val lastAssembledAt: String? = null,
)

@Serializable
data class PlaneHStatusResponseDto(
    @SerialName("status") val status: String,
)

/**
 * Plane H (Streamify Blend) RPC + Storage transport client (`:streamify-supabase`).
 * Treats the 50-track Blend slate as an opaque ordered payload; never performs ranking math.
 */
class PlaneHBlendClient(
    private val executor: SupabaseRpcExecutor = SupabaseRpcExecutor(),
    private val httpClient: HttpClient = SupabaseClient.httpClient,
    private val supabaseUrl: String = SupabaseConfig.SUPABASE_URL,
    private val anonKey: String = SupabaseConfig.ANON_KEY,
    private val json: Json = SupabaseRpcExecutor.DefaultJson,
) {
    suspend fun uploadTasteCapsule(
        uid: String,
        gzippedBytes: ByteArray,
        capsuleRev: Long,
        sha256Hex: String,
    ): Result<Unit> {
        val token =
            SupabaseClient
                .ensureValidAccessToken()
                .takeIf { it.isNotBlank() && it != anonKey }
                ?: return Result.failure(IllegalStateException("No active user session"))
        val storagePath = "$uid/v1.json.gz"
        val putUrl = "${supabaseUrl.trimEnd('/')}/storage/v1/object/taste-capsules/$storagePath"

        val isGzip = gzippedBytes.size >= 2 && gzippedBytes[0] == 0x1f.toByte() && gzippedBytes[1] == 0x8b.toByte()
        val response =
            runCatching {
                httpClient.put(putUrl) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header("apikey", anonKey)
                    header("x-upsert", "true")
                    if (isGzip) {
                        header(HttpHeaders.ContentEncoding, "gzip")
                        contentType(ContentType.Application.GZip)
                    } else {
                        contentType(ContentType.Application.Json)
                    }
                    setBody(gzippedBytes)
                }
            }.getOrElse { return Result.failure(it) }

        if (response.status != HttpStatusCode.OK && response.status != HttpStatusCode.Created) {
            return Result.failure(IllegalStateException("Storage PUT failed: ${response.status}"))
        }

        val body =
            buildJsonObject {
                put("p_capsule_rev", capsuleRev)
                put("p_sha256", sha256Hex)
                put("p_storage_path", storagePath)
            }
        return when (
            val rpc =
                executor.invoke("upsert_taste_head", json.encodeToString(JsonObject.serializer(), body)) { root ->
                    json.decodeFromJsonElement<PlaneHStatusResponseDto>(root)
                }
        ) {
            is RpcResult.Ok -> {
                if (rpc.data.status == "OK") {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("upsert_taste_head: ${rpc.data.status}"))
                }
            }
            is RpcResult.Unauthorized -> {
                Result.failure(IllegalStateException("Unauthorized: ${rpc.reason}"))
            }
            is RpcResult.TransientFailure -> {
                Result.failure(IllegalStateException("HTTP ${rpc.httpStatus}: ${rpc.message}"))
            }
            is RpcResult.TerminalError -> {
                Result.failure(IllegalStateException("${rpc.errorCode}: ${rpc.message}"))
            }
            is RpcResult.RateLimited -> {
                Result.failure(IllegalStateException("Rate limited (${rpc.retryAfterMs}ms)"))
            }
            else -> {
                Result.failure(IllegalStateException("upsert_taste_head unexpected result: $rpc"))
            }
        }
    }

    suspend fun downloadPeerCapsule(peerUid: String): Result<ByteArray> {
        val token =
            SupabaseClient
                .ensureValidAccessToken()
                .takeIf { it.isNotBlank() && it != anonKey }
                ?: return Result.failure(IllegalStateException("No active user session"))
        val getUrl = "${supabaseUrl.trimEnd('/')}/storage/v1/object/authenticated/taste-capsules/$peerUid/v1.json.gz"
        val response =
            runCatching {
                httpClient.get(getUrl) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header("apikey", anonKey)
                }
            }.getOrElse { return Result.failure(it) }

        if (response.status != HttpStatusCode.OK) {
            return Result.failure(IllegalStateException("Storage GET failed: ${response.status}"))
        }
        return runCatching { response.body<ByteArray>() }
    }

    suspend fun createBlendInvite(
        playlistId: String? = null,
        ttlDays: Int = 7,
        maxUses: Int = 4,
        existingInviteId: String? = null,
        existingTokenHash: String? = null,
    ): RpcResult<BlendInviteResponseDto> {
        val body =
            buildJsonObject {
                if (playlistId != null) put("p_playlist_id", playlistId) else put("p_playlist_id", null as String?)
                put("p_ttl_days", ttlDays)
                put("p_max_uses", maxUses)
                if (existingInviteId != null) put("p_existing_invite_id", existingInviteId)
                if (existingTokenHash != null) put("p_existing_token_hash", existingTokenHash)
            }
        return executor.invoke("create_blend_invite", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun acceptBlendInvite(rawToken: String): RpcResult<BlendAcceptResponseDto> {
        val body =
            buildJsonObject {
                put("p_raw_token", rawToken)
            }
        return executor.invoke("accept_blend_invite", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun searchBlendInviteCandidates(
        playlistId: String? = null,
        query: String,
        limit: Int = 20,
    ): RpcResult<PlaneGSearchCandidatesResponse> {
        val body =
            buildJsonObject {
                if (playlistId != null) put("p_playlist_id", playlistId) else put("p_playlist_id", null as String?)
                put("p_query", query)
                put("p_limit", limit)
            }
        return executor.invoke("search_blend_invite_candidates", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun createTargetedBlendInvite(
        playlistId: String? = null,
        inviteeUserId: String,
        ttlDays: Int = 7,
    ): RpcResult<BlendTargetedInviteResponseDto> {
        val body =
            buildJsonObject {
                if (playlistId != null) put("p_playlist_id", playlistId) else put("p_playlist_id", null as String?)
                put("p_invitee_user_id", inviteeUserId)
                put("p_ttl_days", ttlDays)
            }
        return executor.invoke("create_targeted_blend_invite", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun acceptTargetedBlendInvite(inviteId: String): RpcResult<BlendAcceptResponseDto> {
        val body =
            buildJsonObject {
                put("p_invite_id", inviteId)
            }
        return executor.invoke("accept_targeted_blend_invite", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun leaveBlend(playlistId: String): RpcResult<BlendLeaveResponseDto> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
            }
        return executor.invoke("leave_blend", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun prepareBlendAssembly(playlistId: String): RpcResult<BlendBootstrapDto> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
            }
        return executor.invoke("prepare_blend_assembly", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun commitBlendSlate(
        playlistId: String,
        expectedEpoch: Long,
        tracks: List<BlendSlateTrackPayloadDto>,
        overlayV1: JsonElement,
        matchPct: Int,
    ): RpcResult<BlendCommitResponseDto> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_expected_epoch", expectedEpoch)
                put(
                    "p_tracks",
                    json.encodeToJsonElement(
                        kotlinx.serialization.builtins.ListSerializer(BlendSlateTrackPayloadDto.serializer()),
                        tracks,
                    ),
                )
                put("p_overlay_v1", overlayV1)
                put("p_match_pct", matchPct)
            }
        return executor.invoke("commit_blend_slate", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun getBlendOverlaysBatch(playlistIds: List<String>): Result<List<BlendOverlayRowDto>> {
        if (playlistIds.isEmpty()) return Result.success(emptyList())
        val token =
            SupabaseClient
                .ensureValidAccessToken()
                .takeIf { it.isNotBlank() && it != anonKey }
                ?: return Result.failure(IllegalStateException("No active user session"))
        val inList = playlistIds.joinToString(",")
        val url =
            "${supabaseUrl.trimEnd('/')}/rest/v1/blend_sessions" +
                "?select=playlist_id,status,blend_epoch,match_pct,overlay_v1,last_assembled_at" +
                "&playlist_id=in.($inList)"
        val response =
            runCatching {
                httpClient.get(url) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header("apikey", anonKey)
                }
            }.getOrElse { return Result.failure(it) }
        if (response.status != HttpStatusCode.OK) {
            return Result.failure(IllegalStateException("blend_sessions GET failed: ${response.status}"))
        }
        val raw = response.body<String>()
        return runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(BlendOverlayRowDto.serializer()), raw)
        }
    }

    suspend fun vetoBlendTrack(
        playlistId: String,
        trackId: String,
    ): RpcResult<PlaneHStatusResponseDto> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
                put("p_track_id", trackId)
            }
        return executor.invoke("veto_blend_track", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }

    suspend fun touchBlendOpened(playlistId: String): RpcResult<PlaneHStatusResponseDto> {
        val body =
            buildJsonObject {
                put("p_playlist_id", playlistId)
            }
        return executor.invoke("touch_blend_opened", json.encodeToString(JsonObject.serializer(), body)) { root ->
            json.decodeFromJsonElement(root)
        }
    }
}