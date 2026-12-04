package com.maxrave.simpmusic.data.discography

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CachedReleaseStub(
    val browseId: String,
    val title: String,
    val year: Int? = null,
    val isSingle: Boolean = false,
    val isCompilation: Boolean = false,
)

@Serializable
data class CachedArtistDiscography(
    val channelId: String,
    val artistName: String = "",
    val artworkUrl: String? = null,
    val updatedAtMs: Long,
    val headReleaseIds: List<String> = emptyList(),
    val isComplete: Boolean = false,
    val nextPendingReleaseIndex: Int = 0,
    val allReleaseStubs: List<CachedReleaseStub> = emptyList(),
    val tracks: List<MergedDiscographyTrack> = emptyList(),
)

@Serializable
private data class DiscographyCacheIndex(
    val lastAccessedMsByChannel: Map<String, Long> = emptyMap(),
)

class ArtistDiscographyCache(
    private val segmentWriter: BrainSegmentWriter,
    private val clockMs: () -> Long = {
        kotlin.time.Clock.System
            .now()
            .toEpochMilliseconds()
    },
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    suspend fun readIfValid(channelId: String): CachedArtistDiscography? {
        if (channelId.isBlank()) return null
        val raw = segmentWriter.readSnapshot(segmentKey(channelId)) ?: return null
        val decoded = runCatching { json.decodeFromString<CachedArtistDiscography>(raw) }.getOrNull() ?: return null
        if (clockMs() - decoded.updatedAtMs > TTL_MS) {
            return null
        }
        touchIndex(channelId, clockMs())
        return decoded
    }

    suspend fun save(entry: CachedArtistDiscography) {
        if (entry.channelId.isBlank()) return
        val now = clockMs()
        val stamped = entry.copy(updatedAtMs = now)
        segmentWriter.writeSnapshot(segmentKey(entry.channelId), json.encodeToString(stamped))
        touchIndex(entry.channelId, now)
    }

    suspend fun clear(channelId: String) {
        if (channelId.isBlank()) return
        segmentWriter.clearSegment(segmentKey(channelId))
        val index = readIndex()
        if (index.lastAccessedMsByChannel.containsKey(channelId)) {
            val updated = index.lastAccessedMsByChannel.toMutableMap().apply { remove(channelId) }
            segmentWriter.writeSnapshot(INDEX_SEGMENT, json.encodeToString(DiscographyCacheIndex(updated)))
        }
    }

    private suspend fun touchIndex(
        channelId: String,
        nowMs: Long,
    ) {
        val current = readIndex().lastAccessedMsByChannel.toMutableMap()
        current[channelId] = nowMs
        if (current.size > MAX_ARTISTS) {
            val toEvict =
                current.entries
                    .sortedBy { it.value }
                    .take(current.size - MAX_ARTISTS)
                    .map { it.key }
            for (evicted in toEvict) {
                current.remove(evicted)
                segmentWriter.clearSegment(segmentKey(evicted))
            }
        }
        segmentWriter.writeSnapshot(INDEX_SEGMENT, json.encodeToString(DiscographyCacheIndex(current)))
    }

    private suspend fun readIndex(): DiscographyCacheIndex {
        val raw = segmentWriter.readSnapshot(INDEX_SEGMENT) ?: return DiscographyCacheIndex()
        return runCatching { json.decodeFromString<DiscographyCacheIndex>(raw) }
            .getOrDefault(DiscographyCacheIndex())
    }

    private fun segmentKey(channelId: String): String = "discography_" + channelId.replace(Regex("""[^A-Za-z0-9_-]"""), "_")

    companion object {
        const val TTL_MS: Long = 72L * 60L * 60L * 1000L
        const val MAX_ARTISTS: Int = 64
        private const val INDEX_SEGMENT = "discography_cache_index"
    }
}