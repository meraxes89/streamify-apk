package com.streamify.supabase

import kotlinx.browser.localStorage
import kotlinx.browser.sessionStorage
import kotlinx.serialization.json.Json

internal actual object PlatformTokenStore {
    private const val KEY_SESSION_JSON = "streamify_stored_auth_session_v2"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    actual fun init(context: Any?) {
        // Browser sessionStorage requires no context.
    }

    actual fun load(): StoredAuthSession? {
        val sessionRaw = sessionStorage.getItem(KEY_SESSION_JSON)
        if (!sessionRaw.isNullOrBlank()) {
            return runCatching { json.decodeFromString<StoredAuthSession>(sessionRaw) }.getOrNull()
        }
        // Migrate any legacy localStorage entry into tab-scoped sessionStorage and scrub localStorage
        val legacyRaw = localStorage.getItem(KEY_SESSION_JSON) ?: return null
        val migrated = runCatching { json.decodeFromString<StoredAuthSession>(legacyRaw) }.getOrNull()
        localStorage.removeItem(KEY_SESSION_JSON)
        if (migrated != null) {
            save(migrated)
        }
        return migrated
    }

    actual fun save(session: StoredAuthSession) {
        runCatching {
            val encoded = json.encodeToString(StoredAuthSession.serializer(), session)
            sessionStorage.setItem(KEY_SESSION_JSON, encoded)
            localStorage.removeItem(KEY_SESSION_JSON)
        }
    }

    actual fun clear() {
        sessionStorage.removeItem(KEY_SESSION_JSON)
        localStorage.removeItem(KEY_SESSION_JSON)
    }
}
