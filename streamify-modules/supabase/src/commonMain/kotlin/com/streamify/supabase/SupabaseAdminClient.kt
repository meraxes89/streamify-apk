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

    private const val PROFILE_SELECT =
        "id,email,display_name,avatar_url,bio,is_admin,is_private,total_plays,listening_seconds,favorite_genre,top_track,created_at,last_active_at"

    /**
     * One server page of listener profiles (#527 Phase 2): [query] is matched
     * server-side with `ilike` over display name and email, [offset]/[limit]
     * page through the result, and the exact total comes back in
     * [AdminUsersPage.totalCount] via `Prefer: count=exact`.
     */
    suspend fun getUsersPage(query: String, offset: Int, limit: Int = 50): Result<AdminUsersPage> =
        withContext(ioDispatcher) {
            try {
                if (!SupabaseClient.isAdmin) {
                    return@withContext Result.failure(IllegalStateException("Admin privileges required"))
                }
                val sanitized = sanitizeSearchQuery(query)
                val resp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                    parameter("select", PROFILE_SELECT)
                    parameter("order", "last_active_at.desc.nullslast")
                    parameter("limit", limit.toString())
                    parameter("offset", offset.coerceAtLeast(0).toString())
                    if (sanitized.isNotEmpty()) {
                        parameter("or", "(display_name.ilike.*$sanitized*,email.ilike.*$sanitized*)")
                    }
                    header("apikey", SupabaseConfig.ANON_KEY)
                    header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                    header("Prefer", "count=exact")
                }
                if (resp.status.isSuccess()) {
                    val users = json.decodeFromString<List<UserProfile>>(resp.bodyAsText())
                    Result.success(AdminUsersPage(users = users, totalCount = parseContentRangeCount(resp.headers["content-range"])))
                } else {
                    Result.failure(Exception("HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Result.failure(e)
            }
        }

    /**
     * One listener profile by id for the full-screen listener profile.
     * Same admin gate and column set as [getUsersPage]; a missing row is a
     * null success so the screen can render its own not-found state.
     */
    suspend fun getUserById(userId: String): Result<UserProfile?> =
        withContext(ioDispatcher) {
            try {
                if (!SupabaseClient.isAdmin) {
                    return@withContext Result.failure(IllegalStateException("Admin privileges required"))
                }
                val resp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/profiles") {
                    parameter("select", PROFILE_SELECT)
                    parameter("id", "eq.${sanitizeIdentifier(userId)}")
                    parameter("limit", "1")
                    header("apikey", SupabaseConfig.ANON_KEY)
                    header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                }
                if (resp.status.isSuccess()) {
                    val users = json.decodeFromString<List<UserProfile>>(resp.bodyAsText())
                    Result.success(users.firstOrNull())
                } else {
                    Result.failure(Exception("HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Result.failure(e)
            }
        }

    /**
     * Recent `admin_audit_log` entries touching [userId] — actions taken ON
     * them (`target_id`, written atomically by `set_user_admin_role`) and,
     * for admins, actions taken BY them (`actor_id`). The table is
     * admin-select under FORCE RLS; newest first, capped at [limit].
     */
    suspend fun getAuditTrailForUser(userId: String, limit: Int = 20): Result<List<AdminAuditLogEntryDto>> =
        withContext(ioDispatcher) {
            try {
                if (!SupabaseClient.isAdmin) {
                    return@withContext Result.failure(IllegalStateException("Admin privileges required"))
                }
                val resp = SupabaseClient.httpClient.get("${SupabaseConfig.SUPABASE_URL}/rest/v1/admin_audit_log") {
                    parameter("select", "id,actor_id,action,target_id,metadata,created_at")
                    val safeId = sanitizeIdentifier(userId)
                    parameter("or", "(actor_id.eq.$safeId,target_id.eq.$safeId)")
                    parameter("order", "created_at.desc")
                    parameter("limit", limit.coerceIn(1, 100).toString())
                    header("apikey", SupabaseConfig.ANON_KEY)
                    header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                }
                if (resp.status.isSuccess()) {
                    Result.success(json.decodeFromString<List<AdminAuditLogEntryDto>>(resp.bodyAsText()))
                } else {
                    Result.failure(Exception("HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Result.failure(e)
            }
        }

    /** Strips PostgREST `or`/`ilike` syntax characters so user input cannot break the filter. */
    private fun sanitizeSearchQuery(query: String): String =
        query.trim().filterNot { it in setOf('%', '_', '*', ',', '(', ')', '\\') }

    /** Keeps only characters a UUID-ish identifier can contain, so it cannot inject PostgREST filter syntax. */
    private fun sanitizeIdentifier(raw: String): String =
        raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun parseContentRangeCount(headerVal: String?): Long {
        if (headerVal == null) return 0L
        val parts = headerVal.split("/")
        return if (parts.size == 2) parts[1].toLongOrNull() ?: 0L else 0L
    }

    /**
     * Changes a listener's admin flag through the `set_user_admin_role` RPC
     * (#527 cloud step): the RPC rejects self-demotion and writes the
     * `admin_audit_log` row in the same transaction, so the client never
     * PATCHes `profiles.is_admin` directly.
     */
    suspend fun setUserAdminRole(userId: String, isAdmin: Boolean): Result<Boolean> = withContext(ioDispatcher) {
        try {
            if (!SupabaseClient.isAdmin) {
                return@withContext Result.failure(IllegalStateException("Admin privileges required"))
            }
            val body = buildJsonObject {
                put("target_user_id", userId)
                put("new_admin_status", isAdmin)
            }.toString()

            val resp = SupabaseClient.httpClient.post("${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/set_user_admin_role") {
                header("apikey", SupabaseConfig.ANON_KEY)
                header("Authorization", "Bearer ${SupabaseClient.getAuthToken()}")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (resp.status.isSuccess()) {
                Result.success(resp.bodyAsText().trim() == "true")
            } else {
                Result.failure(Exception("HTTP ${resp.status.value}: ${resp.bodyAsText()}"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }
}
