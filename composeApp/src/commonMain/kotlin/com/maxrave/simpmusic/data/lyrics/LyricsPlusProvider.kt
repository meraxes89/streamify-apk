package com.maxrave.simpmusic.data.lyrics

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Syllable-timed lyrics from LyricsPlus (the YouLy+ backend), aggregated over
 * Apple/QQ/Musixmatch with the finest timing of the ladder. Hosting is
 * volunteer mirrors, most of them down at any moment, so all mirrors are
 * raced and the first *usable* answer wins; the winner is remembered so the
 * next track goes straight to a host that was up a minute ago.
 */
internal object LyricsPlusProvider {
    private val MIRRORS =
        listOf(
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.workers.dev",
            "https://lyricsplus-seven.vercel.app",
            "https://lyrics-plus-backend.vercel.app",
        )

    private val lastGoodLock = Mutex()
    private var lastGood: String? = null

    suspend fun lyrics(
        query: LyricsQuery,
        isrc: String?,
        http: LyricsHttp,
    ): List<LyricLine>? =
        coroutineScope {
            val remembered = lastGoodLock.withLock { lastGood }
            val hosts =
                remembered?.let { listOf(it) + MIRRORS.filterNot { mirror -> mirror == it } }
                    ?: MIRRORS

            val pending =
                hosts
                    .map { host ->
                        host to async { fetch(host, query, isrc, http) }
                    }.toMutableList()

            try {
                while (pending.isNotEmpty()) {
                    val (host, lines) =
                        select {
                            pending.forEach { (host, job) -> job.onAwait { host to it } }
                        }
                    pending.removeAll { it.first == host }
                    if (!lines.isNullOrEmpty()) {
                        lastGoodLock.withLock { lastGood = host }
                        return@coroutineScope lines
                    }
                }
                null
            } finally {
                pending.forEach { it.second.cancel() }
            }
        }

    private suspend fun fetch(
        host: String,
        query: LyricsQuery,
        isrc: String?,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val params =
            buildList {
                add("title" to query.title)
                add("artist" to query.artist)
                val seconds = query.durationMs / 1000
                if (seconds > 0) add("duration" to seconds.toString())
                if (!query.album.isNullOrBlank()) add("album" to query.album)
                // Alongside the name, not instead of it: this backend
                // aggregates catalogues with no ISRC index.
                if (!isrc.isNullOrBlank()) add("isrc" to isrc)
            }
        val body = http.get(LyricsHttp.url("$host/v2/lyrics/get", *params.toTypedArray())) ?: return null
        val response =
            runCatching { LyricsHttp.json.decodeFromString<Response>(body) }.getOrNull()
                ?: return null
        return parse(response).takeIf { it.isNotEmpty() }
    }

    fun parse(response: Response): List<LyricLine> {
        val sung =
            response.lyrics
                .orEmpty()
                .mapNotNull { line ->
                    val start = line.time ?: return@mapNotNull null
                    val words = mergeSyllables(line.syllabus.orEmpty())
                    val built =
                        when {
                            words.isNotEmpty() -> {
                                LyricLine(
                                    timeMs = minOf(start, words.first().startMs),
                                    text = words.joinToString(" ") { it.text },
                                    words = words,
                                )
                            }
                            !line.text.isNullOrBlank() -> {
                                LyricLine(
                                    timeMs = start,
                                    text = line.text.trim(),
                                    sungUntilMs = line.duration?.takeIf { it > 0 }?.let { start + it },
                                )
                            }
                            else -> {
                                null
                            }
                        }
                    built?.to(line.element)
                }.sortedBy { it.first.timeMs }

        val sides = lineAlignments(sung.map { singerOf(it.second) }, response.agentTypes())
        return sung
            .mapIndexed { index, (line, element) ->
                // A payload naming no voices can still mark the answering side by
                // tag; taken only where the walk found nothing.
                val side =
                    if (sides[index] == LyricAlignment.End || element.saysOpposite()) {
                        LyricAlignment.End
                    } else {
                        LyricAlignment.Start
                    }
                line.copy(alignment = side)
            }.withInstrumentalGaps()
    }

    /**
     * Who sang a line. `element` carries a `singer` object on the current API
     * shape and a bare tag array on the older one, so it is read as raw JSON.
     */
    private fun singerOf(element: JsonElement?): String? = (element as? JsonObject)?.get("singer")?.let { it as? JsonPrimitive }?.contentOrNull

    private fun JsonElement?.saysOpposite(): Boolean {
        val array = runCatching { this?.jsonArray }.getOrNull() ?: return false
        return array.any { entry ->
            val tag = runCatching { entry.jsonPrimitive }.getOrNull()?.takeIf { it.isString }?.content
            tag == "opposite" || tag == "right"
        }
    }

    /**
     * Glues syllables back into words. The API's own spacing is the word
     * boundary — it emits `"e"` then `"nough "`, and the trailing space is
     * the only thing saying those are one word.
     */
    private fun mergeSyllables(syllables: List<Syllable>): List<LyricWord> =
        wordsFromRuns(
            syllables.mapNotNull { syllable ->
                val text = syllable.text ?: return@mapNotNull null
                val time = syllable.time ?: return@mapNotNull null
                TimedRun(time, time + (syllable.duration ?: 0L), text)
            },
            spacingIsExplicit = true,
        )

    @Serializable
    data class Response(
        val type: String? = null,
        val lyrics: List<Line>? = null,
        val metadata: Metadata? = null,
    ) {
        /** Declared voices, keyed by alias where one is given. */
        fun agentTypes(): Map<String, String> =
            buildMap {
                metadata?.agents?.forEach { (id, agent) ->
                    val type = agent.type ?: return@forEach
                    put(agent.alias ?: id, type)
                }
            }
    }

    @Serializable
    data class Metadata(
        val agents: Map<String, Agent>? = null,
    )

    @Serializable
    data class Agent(
        val type: String? = null,
        val alias: String? = null,
    )

    @Serializable
    data class Line(
        val time: Long? = null,
        val duration: Long? = null,
        val text: String? = null,
        @SerialName("syllabus") val syllabus: List<Syllable>? = null,
        /** Raw: its shape differs between API versions. */
        val element: JsonElement? = null,
    )

    @Serializable
    data class Syllable(
        val time: Long? = null,
        val duration: Long? = null,
        val text: String? = null,
    )
}