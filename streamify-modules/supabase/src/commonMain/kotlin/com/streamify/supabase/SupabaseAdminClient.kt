package com.streamify.supabase

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Privileged Admin Operations client.
 * Calls backend PostgREST endpoints and Edge Functions guarded by server-side verification.
 */
object SupabaseAdminClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun getAdminTelemetry(): Result<AdminTelemetry> = withContext(ioDispatcher) {
        if (!SupabaseClient.isAdmin || !SupabaseClient.hasValidUserSession()) {
            return@withContext Result.failure(IllegalStateException("Admin privileges required"))
        }

        try {
            val requestMark = TimeSource.Monotonic.markNow()

            // 1. Fetch user count & plays
            val usersResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                parameter("select", "id,total_plays,last_active_at")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
            }

            // 2. Fetch tracks count
            val tracksResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/tracks") {
                parameter("select", "id")
                parameter("limit", "1")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                header("Prefer", "count=exact")
            }

            // 3. Fetch playlists count
            val playlistsResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/playlists") {
                parameter("select", "id")
                parameter("limit", "1")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                header("Prefer", "count=exact")
            }

            // 4. Collaborative Jam sessions now handled via MetroServer WebSockets
            val jamList = emptyList<CloudListeningSession>()

            // 5. Song comments handled natively via Innertube / YouTube Music
            val commentsList = emptyList<AdminCommentItem>()

            // 6. Fetch user likes count
            val likesResp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/user_likes") {
                parameter("select", "user_id")
                parameter("limit", "1")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                header("Prefer", "count=exact")
            }

            val latency = requestMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)

            val usersOk = usersResp.status.isSuccess()
            val tracksOk = tracksResp.status.isSuccess()
            val playlistsOk = playlistsResp.status.isSuccess()
            val likesOk = likesResp.status.isSuccess()

            if (!usersOk && !tracksOk && !playlistsOk && !likesOk) {
                return@withContext Result.failure(
                    Exception(
                        "Admin telemetry failed across all queries " +
                            "(profiles=${usersResp.status.value}, tracks=${tracksResp.status.value}, " +
                            "playlists=${playlistsResp.status.value}, likes=${likesResp.status.value})"
                    )
                )
            }

            val profilesList = if (usersOk) {
                json.decodeFromString<List<UserProfile>>(usersResp.bodyAsText())
            } else emptyList()

            val cutoff24h = Clock.System.now() - 24.hours
            val totalPlays = profilesList.sumOf { it.totalPlays.toLong() }
            val dau24h = profilesList.count { profile ->
                val raw = profile.lastActiveAt.trim()
                if (raw.isBlank()) return@count false
                runCatching { Instant.parse(raw) >= cutoff24h }.getOrDefault(false)
            }

            fun parseContentRangeCount(headerVal: String?): Int {
                if (headerVal == null) return 0
                val parts = headerVal.split("/")
                return if (parts.size == 2) parts[1].toIntOrNull() ?: 0 else 0
            }

            val totalTracks = if (tracksOk) parseContentRangeCount(tracksResp.headers["content-range"]) else 0
            val totalPlaylists = if (playlistsOk) parseContentRangeCount(playlistsResp.headers["content-range"]) else 0
            val totalLikes = if (likesOk) parseContentRangeCount(likesResp.headers["content-range"]) else 0
            val allHealthy = usersOk && tracksOk && playlistsOk && likesOk

            Result.success(
                AdminTelemetry(
                    totalUsers = profilesList.size,
                    totalTracks = totalTracks,
                    totalPlaylists = totalPlaylists,
                    activeJamSessions = jamList.size,
                    totalComments = commentsList.size,
                    totalLikes = totalLikes,
                    totalPlays = totalPlays,
                    dau24h = dau24h,
                    serverStatus = if (allHealthy) "Operational" else "Degraded",
                    rpcHealthy = allHealthy,
                    engineMode = "PostgreSQL 15 + pgvector",
                    latencyMs = latency
                )
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    suspend fun getUsers(): Result<List<UserProfile>> = withContext(ioDispatcher) {
        try {
            val resp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                parameter("select", "id,email,display_name,avatar_url,bio,is_admin,total_plays,listening_seconds,favorite_genre,top_track,last_active_at")
                parameter("order", "last_active_at.desc.nullslast")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
            }
            if (resp.status.isSuccess()) {
                val users = json.decodeFromString<List<UserProfile>>(resp.bodyAsText())
                Result.success(users)
            } else {
                Result.failure(Exception("HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setUserAdminRole(userId: String, isAdmin: Boolean): Result<Boolean> = withContext(ioDispatcher) {
        try {
            val body = buildJsonObject {
                put("is_admin", isAdmin)
            }.toString()

            val resp = SupabaseClient.httpClient.patch("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                parameter("id", "eq.$userId")
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            Result.success(resp.status.isSuccess())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getJamSessions(): Result<List<CloudListeningSession>> = withContext(ioDispatcher) {
        // Collaborative playback migrated to MetroServer WebSockets
        Result.success(emptyList())
    }

    suspend fun terminateJamSession(sessionId: String): Result<Boolean> = withContext(ioDispatcher) {
        Result.success(true)
    }

    suspend fun getRecentComments(limit: Int = 50): Result<List<AdminCommentItem>> = withContext(ioDispatcher) {
        // Track comments migrated natively to Innertube / YouTube Music
        Result.success(emptyList())
    }

    suspend fun deleteComment(commentId: String): Result<Boolean> = withContext(ioDispatcher) {
        Result.success(true)
    }

    suspend fun getBroadcasts(): Result<List<AdminBroadcastItem>> = withContext(ioDispatcher) {
        // App announcements migrated to cryptographically signed RemoteAnnouncementSource
        Result.success(emptyList())
    }

    suspend fun createBroadcast(message: String): Result<Boolean> = withContext(ioDispatcher) {
        Result.success(true)
    }

    suspend fun getTopSongs(limit: Int = 30): Result<List<CloudTrack>> = withContext(ioDispatcher) {
        try {
            val resp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/tracks") {
                parameter("select", "id,title,artist,album,duration_sec,cover_url,play_count,like_count")
                parameter("order", "play_count.desc,like_count.desc")
                parameter("limit", limit.toString())
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
            }
            if (resp.status.isSuccess()) {
                val list = json.decodeFromString<List<CloudTrack>>(resp.bodyAsText())
                Result.success(list)
            } else {
                Result.failure(Exception("HTTP ${resp.status.value}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
