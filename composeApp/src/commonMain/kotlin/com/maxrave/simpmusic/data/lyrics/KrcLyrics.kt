package com.maxrave.simpmusic.data.lyrics

import kotlin.io.encoding.Base64

/**
 * KuGou KRC: a Base64 payload with a `krc1` magic, XOR-encrypted with a fixed
 * key and zlib-compressed, whose body is `[lineStartMs,lineDur]` rows holding
 * `<wordOffsetMs,wordDurMs,0>word` runs. Adapted from vivizzz007/vivi-music's
 * `KuGou.kt` (GPL-3.0; see THIRD_PARTY_NOTICES.md), retargeted at [LyricLine].
 *
 * Every bound is enforced here: the inflate ceiling ([MAX_INFLATED_BYTES]),
 * two-digit minute stamps, monotonic word offsets, and non-negative durations.
 */
internal object KrcLyrics {
    private const val MAX_INFLATED_BYTES = 512 * 1024
    private const val MIN_WORD_MS = 50L
    private const val MAX_TIME_MS = 100 * 60_000L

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
    private val CREDIT = Regex(""".+[:：].+""")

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
            if (lineStartMs !in 0..MAX_TIME_MS) continue

            val wordMatches = WORD.findAll(match.groupValues[3]).toList()
            if (wordMatches.isEmpty()) continue

            val text = buildString { wordMatches.forEach { append(it.groupValues[3]) } }.trim()
            if (text.isEmpty() || CREDIT.matches(text)) continue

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
                    if (startMs > MAX_TIME_MS) return@mapIndexed null
                    TimedRun(startMs, startMs + maxOf(MIN_WORD_MS, durationMs), word.groupValues[3])
                }
            if (runs.any { it == null }) continue
            val words = wordsFromRuns(runs.filterNotNull(), spacingIsExplicit = true)
            if (words.isEmpty()) continue
            lines +=
                LyricLine(
                    timeMs = lineStartMs,
                    text = text,
                    words = words,
                )
        }
        return lines.sortedBy { it.timeMs }
    }
}