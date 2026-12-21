package com.maxrave.simpmusic.viewModel

/**
 * Convenience cache for the caller's active unmaterialized generic Blend invite URL.
 *
 * The backend stores only `token_hash` (SHA-256) in `public.playlist_invites`, so it cannot
 * reconstruct `raw_token` on repeat calls. Caching `(inviteId, inviteUrl, expiresAtIso)` scoped
 * to `userId` lets the client pass `p_existing_invite_id` and reuse the already-shared link
 * across sheet dismiss/re-open without rotating `token_hash`.
 */
data class CachedGenericBlendInvite(
    val userId: String,
    val inviteId: String,
    val inviteUrl: String,
    val tokenHash: String,
    val expiresAtIso: String? = null,
)

interface GenericBlendInviteCache {
    fun get(userId: String): CachedGenericBlendInvite?

    fun put(entry: CachedGenericBlendInvite)

    fun clear(userId: String? = null)
}

/**
 * Default in-memory [GenericBlendInviteCache] that automatically evicts the previous user's
 * entry whenever a different `userId` reads or writes.
 */
class InMemoryGenericBlendInviteCache : GenericBlendInviteCache {
    private var entry: CachedGenericBlendInvite? = null

    override fun get(userId: String): CachedGenericBlendInvite? {
        val current = entry ?: return null
        if (current.userId != userId) {
            entry = null
            return null
        }
        return current
    }

    override fun put(entry: CachedGenericBlendInvite) {
        this.entry = entry
    }

    override fun clear(userId: String?) {
        if (userId == null || entry?.userId == userId) {
            entry = null
        }
    }
}
