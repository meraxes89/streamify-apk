package com.maxrave.simpmusic.data.lyrics

import kotlin.io.encoding.Base64

/**
 * KuGou KRC: a Base64 payload with a `krc1` magic, XOR-encrypted with a fixed
 * key and zlib-compressed, whose body is `[lineStartMs,lineDur]` rows holding
 * `<wordOffsetMs,wordDurMs,0>word` runs. Adapted from vivizzz007/vivi-music's
 * `KuGou.kt` (GPL-3.0; see THIRD_PARTY_NOTICES.md), retargeted at [LyricLine].
 *
 * Every bound is enforced here, once: the inflate ceiling
 * ([MAX_INFLATED_BYTES]), the two-digit-minute ceiling
 * ([MAX_WORD_TIME_MS]), and the shared [validateWordRuns] invariant —
 * monotonic offsets, positive-length words. A row whose timings fail it
 * keeps its text as a line-synced row rather than sweeping backwards.
 */
internal object KrcLyrics {
    private const val MAX_INFLATED_BYTES = 512 * 1024
    private const val MIN_WORD_MS = 50L

    private val KEY =
        intArrayOf(
            0x40,
            0x47,
            0x61,
            0x77,
            0x5E,
            0x32,
            0x74,
            0x47,
            0x51,
            0x36,
            0x31,
            0x2D,
            0xCE,
            0xD2,
            0x6E,
            0x69,
        )

    private val LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val WORD = Regex("""<(\d+),(\d+),\d+>([^<]*)""")

    /**
     * Decoded KRC text, or null if the payload is not KRC, fails to inflate,
     * or inflates past the ceiling.
     */
    fun decode(base64Payload: String): String? {
        if (base64Payload.isBlank()) return null
        val raw = runCatching { Base64.decode(base64Payload) }.getOrNull() ?: return null
        if (raw.size < 5) return null
        if (raw[0] != 'k'.code.toByte() || raw[1] != 'r'.code.toByte() ||
            raw[2] != 'c'.code.toByte() || raw[3] != '1'.code.toByte()
        ) {
            return null
        }
        val encrypted = raw.copyOfRange(4, raw.size)
        val decrypted = ByteArray(encrypted.size)
        for (i in encrypted.indices) {
            decrypted[i] = ((encrypted[i].toInt() and 0xFF) xor KEY[i % KEY.size]).toByte()
        }
        val inflated = KrcInflater.inflate(decrypted, MAX_INFLATED_BYTES) ?: return null
        return inflated.decodeToString().takeIf { it.isNotBlank() }
    }

    /** KRC text to word-timed lines; empty when nothing usable parses. */
    fun parse(krcText: String): List<LyricLine> {
        val lines = ArrayList<LyricLine>()
        for (rawLine in krcText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val match = LINE.matchEntire(trimmed) ?: continue
            val lineStartMs = match.groupValues[1].toLongOrNull() ?: continue
            if (lineStartMs !in 0..MAX_WORD_TIME_MS) continue

            val wordMatches = WORD.findAll(match.groupValues[3]).toList()
            if (wordMatches.isEmpty()) continue

            val text = buildString { wordMatches.forEach { append(it.groupValues[3]) } }.trim()
            if (text.isEmpty() || CREDIT_LABEL.containsMatchIn(text)) continue

            val runs =
                wordMatches.mapIndexed { index, word ->
                    val offsetMs = word.groupValues[1].toLongOrNull() ?: return@mapIndexed null
                    val rawDurationMs = word.groupValues[2].toLongOrNull() ?: 0L
                    val nextOffsetMs =
                        wordMatches
                            .getOrNull(index + 1)
                            ?.groupValues
                            ?.get(1)
                            ?.toLongOrNull()
                    val durationMs =
                        if (nextOffsetMs != null && nextOffsetMs > offsetMs) {
                            minOf(rawDurationMs.takeIf { it > 0 } ?: (nextOffsetMs - offsetMs), nextOffsetMs - offsetMs)
                        } else {
                            rawDurationMs
                        }
                    val startMs = lineStartMs + offsetMs
                    if (startMs > MAX_WORD_TIME_MS) return@mapIndexed null
                    TimedRun(startMs, startMs + maxOf(MIN_WORD_MS, durationMs), word.groupValues[3])
                }
            if (runs.any { it == null }) continue
            // One shared word-timing invariant — no end bound here: the stated
            // line duration is not a container words respect, so only starts,
            // lengths, ordering and the ceiling are enforced. A row that
            // fails it keeps its text, line-synced, instead of sweeping
            // backwards or past the two-digit-minute world.
            val words =
                validateWordRuns(lineStartMs, null, runs.filterNotNull())
                    ?.let { wordsFromRuns(it, spacingIsExplicit = true) }
                    .orEmpty()
            lines +=
                if (words.isNotEmpty()) {
                    LyricLine(
                        timeMs = lineStartMs,
                        text = text,
                        words = words,
                    )
                } else {
                    LyricLine(
                        timeMs = lineStartMs,
                        text = text,
                    )
                }
        }
        return lines.sortedBy { it.timeMs }
    }
}

/**
 * Credit rows start with a label and a colon — `作词：`, `Lyrics:`,
 * `Produced by:`… — which is what separates them from lyric lines that
 * merely contain a colon (`It's 5:00 now`). Start-anchored, shared by the KRC
 * word filter and KuGou's LRC credit stripper.
 */
internal val CREDIT_LABEL =
    Regex(
        """^(?:作?[词曲]|编曲|制作人?|演唱|混音|母带|和声|录音|监制|出品|发行|OP|SP|Lyrics?|Music|Composed|Arranged|Produced|Mixed|Mastered)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )