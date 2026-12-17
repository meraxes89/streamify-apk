package com.streamify.brain.adapter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
data class CachedAcousticFeature(
    val bpm: Int? = null,
    val energy: Float? = null,
)

/**
 * Sidecar cache of per-track acoustic features (`bpm`, `energy`) read/written on [Dispatchers.IO].
 * Avoids repeating `StreamRepository.getNewFormat()` (`Dispatchers.Main`) queries across
 * Taste Capsule distillations without touching `core/`.
 */
class AcousticFeatureCache(
    private val readSnapshot: (suspend () -> String?)? = null,
    private val writeSnapshot: (suspend (String) -> Unit)? = null,
    private val maxEntries: Int = MAX_CACHE_ENTRIES,
) {
    private val mutex = Mutex()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val mapSerializer = MapSerializer(String.serializer(), CachedAcousticFeature.serializer())
    private val entries = LinkedHashMap<String, CachedAcousticFeature>()
    private var loadedFromDisk = false

    suspend fun getBatch(videoIds: Collection<String>): Map<String, CachedAcousticFeature> {
        if (videoIds.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureLoadedLocked()
                val out = LinkedHashMap<String, CachedAcousticFeature>(videoIds.size)
                for (id in videoIds) {
                    val value = entries[id] ?: continue
                    // Touch for LRU ordering
                    entries.remove(id)
                    entries[id] = value
                    out[id] = value
                }
                out
            }
        }
    }

    suspend fun putAll(newEntries: Map<String, CachedAcousticFeature>) {
        if (newEntries.isEmpty()) return
        withContext(Dispatchers.IO) {
            val encodedToPersist =
                mutex.withLock {
                    ensureLoadedLocked()
                    var changed = false
                    for ((id, feature) in newEntries) {
                        val existing = entries[id]
                        if (existing != feature) {
                            entries.remove(id)
                            entries[id] = feature
                            changed = true
                        }
                    }
                    while (entries.size > maxEntries) {
                        val oldestKey = entries.keys.firstOrNull() ?: break
                        entries.remove(oldestKey)
                    }
                    if (changed && writeSnapshot != null) {
                        runCatching { json.encodeToString(mapSerializer, entries) }.getOrNull()
                    } else {
                        null
                    }
                }
            if (encodedToPersist != null && writeSnapshot != null) {
                runCatching { writeSnapshot.invoke(encodedToPersist) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val raw =
            runCatching { readSnapshot?.invoke() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return
        val decoded =
            runCatching { json.decodeFromString(mapSerializer, raw) }.getOrNull() ?: return
        for ((id, feature) in decoded) {
            entries[id] = feature
            if (entries.size >= maxEntries) break
        }
    }

    companion object {
        const val MAX_CACHE_ENTRIES = 1024
        const val DATASTORE_KEY = "streamify_capsule_acoustic_cache_v1"

        fun computeEnergy(
            bpm: Int?,
            loudnessDb: Float?,
        ): Float? {
            val tempo = bpm?.takeIf { it in 40..220 }?.let { ((it - 60) / 120.0).coerceIn(0.0, 1.0) }
            val loud = loudnessDb?.let { ((it + 20.0) / 20.0).coerceIn(0.0, 1.0) }
            return when {
                tempo != null && loud != null -> (tempo * 0.6 + loud * 0.4).toFloat()
                tempo != null -> tempo.toFloat()
                loud != null -> loud.toFloat()
                else -> null
            }
        }
    }
}
