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
data class HandoffQueueDto(
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("handoff_epoch") val handoffEpoch: Long = 1L,
    @SerialName("track_ids") val trackIds: List<String> = emptyList(),
    @SerialName("queue_index") val queueIndex: Int = 0,
    @SerialName("shuffle_enabled") val shuffleEnabled: Boolean = false,
    @SerialName("repeat_mode") val repeatMode: String = "off",
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class UpdateActiveSessionV5Response(
    @SerialName("status") val status: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("handoff_epoch") val handoffEpoch: Long = 0L,
    @SerialName("queue_saved") val queueSaved: Boolean = false,
)

@Serializable
data class FetchActiveSessionV5Response(
    @SerialName("status") val status: String,
    @Serializable(with = LongAsStringSerializer::class)
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
    @SerialName("live_devices") val liveDevices: List<LivePresenceDeviceDto> = emptyList(),
    @SerialName("handoff") val handoff: PlaybackHandoffDto? = null,
    @SerialName("queue") val queue: HandoffQueueDto? = null,
    @SerialName("catalog") val catalog: JsonObject? = null,
)

@Serializable
data class HybridShelfTrackDto(
    @SerialName("track_id") val trackId: String,
    @SerialName("title") val title: String,
    @SerialName("artist_name") val artistName: String,
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("duration_sec") val durationSec: Int = 0,
    @SerialName("thumb_url") val thumbUrl: String? = null,
    @SerialName("metadata_authority") val metadataAuthority: Int = 50,
    @SerialName("catalog_version") val catalogVersion: Int = 1,
    @SerialName("signal") val signal: String = "community",
)

@Serializable
data class HybridHomeShelvesDataDto(
    @SerialName("community_hits") val communityHits: List<HybridShelfTrackDto> = emptyList(),
    @SerialName("circadian_daypart") val circadianDaypart: List<HybridShelfTrackDto> = emptyList(),
)

@Serializable
data class GetHybridHomeShelvesResponse(
    @SerialName("status") val status: String,
    @SerialName("daypart") val daypart: String? = null,
    @SerialName("refreshed_at") val refreshedAt: String? = null,
    @SerialName("ttl_sec") val ttlSec: Int = 900,
    @SerialName("shelves") val shelves: HybridHomeShelvesDataDto? = null,
)

/** `get_admin_dashboard_stats` users block (`admin_active_users_overview` view). */
@Serializable
data class AdminUsersDto(
    @SerialName("online_5m") val online5m: Int = 0,
    @SerialName("playing_now") val playingNow: Int = 0,
    @SerialName("dau_24h") val dau24h: Int = 0,
    @SerialName("wau_7d") val wau7d: Int = 0,
    @SerialName("mau_30d") val mau30d: Int = 0,
    @SerialName("stickiness_dau_mau_pct") val stickinessDauMauPct: Double = 0.0,
    @SerialName("total_profiles") val totalProfiles: Long = 0L,
)

@Serializable
data class AdminDevicesDto(
    @SerialName("online_5m") val online5m: Int = 0,
    @SerialName("playing_now") val playingNow: Int = 0,
    @SerialName("active_24h") val active24h: Int = 0,
    @SerialName("total_registered") val totalRegistered: Long = 0L,
    @SerialName("revoked") val revoked: Int = 0,
)

@Serializable
data class AdminPlaybackDto(
    @SerialName("plays_24h") val plays24h: Long = 0L,
    @SerialName("listening_seconds_24h") val listeningSeconds24h: Long = 0L,
    @SerialName("plays_7d") val plays7d: Long = 0L,
    @SerialName("listening_seconds_7d") val listeningSeconds7d: Long = 0L,
    @SerialName("plays_30d") val plays30d: Long = 0L,
    @SerialName("listening_seconds_30d") val listeningSeconds30d: Long = 0L,
    @SerialName("lifetime_plays") val lifetimePlays: Long = 0L,
    @SerialName("lifetime_listening_seconds") val lifetimeListeningSeconds: Long = 0L,
)

@Serializable
data class AdminCatalogDto(
    @SerialName("total_tracks") val totalTracks: Long = 0L,
    @SerialName("verified_tracks") val verifiedTracks: Long = 0L,
    @SerialName("zero_duration_tracks") val zeroDurationTracks: Long = 0L,
    @SerialName("avg_quality_score") val avgQualityScore: Double = 0.0,
)

@Serializable
data class AdminTrendDayDto(
    @SerialName("date") val date: String = "",
    @SerialName("dau") val dau: Int = 0,
    @SerialName("plays") val plays: Long = 0L,
    @SerialName("listening_seconds") val listeningSeconds: Long = 0L,
)

/** `get_admin_dashboard_stats` response. Field names mirror the SQL `jsonb_build_object`. */
@Serializable
data class AdminDashboardStatsDto(
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("users") val users: AdminUsersDto = AdminUsersDto(),
    @SerialName("devices") val devices: AdminDevicesDto = AdminDevicesDto(),
    @SerialName("playback") val playback: AdminPlaybackDto = AdminPlaybackDto(),
    @SerialName("catalog") val catalog: AdminCatalogDto = AdminCatalogDto(),
    @SerialName("trend_14d") val trend14d: List<AdminTrendDayDto> = emptyList(),
)

@Serializable
data class AdminTopTrackDto(
    @SerialName("track_id") val trackId: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("duration_sec") val durationSec: Int? = null,
    @SerialName("thumb_url") val thumbUrl: String? = null,
    @SerialName("metadata_authority") val metadataAuthority: Int = 0,
    @SerialName("play_count") val playCount: Long = 0L,
    @SerialName("unique_listeners") val uniqueListeners: Int = 0,
    @SerialName("total_listened_sec") val totalListenedSec: Long = 0L,
    @SerialName("last_played_at") val lastPlayedAt: String? = null,
)

/** `get_admin_top_tracks` response wrapper. */
@Serializable
data class AdminTopTracksResponseDto(
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("window_days") val windowDays: Int = 30,
    @SerialName("items") val items: List<AdminTopTrackDto> = emptyList(),
)

/** Row from `admin_fleet_overview` returned inside `get_admin_fleet_overview`. */
@Serializable
data class AdminFleetRowDto(
    @SerialName("app_version") val appVersion: String = "unknown",
    @SerialName("version_code") val versionCode: Int = 0,
    @SerialName("platform") val platform: String = "unknown",
    @SerialName("build_flavor") val buildFlavor: String = "standard",
    @SerialName("online_devices_5m") val onlineDevices5m: Int = 0,
    @SerialName("playing_now_devices") val playingNowDevices: Int = 0,
    @SerialName("active_devices_24h") val activeDevices24h: Int = 0,
    @SerialName("active_devices_7d") val activeDevices7d: Int = 0,
    @SerialName("active_devices_30d") val activeDevices30d: Int = 0,
    @SerialName("total_registered_devices") val totalRegisteredDevices: Long = 0L,
    @SerialName("online_users_5m") val onlineUsers5m: Int = 0,
    @SerialName("dau_users_24h") val dauUsers24h: Int = 0,
    @SerialName("wau_users_7d") val wauUsers7d: Int = 0,
    @SerialName("mau_users_30d") val mauUsers30d: Int = 0,
    @SerialName("distinct_registered_users") val distinctRegisteredUsers: Long = 0L,
    @SerialName("latest_activity") val latestActivity: String? = null,
)

@Serializable
data class AdminFleetOverviewResponseDto(
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("fleet") val fleet: List<AdminFleetRowDto> = emptyList(),
)

/** Per-device row returned by `get_admin_listener_devices`. */
@Serializable
data class AdminListenerDeviceDto(
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("device_name") val deviceName: String? = null,
    @SerialName("platform") val platform: String = "unknown",
    @SerialName("app_version") val appVersion: String = "unknown",
    @SerialName("version_code") val versionCode: Int = 0,
    @SerialName("build_flavor") val buildFlavor: String = "standard",
    @SerialName("git_sha") val gitSha: String = "",
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("os_version") val osVersion: String? = null,
    @SerialName("architecture") val architecture: String? = null,
    @SerialName("first_seen_at") val firstSeenAt: String? = null,
    @SerialName("last_active_at") val lastActiveAt: String? = null,
    @SerialName("is_revoked") val isRevoked: Boolean = false,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("revoke_reason") val revokeReason: String? = null,
)

@Serializable
data class AdminListenerDevicesResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("devices") val devices: List<AdminListenerDeviceDto> = emptyList(),
)

/** One day of `get_admin_listener_activity` (from `user_listening_daily`). */
@Serializable
data class AdminListenerActivityDayDto(
    @SerialName("date") val date: String = "",
    @SerialName("plays") val plays: Long = 0L,
    @SerialName("listening_seconds") val listeningSeconds: Long = 0L,
    @SerialName("distinct_tracks") val distinctTracks: Int = 0,
)

@Serializable
data class AdminListenerActivityTotalsDto(
    @SerialName("plays") val plays: Long = 0L,
    @SerialName("listening_seconds") val listeningSeconds: Long = 0L,
    @SerialName("active_days") val activeDays: Int = 0,
)

@Serializable
data class AdminListenerBusiestDayDto(
    @SerialName("date") val date: String = "",
    @SerialName("plays") val plays: Long = 0L,
    @SerialName("listening_seconds") val listeningSeconds: Long = 0L,
)

/** `get_admin_listener_activity` response wrapper. */
@Serializable
data class AdminListenerActivityResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("window_days") val windowDays: Int = 30,
    @SerialName("activity") val activity: List<AdminListenerActivityDayDto> = emptyList(),
    @SerialName("totals") val totals: AdminListenerActivityTotalsDto = AdminListenerActivityTotalsDto(),
    @SerialName("busiest_day") val busiestDay: AdminListenerBusiestDayDto? = null,
)

/** One row of `get_admin_listener_history` (denormalized history snapshot). */
@Serializable
data class AdminListenerHistoryRowDto(
    @SerialName("client_event_id") val clientEventId: String = "",
    @SerialName("track_id") val trackId: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("artwork_url") val artworkUrl: String? = null,
    @SerialName("duration_sec") val durationSec: Int? = null,
    @SerialName("listened_duration_sec") val listenedDurationSec: Long = 0L,
    @SerialName("played_at") val playedAt: String? = null,
    @SerialName("play_counted") val playCounted: Boolean = false,
    @SerialName("source_context") val sourceContext: String? = null,
)

/** `get_admin_listener_history` response wrapper. */
@Serializable
data class AdminListenerHistoryResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("total_count") val totalCount: Long = 0L,
    @SerialName("items") val items: List<AdminListenerHistoryRowDto> = emptyList(),
)

/** One row of `get_admin_listener_top` tracks (this listener only). */
@Serializable
data class AdminListenerTopTrackDto(
    @SerialName("track_id") val trackId: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("thumb_url") val thumbUrl: String? = null,
    @SerialName("duration_sec") val durationSec: Int? = null,
    @SerialName("metadata_authority") val metadataAuthority: Int = 0,
    @SerialName("play_count") val playCount: Long = 0L,
    @SerialName("total_listened_sec") val totalListenedSec: Long = 0L,
    @SerialName("last_played_at") val lastPlayedAt: String? = null,
)

/** One row of `get_admin_listener_top` artists (this listener only). */
@Serializable
data class AdminListenerTopArtistDto(
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("play_count") val playCount: Long = 0L,
    @SerialName("total_listened_sec") val totalListenedSec: Long = 0L,
    @SerialName("thumb_url") val thumbUrl: String? = null,
)

/** `get_admin_listener_top` response wrapper. */
@Serializable
data class AdminListenerTopResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("window_days") val windowDays: Int = 30,
    @SerialName("tracks") val tracks: List<AdminListenerTopTrackDto> = emptyList(),
    @SerialName("artists") val artists: List<AdminListenerTopArtistDto> = emptyList(),
)

@Serializable
data class AdminListenerFavoriteTypeCountDto(
    @SerialName("item_type") val itemType: String = "",
    @SerialName("count") val count: Long = 0L,
)

@Serializable
data class AdminListenerPlaylistSummaryDto(
    @SerialName("id") val id: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("track_count") val trackCount: Long = 0L,
    @SerialName("is_public") val isPublic: Boolean = false,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** `get_admin_listener_library` response wrapper (counts + summaries only). */
@Serializable
data class AdminListenerLibraryResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("likes_count") val likesCount: Long = 0L,
    @SerialName("favorites_by_type") val favoritesByType: List<AdminListenerFavoriteTypeCountDto> = emptyList(),
    @SerialName("library_tracks_count") val libraryTracksCount: Long = 0L,
    @SerialName("podcasts_in_progress") val podcastsInProgress: Long = 0L,
    @SerialName("playlists") val playlists: List<AdminListenerPlaylistSummaryDto> = emptyList(),
)

/** `get_admin_listener_presence` response wrapper (live lease snapshot). */
@Serializable
data class AdminListenerPresenceResponseDto(
    @SerialName("user_id") val userId: String = "",
    @SerialName("computed_at") val computedAt: String? = null,
    @SerialName("is_live") val isLive: Boolean = false,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_name") val deviceName: String? = null,
    @SerialName("platform") val platform: String? = null,
    @SerialName("track_id") val trackId: String? = null,
    @SerialName("track_title") val trackTitle: String? = null,
    @SerialName("artist_name") val artistName: String? = null,
    @SerialName("artwork_url") val artworkUrl: String? = null,
    @SerialName("position_ms") val positionMs: Long? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("is_playing") val isPlaying: Boolean = false,
    @SerialName("captured_at") val capturedAt: String? = null,
)

/**
 * Plane F Supabase RPC transport for companion handoff, k-anonymous home shelves,
 * and admin-gated analytics/fleet RPCs.
 */
class PlaneFCompanionClient(
    private val executor: SupabaseRpcExecutor,
    private val json: Json = SupabaseRpcExecutor.DefaultJson,
) {
    suspend fun updateActiveSessionV5(
        deviceId: String,
        deviceName: String,
        platform: String,
        isPlaying: Boolean,
        trackId: String,
        positionMs: Long = 0L,
        durationMs: Long? = null,
        playbackRate: Float = 1.0f,
        sourceContext: String = "unknown",
        sourceId: String? = null,
        trackTitle: String? = null,
        artistName: String? = null,
        artworkUrl: String? = null,
        queueTrackIds: List<String>? = null,
        queueIndex: Int = 0,
        shuffleEnabled: Boolean = false,
        repeatMode: String = "off",
    ): RpcResult<UpdateActiveSessionV5Response> {
        val body = buildJsonObject {
            put("p_device_id", deviceId)
            put("p_device_name", deviceName)
            put("p_platform", platform)
            put("p_is_playing", isPlaying)
            put("p_track_id", trackId)
            put("p_position_ms", positionMs)
            put("p_duration_ms", durationMs)
            put("p_playback_rate", playbackRate)
            put("p_source_context", sourceContext)
            put("p_source_id", sourceId)
            put("p_track_title", trackTitle)
            put("p_artist_name", artistName)
            put("p_artwork_url", artworkUrl)
            if (queueTrackIds != null) put("p_queue_track_ids", json.encodeToJsonElement(queueTrackIds))
            else put("p_queue_track_ids", null as String?)
            put("p_queue_index", queueIndex)
            put("p_shuffle_enabled", shuffleEnabled)
            put("p_repeat_mode", repeatMode)
        }
        return executor.invoke("update_active_session_v5", json.encodeToString(body), deviceId) { root ->
            json.decodeFromJsonElement<UpdateActiveSessionV5Response>(root)
        }
    }

    suspend fun fetchActiveSessionV5(
        excludeDeviceId: String? = null,
        includeCatalog: Boolean = true,
    ): RpcResult<FetchActiveSessionV5Response> {
        val body = buildJsonObject {
            put("p_exclude_device_id", excludeDeviceId)
            put("p_include_catalog", includeCatalog)
        }
        return executor.invoke("fetch_active_session_v5", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<FetchActiveSessionV5Response>(root)
        }
    }

    suspend fun getHybridHomeShelves(
        tzOffsetMin: Int = 0,
        daypart: String? = null,
        limitPerShelf: Int = 20,
        ifModifiedSince: String? = null,
    ): RpcResult<GetHybridHomeShelvesResponse> {
        val body = buildJsonObject {
            put("p_tz_offset_min", tzOffsetMin)
            put("p_daypart", daypart)
            put("p_limit_per_shelf", limitPerShelf)
            put("p_if_modified_since", ifModifiedSince)
        }
        return executor.invoke("get_hybrid_home_shelves", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<GetHybridHomeShelvesResponse>(root)
        }
    }

    suspend fun getAdminDashboardStats(): RpcResult<AdminDashboardStatsDto> =
        executor.invoke("get_admin_dashboard_stats", "{}") { root ->
            json.decodeFromJsonElement<AdminDashboardStatsDto>(root)
        }

    suspend fun getAdminEdgeComputeStats(): RpcResult<JsonObject> =
        executor.invoke("get_admin_edge_compute_stats", "{}") { it }

    suspend fun getAdminTopTracks(limit: Int = 25, windowDays: Int = 30): RpcResult<AdminTopTracksResponseDto> {
        val body = buildJsonObject {
            put("p_limit", limit)
            put("p_window_days", windowDays)
        }
        return executor.invoke("get_admin_top_tracks", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminTopTracksResponseDto>(root)
        }
    }

    suspend fun getAdminFleetOverview(): RpcResult<JsonObject> =
        executor.invoke("get_admin_fleet_overview", "{}") { it }

    suspend fun getAdminFleetOverviewTyped(): RpcResult<AdminFleetOverviewResponseDto> =
        executor.invoke("get_admin_fleet_overview", "{}") { root ->
            json.decodeFromJsonElement<AdminFleetOverviewResponseDto>(root)
        }

    suspend fun getAdminListenerDevices(userId: String): RpcResult<AdminListenerDevicesResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
        }
        return executor.invoke("get_admin_listener_devices", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerDevicesResponseDto>(root)
        }
    }

    suspend fun getAdminListenerActivity(
        userId: String,
        windowDays: Int = 30,
    ): RpcResult<AdminListenerActivityResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
            put("p_days", windowDays)
        }
        return executor.invoke("get_admin_listener_activity", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerActivityResponseDto>(root)
        }
    }

    suspend fun getAdminListenerHistory(
        userId: String,
        limit: Int = 50,
        offset: Int = 0,
    ): RpcResult<AdminListenerHistoryResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
            put("p_limit", limit)
            put("p_offset", offset)
        }
        return executor.invoke("get_admin_listener_history", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerHistoryResponseDto>(root)
        }
    }

    suspend fun getAdminListenerTop(
        userId: String,
        limit: Int = 10,
        windowDays: Int = 30,
    ): RpcResult<AdminListenerTopResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
            put("p_limit", limit)
            put("p_window_days", windowDays)
        }
        return executor.invoke("get_admin_listener_top", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerTopResponseDto>(root)
        }
    }

    suspend fun getAdminListenerLibrary(userId: String): RpcResult<AdminListenerLibraryResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
        }
        return executor.invoke("get_admin_listener_library", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerLibraryResponseDto>(root)
        }
    }

    suspend fun getAdminListenerPresence(userId: String): RpcResult<AdminListenerPresenceResponseDto> {
        val body = buildJsonObject {
            put("p_user_id", userId)
        }
        return executor.invoke("get_admin_listener_presence", json.encodeToString(body)) { root ->
            json.decodeFromJsonElement<AdminListenerPresenceResponseDto>(root)
        }
    }

    /**
     * Appends an audit row via `log_admin_action` (#527 cloud step). Role
     * changes are already audited atomically inside `set_user_admin_role`;
     * this is for future admin write paths that need their own trail entry.
     * The actor is taken from `auth.uid()` server-side, never from params.
     */
    suspend fun logAdminAction(
        action: String,
        targetId: String? = null,
        metadata: JsonObject = JsonObject(emptyMap()),
    ): RpcResult<JsonObject> {
        val body = buildJsonObject {
            put("p_action", action)
            put("p_target_id", targetId)
            put("p_metadata", metadata)
        }
        return executor.invoke("log_admin_action", json.encodeToString(body)) { it }
    }
}
