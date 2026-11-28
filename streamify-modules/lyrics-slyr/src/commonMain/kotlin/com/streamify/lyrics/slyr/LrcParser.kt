package com.streamify.lyrics.slyr

/**
 * Lossless LRC / Enhanced-LRC parser and provenance-gated exporter.
 */
object LrcParser {

    data class ParsedLrcDocument(
        val lines: List<LyricsLine>,
        val isSynced: Boolean,
        val globalOffsetMs: Long,
    )

    private val offsetRegex = Regex("""\[offset:\s*(-?\d+)\]""", RegexOption.IGNORE_CASE)
    private val timestampTagRegex = Regex("""\[(\d{2}):(\d{2})\.(\d{2,3})\]""")
    private val wordRegex = Regex("""<(\d{2}):(\d{2})\.(\d{2,3})>([^<\[]*)""")

    fun parse(lrcContent: String): ParsedLrcDocument {
        if (lrcContent.isBlank()) {
            return ParsedLrcDocument(emptyList(), isSynced = false, globalOffsetMs = 0L)
        }

        var offsetMs = 0L
        offsetRegex.find(lrcContent)?.let {
            offsetMs = it.groupValues[1].toLongOrNull() ?: 0L
        }

        val parsedSyncedLines = mutableListOf<LyricsLine>()
        val unsyncedLines = mutableListOf<LyricsLine>()

        for (raw in lrcContent.split("\n")) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("[ti:", ignoreCase = true) ||
                trimmed.startsWith("[ar:", ignoreCase = true) ||
                trimmed.startsWith("[al:", ignoreCase = true) ||
                trimmed.startsWith("[by:", ignoreCase = true) ||
                trimmed.startsWith("[offset:", ignoreCase = true)
            ) {
                continue
            }

            val allTimestamps = timestampTagRegex.findAll(trimmed).toList()
            if (allTimestamps.isNotEmpty()) {
                val content = trimmed.substring(allTimestamps.last().range.last + 1).trim()
                val wordMatches = wordRegex.findAll(content).toList()

                for (ts in allTimestamps) {
                    val (min, sec, msStr) = ts.destructured
                    val ms = if (msStr.length == 2) msStr.toLong() * 10 else msStr.toLong()
                    val lineStartMs = (min.toLong() * 60_000) + (sec.toLong() * 1000) + ms + offsetMs

                    if (wordMatches.isNotEmpty()) {
                        val syllables = mutableListOf<Syllable>()
                        val plainText = StringBuilder()

                        for (i in wordMatches.indices) {
                            val match = wordMatches[i]
                            val (wMin, wSec, wMsStr) = match.destructured
                            val wMs = if (wMsStr.length == 2) wMsStr.toLong() * 10 else wMsStr.toLong()
                            val wStartMs = (wMin.toLong() * 60_000) + (wSec.toLong() * 1000) + wMs + offsetMs
                            val wordText = match.groupValues[4]
                            val charStart = plainText.length
                            plainText.append(wordText)
                            val charEnd = plainText.length

                            val wEndMs = if (i + 1 < wordMatches.size) {
                                val nextMatch = wordMatches[i + 1]
                                val (nMin, nSec, nMsStr) = nextMatch.destructured
                                val nMs = if (nMsStr.length == 2) nMsStr.toLong() * 10 else nMsStr.toLong()
                                (nMin.toLong() * 60_000) + (nSec.toLong() * 1000) + nMs + offsetMs
                            } else {
                                wStartMs + 600L
                            }

                            syllables += Syllable(
                                text = wordText,
                                startMs = wStartMs,
                                endMs = wEndMs.coerceAtLeast(wStartMs),
                                charStart = charStart,
                                charEnd = charEnd,
                            )
                        }

                        parsedSyncedLines += LyricsLine(
                            timeMs = lineStartMs,
                            text = plainText.toString().ifBlank { content },
                            syllables = syllables,
                            provenance = TimingProvenance.NATIVE_RICHSYNC,
                        )
                    } else {
                        parsedSyncedLines += LyricsLine(
                            timeMs = lineStartMs,
                            text = content,
                            syllables = emptyList(),
                            provenance = TimingProvenance.LINE_SYNCED,
                        )
                    }
                }
            } else {
                unsyncedLines += LyricsLine(
                    timeMs = 0L,
                    text = trimmed,
                    provenance = TimingProvenance.NONE,
                )
            }
        }

        if (parsedSyncedLines.isEmpty()) {
            return ParsedLrcDocument(unsyncedLines, isSynced = false, globalOffsetMs = 0L)
        }

        return ParsedLrcDocument(
            lines = parsedSyncedLines.sortedBy { it.timeMs },
            isSynced = true,
            globalOffsetMs = offsetMs,
        )
    }

    /**
     * Provenance-gated LRC/ELRC exporter:
     * Only [TimingProvenance.NATIVE_RICHSYNC] lines emit inline `<mm:ss.xx>` word tags.
     * [TimingProvenance.SYNTHESIZED_WORD] lines serialize strictly as `[mm:ss.xx]line`.
     */
    fun exportLrc(data: LyricsData): String {
        if (!data.isSynced) {
            return data.lines.joinToString("\n") { it.text }
        }
        return data.lines.joinToString("\n") { line ->
            val tag = formatBracketTag(line.timeMs)
            if (line.provenance == TimingProvenance.NATIVE_RICHSYNC && line.syllables.isNotEmpty()) {
                val words = line.syllables.joinToString("") { syl ->
                    "${formatAngleTag(syl.startMs)}${syl.text}"
                }
                "$tag$words"
            } else {
                "$tag${line.text}"
            }
        }
    }

    private fun formatBracketTag(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val mm = (clamped / 60_000L).toString().padStart(2, '0')
        val ss = ((clamped % 60_000L) / 1000L).toString().padStart(2, '0')
        val cs = ((clamped % 1000L) / 10L).toString().padStart(2, '0')
        return "[$mm:$ss.$cs]"
    }

    private fun formatAngleTag(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val mm = (clamped / 60_000L).toString().padStart(2, '0')
        val ss = ((clamped % 60_000L) / 1000L).toString().padStart(2, '0')
        val cs = ((clamped % 1000L) / 10L).toString().padStart(2, '0')
        return "<$mm:$ss.$cs>"
    }
}
