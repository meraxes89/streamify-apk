package com.maxrave.simpmusic.data.lyrics

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Which sources the ladder asks, in what order, and whether word timing is held out for. */
data class LyricsLadderSettings(
    val enabledSources: Set<LyricsSource> = LyricsSource.offered.toSet(),
    val order: List<LyricsSource> = LyricsSource.offered,
    val prioritizeSyllableSync: Boolean = true,
) {
    /** The effective sequence: saved order brought current, restricted to enabled sources. */
    val sequence: List<LyricsSource> get() = LyricsSource.ordered(order).filter { it in enabledSources }

    companion object {
        val Default = LyricsLadderSettings()
    }
}

/**
 * Persists [LyricsLadderSettings] in one versioned segment snapshot, so the
 * ladder's choices survive restarts without a core DataStore key. A corrupt
 * snapshot is quarantined and rebuilt from defaults rather than remembered.
 */
class LyricsLadderSettingsStore(
    private val writer: BrainSegmentWriter?,
) {
    private val lock = Mutex()
    private var loaded = false

    private val _settings = MutableStateFlow(LyricsLadderSettings.Default)

    /** Current settings; [LyricsLadderSettings.Default] until [ensureLoaded] lands. */
    val settings: StateFlow<LyricsLadderSettings> = _settings.asStateFlow()

    suspend fun ensureLoaded() =
        lock.withLock {
            if (loaded) return@withLock
            loaded = true
            loadLocked()
        }

    suspend fun save(settings: LyricsLadderSettings) {
        ensureLoaded()
        _settings.value = settings
        lock.withLock { persistLocked(settings) }
    }

    private suspend fun loadLocked() {
        val target = writer ?: return
        val raw = runCatching { target.readSnapshot(SEGMENT_SETTINGS) }.getOrNull() ?: return
        val parsed =
            runCatching { json.decodeFromString(PersistedSettings.serializer(), raw) }.getOrNull()
        if (parsed == null || parsed.version !in 1..PersistedSettings.CURRENT_VERSION) {
            runCatching { target.quarantineCorruptSnapshot(SEGMENT_SETTINGS, raw) }
            runCatching { target.clearSegment(SEGMENT_SETTINGS) }
            return
        }
        val savedEnabled =
            parsed.enabled
                .mapNotNull { name ->
                    runCatching { LyricsSource.valueOf(name) }.getOrNull()
                }.filterNot { it.hidden }
                .toSet()
        val savedOrder =
            parsed.order
                .mapNotNull { name ->
                    runCatching { LyricsSource.valueOf(name) }.getOrNull()
                }
        val migrated = parsed.version < PersistedSettings.CURRENT_VERSION
        val newlyAdded =
            if (migrated && savedOrder.isNotEmpty()) {
                val known = savedOrder.toSet()
                LyricsSource.offered.filter { it !in known }
            } else {
                emptyList()
            }
        val loadedSettings =
            LyricsLadderSettings(
                enabledSources = (savedEnabled + newlyAdded).ifEmpty { LyricsSource.offered.toSet() },
                order = if (migrated) LyricsSource.ordered(savedOrder) else savedOrder.ifEmpty { LyricsSource.offered },
                prioritizeSyllableSync = parsed.prioritizeSyllableSync,
            )
        _settings.value = loadedSettings
        if (migrated) persistLocked(loadedSettings)
    }

    private suspend fun persistLocked(settings: LyricsLadderSettings) {
        val target = writer ?: return
        val snapshot =
            PersistedSettings(
                enabled = settings.enabledSources.map { it.name },
                order = settings.order.map { it.name },
                prioritizeSyllableSync = settings.prioritizeSyllableSync,
            )
        runCatching {
            target.writeSnapshot(SEGMENT_SETTINGS, json.encodeToString(PersistedSettings.serializer(), snapshot))
        }
    }

    @Serializable
    private data class PersistedSettings(
        val version: Int = CURRENT_VERSION,
        val enabled: List<String> = emptyList(),
        val order: List<String> = emptyList(),
        val prioritizeSyllableSync: Boolean = true,
    ) {
        companion object {
            const val CURRENT_VERSION = 2
        }
    }

    companion object {
        const val SEGMENT_SETTINGS = "lyrics_ladder_settings"

        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}