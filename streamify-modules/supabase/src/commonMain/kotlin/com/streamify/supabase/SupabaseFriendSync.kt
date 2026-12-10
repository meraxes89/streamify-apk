package com.streamify.supabase

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Universal Supabase Friend Activity & Presence Sync Engine.
 * Spotify-Desktop style live friend activity stream with Jam room joins.
 */
object SupabaseFriendSync {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Serializable
    private data class LivePresenceRow(
        @SerialName("user_id") val userId: String = "",
        @SerialName("track_id") val trackId: String? = null,
        @SerialName("track_title") val trackTitle: String? = null,
        @SerialName("artist_name") val artistName: String? = null,
        @SerialName("artwork_url") val artworkUrl: String? = null,
        @SerialName("is_playing") val isPlaying: Boolean = false,
        @SerialName("effective_position_ms") val effectivePositionMs: Long = 0L,
        @SerialName("duration_ms") val durationMs: Long? = null,
    )

    /**
     * Formats a human-readable `"Title - Artist"` label for `profiles.top_track`, returning `""`
     * when [title] is blank or placeholder text.
     */
    fun formatProfileTopTrack(
        title: String,
        artist: String?,
    ): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return ""
        val cleanArtist = artist?.trim().orEmpty()
        return if (cleanArtist.isEmpty()) cleanTitle else "$cleanTitle - $cleanArtist"
    }

    /**
     * Reports user playback activity:
     * Increments monotonic listener statistics in `profiles` (`listening_seconds`, `total_plays`).
     * Does NOT overwrite `profiles.top_track` with the currently-started song unless [topTrack] is
     * explicitly supplied by an aggregate top-track calculation.
     */
    suspend fun reportPlayback(
        trackId: String,
        title: String,
        artist: String,
        coverUrl: String = "",
        durationSec: Int = 0,
        positionMs: Long = 0L,
        isPlaying: Boolean = true,
        currentHour: Int = 12,
        @Suppress("UNUSED_PARAMETER") userId: String? = null,
        topTrack: String = "",
    ): Result<Boolean> = withContext(ioDispatcher) {
        try {
            if (!SupabaseClient.hasValidUserSession()) {
                return@withContext Result.failure(IllegalStateException("Not authenticated"))
            }
            val sessionUserId = SupabaseClient.currentUser.value?.id
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.startsWith("guest") }
                ?: return@withContext Result.failure(IllegalStateException("Not authenticated"))

            // Increment monotonic listener statistics in `profiles` (listening_seconds, total_plays)
            val rpcPayload = buildJsonObject {
                put("p_listening_seconds", (positionMs / 1000).toInt().coerceAtLeast(0))
                put("p_total_plays", 1)
                put("p_top_track", topTrack)
                put("p_user_id", sessionUserId)
            }.toString()

            val resp = SupabaseClient.httpClient.post("${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/upsert_user_telemetry") {
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                contentType(ContentType.Application.Json)
                setBody(rpcPayload)
            }

            if (resp.status.isSuccess()) {
                Result.success(true)
            } else {
                Result.failure(Exception("upsert_user_telemetry failed HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    /**
     * Updates `profiles.top_track` in Supabase using the listener's real aggregated top track
     * label (leaving monotonic `listening_seconds` and `total_plays` untouched via `GREATEST`).
     */
    suspend fun syncProfileTopTrack(topTrack: String): Result<Boolean> = withContext(ioDispatcher) {
        val clean = topTrack.trim()
        if (clean.isEmpty()) {
            return@withContext Result.success(false)
        }
        try {
            if (!SupabaseClient.hasValidUserSession()) {
                return@withContext Result.failure(IllegalStateException("Not authenticated"))
            }
            val sessionUserId = SupabaseClient.currentUser.value?.id
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.startsWith("guest") }
                ?: return@withContext Result.failure(IllegalStateException("Not authenticated"))

            val rpcPayload = buildJsonObject {
                put("p_listening_seconds", 0)
                put("p_total_plays", 0)
                put("p_top_track", clean)
                put("p_user_id", sessionUserId)
            }.toString()

            val resp = SupabaseClient.httpClient.post("${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/upsert_user_telemetry") {
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                contentType(ContentType.Application.Json)
                setBody(rpcPayload)
            }

            if (resp.status.isSuccess()) {
                Result.success(true)
            } else {
                Result.failure(Exception("upsert_user_telemetry failed HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    /**
     * Fetches real live friend activity from `v_live_presence` joined with `profiles`.
     * Returns an empty list when unauthenticated or when no friends have active live sessions.
     */
    suspend fun fetchLiveFriendActivity(): List<FriendActivityItem> = withContext(ioDispatcher) {
        if (!SupabaseClient.hasValidUserSession()) {
            return@withContext emptyList()
        }
        try {
            val currentUserId = SupabaseClient.currentUser.value?.id
            val presenceResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/v_live_presence") {
                parameter("select", "user_id,track_id,track_title,artist_name,artwork_url,is_playing,effective_position_ms,duration_ms")
                parameter("is_playing", "eq.true")
                if (!currentUserId.isNullOrBlank()) {
                    parameter("user_id", "neq.$currentUserId")
                }
                parameter("limit", "25")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
            }
            if (!presenceResp.status.isSuccess()) {
                return@withContext emptyList()
            }

            val liveRows = json.decodeFromString<List<LivePresenceRow>>(presenceResp.bodyAsText())
                .filter { row ->
                    row.isPlaying &&
                        row.userId.isNotBlank() &&
                        row.userId != currentUserId &&
                        (!row.trackTitle.isNullOrBlank() || !row.trackId.isNullOrBlank())
                }
            if (liveRows.isEmpty()) {
                return@withContext emptyList()
            }

            val profilesResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                parameter("select", "id,display_name,email,avatar_url,listening_seconds,total_plays,top_track")
                parameter("limit", "50")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
            }

            val profilesById = if (profilesResp.status.isSuccess()) {
                json.decodeFromString<List<UserProfile>>(profilesResp.bodyAsText()).associateBy { it.id }
            } else {
                emptyMap()
            }

            liveRows.map { row ->
                val prof = profilesById[row.userId]
                val listeningTime = when {
                    prof != null && prof.listeningSeconds > 0 -> {
                        val hrs = prof.listeningSeconds / 3600
                        val mins = (prof.listeningSeconds % 3600) / 60
                        if (hrs > 0) "${hrs}h ${mins}m listened" else "$mins mins listened"
                    }
                    prof != null && prof.totalPlays > 0 -> "${prof.totalPlays} plays"
                    else -> ""
                }
                FriendActivityItem(
                    userId = row.userId,
                    displayName = prof?.displayName?.ifBlank { null } ?: "Listener",
                    avatarUrl = prof?.avatarUrl ?: "",
                    trackTitle = row.trackTitle?.ifBlank { null } ?: row.trackId.orEmpty(),
                    trackArtist = row.artistName.orEmpty(),
                    coverUrl = row.artworkUrl.orEmpty(),
                    isLive = true,
                    jamCode = null,
                    timeAgo = "Listening now",
                    listeningTimeText = listeningTime,
                    positionMs = row.effectivePositionMs.coerceAtLeast(0L),
                    durationSec = ((row.durationMs ?: 0L) / 1000L).toInt().coerceAtLeast(0),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }
}
