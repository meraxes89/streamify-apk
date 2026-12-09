package com.maxrave.simpmusic.data.bestpart

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * YouTube's "Most replayed" curve for one video: a replay intensity in `0f..1f`
 * for each equal-length stretch of the video, from start to end.
 */
data class ReplayHeat(
    val segmentMs: Long,
    val intensity: List<Float>,
) {
    val durationMs: Long get() = segmentMs * intensity.size
}

/** One timed lyric line distilled to the two facts the picker needs. */
data class TimedLyric(
    val timeMs: Long,
    val text: String,
)

enum class BestPartSource {
    /** The bump in YouTube's "Most replayed" curve. */
    HEATMAP,

    /** The first time the chorus comes round in the synced lyrics. */
    LYRICS,

    /** Neither had anything to say: a fixed point a way into the song. */
    FALLBACK,
}

data class BestPartPick(
    val startMs: Long,
    val source: BestPartSource,
)

/**
 * Where a song's best part starts, from what other listeners replay and from
 * its words — never from decoding its audio.
 *
 * The heat curve is the stronger answer: it marks where people keep dragging
 * the scrubber back to, which is the definition of the bit they come for, and
 * it costs no decode battery. Everything here is pure and threshold-pinned by
 * [com.maxrave.simpmusic.data.bestpart.BestPartPickerTest].
 */
object BestPartPicker {
    /** Nothing in a song's opening seconds counts: everyone "replays" the start. */
    const val SKIP_HEAD_MS = 5_000L

    /** A best part needs some song left after it to be a clip at all. */
    const val SKIP_TAIL_MS = 30_000L

    /** Interludes and skits have no best part to skip to. */
    const val MIN_SONG_MS = 60_000L

    /** Fewer markers than this is a video YouTube has too few views on to chart. */
    private const val MIN_MARKERS = 10

    /** How far, as a share, the peak has to stand above the trend around it. */
    private const val MIN_RISE = 0.08f

    /** And at least this much in absolute terms, since curves are 0..1. */
    private const val MIN_LIFT = 0.03f

    /** The smoothing either side of a moment: one hot second shouldn't beat a hot chorus. */
    private const val SMOOTH_HALF_MS = 4_500.0

    /** The trend around a moment is the median of the curve this far either side. */
    private const val TREND_HALF_MS = 45_000.0

    /** A trend this low is treated as this, so a near-silent stretch can't make any bump look huge. */
    private const val TREND_FLOOR = 0.05f

    /** The last resort starts this far in, as a share of the song. */
    private const val FALLBACK_SHARE = 0.30

    /** …but never earlier than this, which is past almost every intro. */
    private const val FALLBACK_MIN_MS = 20_000L

    /** The last resort for a song whose length nobody knows. */
    private const val FALLBACK_UNKNOWN_MS = 45_000L

    // ── The heat curve ───────────────────────────────────────────────────────

    /**
     * The heat markers in a youtube.com `next` answer, or null when the video
     * has none.
     *
     * They sit in a `macroMarkersListEntity` under the answer's framework
     * updates, which have moved around more than once, so the entity is looked
     * for anywhere in the answer rather than down a fixed path.
     */
    fun parseHeatmap(answer: JsonObject): ReplayHeat? {
        val entity =
            findAll(answer, "macroMarkersListEntity")
                .filterIsInstance<JsonObject>()
                .firstOrNull { candidate ->
                    candidate.obj("markersList")?.str("markerType") == "MARKER_TYPE_HEATMAP"
                } ?: return null
        val markers =
            (entity.obj("markersList")?.get("markers") as? JsonArray)
                ?.mapNotNull { element ->
                    val marker = element as? JsonObject ?: return@mapNotNull null
                    val start = marker.str("startMillis")?.toLongOrNull() ?: return@mapNotNull null
                    val length = marker.str("durationMillis")?.toLongOrNull() ?: return@mapNotNull null
                    val heat =
                        marker.str("intensityScoreNormalized")?.toFloatOrNull()
                            ?: return@mapNotNull null
                    Triple(start, length, heat.coerceIn(0f, 1f))
                }?.sortedBy { it.first }
                ?: return null
        if (markers.size < MIN_MARKERS) return null
        // Segments are equal (a hundredth of the video each). The median is
        // taken rather than the first in case the last one is cut short.
        val segment = markers.map { it.second }.sorted()[markers.size / 2]
        if (segment <= 0L) return null
        return ReplayHeat(segment, markers.map { it.third })
    }

    /**
     * Where the most replayed stretch begins, in ms, for a song [durationMs]
     * long (the curve's own length when 0). Null when nothing stands out or
     * the song is too short to have a best part.
     *
     * The hottest moment is no use on its own: a curve mostly falls from start
     * to end as listeners drift off, so its maximum is nearly always the first
     * few seconds. What marks the best part is a bump above that falling
     * trend, so every moment is measured against the median of the curve
     * around it and the biggest rise wins.
     */
    fun peakMs(
        heat: ReplayHeat,
        durationMs: Long = 0L,
    ): Long? {
        val duration = durationMs.takeIf { it > 0L } ?: heat.durationMs
        val count = heat.intensity.size
        if (duration < MIN_SONG_MS || count < MIN_MARKERS) return null
        val segment = heat.segmentMs

        val half = (SMOOTH_HALF_MS / segment).roundToInt().coerceAtLeast(1)
        val smoothed =
            FloatArray(count) { index ->
                var sum = 0f
                var hits = 0
                for (j in (index - half).coerceAtLeast(0)..(index + half).coerceAtMost(count - 1)) {
                    sum += heat.intensity[j]
                    hits++
                }
                sum / hits
            }
        val wide = (TREND_HALF_MS / segment).roundToInt().coerceAtLeast(3)
        val trend =
            FloatArray(count) { index ->
                // The opening segment is left out: its heat is everyone pressing play.
                val from = (index - wide).coerceAtLeast(1)
                val to = (index + wide).coerceAtMost(count - 1)
                val window = (from..to).map { smoothed[it] }.sorted()
                window[window.size / 2]
            }

        fun rise(index: Int) = smoothed[index] / trend[index].coerceAtLeast(TREND_FLOOR) - 1f

        val head = maxOf(SKIP_HEAD_MS, 2 * segment)
        val candidates =
            (0 until count).filter { index ->
                index * segment >= head && index * segment <= duration - SKIP_TAIL_MS
            }
        if (candidates.isEmpty()) return null
        val peak = candidates.maxBy { rise(it) }
        if (rise(peak) < MIN_RISE || smoothed[peak] - trend[peak] < MIN_LIFT) return null

        // Back from the peak to where the heat starts climbing towards it: half
        // the peak's rise. That is where the chorus starts, not where it's hottest.
        val floor = rise(peak) * 0.5f
        var start = peak
        while (start - 1 in candidates && rise(start - 1) >= floor) start--
        // The smoothed curve climbs gradually; the raw segments say where it jumps.
        var jump = start
        for (index in start..peak) {
            if (heat.intensity[index] / trend[index].coerceAtLeast(TREND_FLOOR) - 1f >= floor) {
                jump = index
                break
            }
        }
        return jump * segment
    }

    // ── The words ────────────────────────────────────────────────────────────

    /**
     * The first time the chorus comes round, from time-synced [lines]: the
     * earliest line of the most repeated lyric, walked back over the lines of
     * its block that come before it. Null when nothing repeats.
     */
    fun chorusMs(
        lines: List<TimedLyric>,
        durationMs: Long,
    ): Long? {
        if (durationMs in 1 until MIN_SONG_MS) return null
        val timed = lines.filter { it.timeMs >= 0L && it.text.isNotBlank() }
        if (timed.size < 4) return null
        val keys = timed.map { normalize(it.text) }
        val counts = keys.filter { it.length >= 4 }.groupingBy { it }.eachCount()
        val mostRepeated = counts.values.maxOrNull() ?: return null
        if (mostRepeated < 2) return null
        val limit = if (durationMs > 0L) durationMs - SKIP_TAIL_MS else Long.MAX_VALUE
        val first =
            keys.indices.firstOrNull { index ->
                counts[keys[index]] == mostRepeated &&
                    timed[index].timeMs >= SKIP_HEAD_MS &&
                    timed[index].timeMs <= limit
            } ?: return null
        // Walk back over lines that repeat about as often: they are the same
        // block, and a chorus is heard from its first line, not its hook line.
        var start = first
        while (start - 1 >= 0) {
            val count = counts[keys[start - 1]] ?: 0
            if (count < 2 || count < mostRepeated - 1) break
            if (timed[start - 1].timeMs < SKIP_HEAD_MS || first - start >= 4) break
            start--
        }
        return timed[start].timeMs
    }

    /**
     * Pulls [targetMs] back to a natural start: a lyric line beginning near it
     * (just before, or a moment after), else a second before it, so a clip
     * doesn't open mid-word.
     */
    fun snap(
        targetMs: Long,
        lineStarts: List<Long>,
    ): Long {
        lineStarts
            .filter { it in (targetMs - 4_000L)..(targetMs + 1_500L) }
            .minByOrNull { abs(it - targetMs) + if (it > targetMs) 1_500L else 0L }
            ?.let { return (it - 250L).coerceAtLeast(0L) }
        return (targetMs - 1_000L).coerceAtLeast(0L)
    }

    /** Somewhere past the intro for a song nothing else could place. */
    fun fallbackMs(durationMs: Long): Long =
        when {
            durationMs <= 0L -> {
                FALLBACK_UNKNOWN_MS
            }
            durationMs < MIN_SONG_MS -> {
                0L
            }
            else -> {
                maxOf(FALLBACK_MIN_MS, (durationMs * FALLBACK_SHARE).toLong())
                    .coerceAtMost(durationMs - SKIP_TAIL_MS)
            }
        }

    /**
     * The best part of a song [durationMs] long, from its [heat] curve if it
     * has one, else the chorus in its synced [lines], else [fallbackMs].
     */
    fun pick(
        heat: ReplayHeat?,
        lines: List<TimedLyric>,
        durationMs: Long,
    ): BestPartPick {
        val lineStarts = lines.filter { it.timeMs >= 0L }.map { it.timeMs }
        heat?.let { peakMs(it, durationMs) }?.let { peak ->
            return BestPartPick(snap(peak, lineStarts), BestPartSource.HEATMAP)
        }
        chorusMs(lines, durationMs)?.let { chorus ->
            return BestPartPick(snap(chorus, lineStarts), BestPartSource.LYRICS)
        }
        return BestPartPick(fallbackMs(durationMs), BestPartSource.FALLBACK)
    }

    private fun normalize(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    // ── JSON ─────────────────────────────────────────────────────────────────

    private fun findAll(
        element: JsonElement,
        key: String,
    ): List<JsonElement> =
        buildList {
            fun walk(node: JsonElement) {
                when (node) {
                    is JsonObject -> {
                        node.forEach { (name, value) ->
                            if (name == key) add(value) else walk(value)
                        }
                    }
                    is JsonArray -> {
                        node.forEach(::walk)
                    }
                    else -> {
                        Unit
                    }
                }
            }
            walk(element)
        }

    private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject

    /** A string or number under [key], as text: YouTube sends times as strings and heat as a number. */
    private fun JsonObject.str(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
}