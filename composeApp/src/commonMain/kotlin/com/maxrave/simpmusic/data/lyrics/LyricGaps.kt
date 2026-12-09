package com.maxrave.simpmusic.data.lyrics

/** Shorter instrumental breaks aren't worth interrupting the lines for. */
internal const val MIN_GAP_MS = 4_000L

/**
 * Marks instrumental stretches with blank lines, the way an LRC file marks
 * them with a bare timestamp.
 *
 * A break is only drawn where the preceding line says when its singing
 * stopped ([LyricLine.hasKnownEnd]) — the note then appears the moment the
 * vocal ends. Without a known end, the distance to the next stamp is the
 * line's own slot and treating it as silence would mark a break after every
 * line. Nothing stands for the intro, so a long run-up gets its own break.
 */
internal fun List<LyricLine>.withInstrumentalGaps(): List<LyricLine> {
    if (isEmpty()) return this
    val out = ArrayList<LyricLine>(size + 4)
    if (first().timeMs >= MIN_GAP_MS) out += LyricLine(0L, "")
    forEachIndexed { index, line ->
        out += line
        val next = getOrNull(index + 1) ?: return@forEachIndexed
        if (!line.hasKnownEnd) return@forEachIndexed
        val silence = next.timeMs - line.endMs
        // A marker sharing its line's stamp could never be reached by a
        // last-line-at-or-before cursor, so it must sit strictly after.
        if (silence >= MIN_GAP_MS && line.endMs > line.timeMs) out += LyricLine(line.endMs, "")
    }
    return out
}