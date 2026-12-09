package com.streamify.supabase

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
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

/**
 * Privileged Admin Operations client.
 *
 * Dashboard stats and top tracks come from the `is_admin()`-gated Plane F RPCs
 * (`PlaneFCompanionClient.getAdminDashboardStats` / `getAdminTopTracks`); this
 * client keeps only the PostgREST reads/writes with no RPC equivalent. Jam
 * rooms, track comments, and broadcasts moved to MetroServer, Innertube, and
 * signed `RemoteAnnouncementSource` respectively — their stub functions were
 * removed with the Admin Command Center redesign (#527).
 */
object SupabaseAdminClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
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
            if (e is CancellationException) throw e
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
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }
}
