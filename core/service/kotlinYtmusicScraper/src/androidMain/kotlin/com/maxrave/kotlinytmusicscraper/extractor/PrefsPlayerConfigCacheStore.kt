package com.maxrave.kotlinytmusicscraper.extractor

import android.content.Context
import android.content.SharedPreferences

/**
 * Durable [InnerTubeXVideoExtractor.PlayerConfigCacheStore] backed by [SharedPreferences].
 *
 * All reads/writes occur on `Dispatchers.IO` inside the video extraction runtime so
 * the 3-key config cache (`json`, `cached_at_ms`, `source_url`, `etag`) persists across
 * process restarts without DataStore schema/Flow overhead.
 */
class PrefsPlayerConfigCacheStore(
    private val prefs: SharedPreferences,
) : InnerTubeXVideoExtractor.PlayerConfigCacheStore {
    constructor(context: Context, name: String = PREFS_NAME) : this(
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE),
    )

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getLong(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null

    override fun putString(
        key: String,
        value: String,
    ) {
        prefs.edit().putString(key, value).apply()
    }

    override fun putLong(
        key: String,
        value: Long,
    ) {
        prefs.edit().putLong(key, value).apply()
    }

    companion object {
        const val PREFS_NAME = "innertubex_player_config"
    }
}
