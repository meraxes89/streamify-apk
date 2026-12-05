package com.streamify.search

/**
 * Pure-KMP text normalizer for music metadata.
 * Avoids `java.text.Normalizer` so behavior is identical on Android, JVM, iOS, and WasmJS.
 */
object SearchNormalizer {
    private val RELEASE_NOISE_REGEX =
        Regex(
            """(?i)(\[(?:official\s*(?:music\s*)?video|official\s*audio|lyrics?|visualizer|hd|4k|remastered|explicit|live)]|\((?:official\s*(?:music\s*)?video|official\s*audio|lyrics?|visualizer|4k\s*remastered|remastered)\))""",
        )

    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun stripReleaseNoise(raw: String): String =
        RELEASE_NOISE_REGEX.replace(raw, " ").trim()

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        val cleaned = stripReleaseNoise(raw)
        val sb = StringBuilder(cleaned.length)
        var prevWasSpace = true

        for (i in cleaned.indices) {
            val ch = cleaned[i]
            if (ch == '&') {
                if (!prevWasSpace) sb.append(' ')
                sb.append("and ")
                prevWasSpace = true
                continue
            }
            val folded = foldChar(ch)
            if (folded != null) {
                for (j in folded.indices) {
                    val fc = folded[j]
                    if (fc.isLetterOrDigit()) {
                        sb.append(fc.lowercaseChar())
                        prevWasSpace = false
                    }
                }
            } else if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
                prevWasSpace = false
            } else if (!prevWasSpace) {
                sb.append(' ')
                prevWasSpace = true
            }
        }
        return MULTI_SPACE_REGEX.replace(sb.toString().trim(), " ")
    }

    fun tokenize(normalized: String): List<String> {
        if (normalized.isEmpty()) return emptyList()
        return normalized.split(' ').filter { it.isNotEmpty() }
    }

    fun extractAcronym(tokens: List<String>): String {
        if (tokens.size < 2) return ""
        val sb = StringBuilder(tokens.size)
        for (token in tokens) {
            sb.append(token[0])
        }
        return sb.toString()
    }

    fun extractPrefixes(
        tokens: List<String>,
        maxPrefixLen: Int = 4,
    ): Set<String> {
        if (tokens.isEmpty()) return emptySet()
        val out = HashSet<String>(tokens.size * maxPrefixLen)
        for (token in tokens) {
            val upper = minOf(token.length, maxPrefixLen)
            for (len in 1..upper) {
                out.add(token.substring(0, len))
            }
        }
        return out
    }

    fun isNonSpacedScript(normalized: String): Boolean {
        for (i in normalized.indices) {
            val code = normalized[i].code
            // CJK Unified Ideographs, Hiragana, Katakana, Hangul Syllables, Thai
            if (code in 0x3040..0x30FF ||
                code in 0x4E00..0x9FFF ||
                code in 0xAC00..0xD7AF ||
                code in 0x0E00..0x0E7F
            ) {
                return true
            }
        }
        return false
    }

    fun extractNGramKeys(normalized: String): Set<Long> {
        if (normalized.isEmpty()) return emptySet()
        val out = HashSet<Long>()
        if (isNonSpacedScript(normalized)) {
            val compact = normalized.replace(" ", "")
            if (compact.length == 1) {
                out.add(packBigram('^', compact[0]))
            } else {
                for (i in 0 until compact.length - 1) {
                    out.add(packBigram(compact[i], compact[i + 1]))
                }
            }
            return out
        }

        val padded = "^$normalized$"
        if (padded.length < 3) return out
        for (i in 0..padded.length - 3) {
            out.add(packTrigram(padded[i], padded[i + 1], padded[i + 2]))
        }
        return out
    }

    fun packTrigram(
        c0: Char,
        c1: Char,
        c2: Char,
    ): Long =
        (c0.code.toLong() shl 32) or
            (c1.code.toLong() shl 16) or
            c2.code.toLong()

    fun packBigram(
        c0: Char,
        c1: Char,
    ): Long = (c0.code.toLong() shl 16) or c1.code.toLong()

    private fun foldChar(ch: Char): String? =
        when (ch) {
            'À', 'Á', 'Â', 'Ã', 'Ä', 'Å', 'à', 'á', 'â', 'ã', 'ä', 'å', 'Ā', 'ā', 'Ă', 'ă', 'Ą', 'ą' -> "a"
            'Æ', 'æ' -> "ae"
            'Ç', 'ç', 'Ć', 'ć', 'Ĉ', 'ĉ', 'Ċ', 'ċ', 'Č', 'č' -> "c"
            'Ð', 'ð', 'Ď', 'ď', 'Đ', 'đ' -> "d"
            'È', 'É', 'Ê', 'Ë', 'è', 'é', 'ê', 'ë', 'Ē', 'ē', 'Ĕ', 'ĕ', 'Ė', 'ė', 'Ę', 'ę', 'Ě', 'ě' -> "e"
            'Ĝ', 'ĝ', 'Ğ', 'ğ', 'Ġ', 'ġ', 'Ģ', 'ģ' -> "g"
            'Ĥ', 'ĥ', 'Ħ', 'ħ' -> "h"
            'Ì', 'Í', 'Î', 'Ï', 'ì', 'í', 'î', 'ï', 'Ĩ', 'ĩ', 'Ī', 'ī', 'Ĭ', 'ĭ', 'Į', 'į', 'İ', 'ı' -> "i"
            'Ĵ', 'ĵ' -> "j"
            'Ķ', 'ķ', 'ĸ' -> "k"
            'Ĺ', 'ĺ', 'Ļ', 'ļ', 'Ľ', 'ľ', 'Ŀ', 'ŀ', 'Ł', 'ł' -> "l"
            'Ñ', 'ñ', 'Ń', 'ń', 'Ņ', 'ņ', 'Ň', 'ň', 'ŉ', 'Ŋ', 'ŋ' -> "n"
            'Ò', 'Ó', 'Ô', 'Õ', 'Ö', 'Ø', 'ò', 'ó', 'ô', 'õ', 'ö', 'ø', 'Ō', 'ō', 'Ŏ', 'ŏ', 'Ő', 'ő' -> "o"
            'Œ', 'œ' -> "oe"
            'Ŕ', 'ŕ', 'Ŗ', 'ŗ', 'Ř', 'ř' -> "r"
            'Ś', 'ś', 'Ŝ', 'ŝ', 'Ş', 'ş', 'Š', 'š', 'ß' -> if (ch == 'ß') "ss" else "s"
            'Ţ', 'ţ', 'Ť', 'ť', 'Ŧ', 'ŧ' -> "t"
            'Ù', 'Ú', 'Û', 'Ü', 'ù', 'ú', 'û', 'ü', 'Ũ', 'ũ', 'Ū', 'ū', 'Ŭ', 'ŭ', 'Ů', 'ů', 'Ű', 'ű', 'Ų', 'ų' -> "u"
            'Ŵ', 'ŵ' -> "w"
            'Ý', 'ý', 'ÿ', 'Ŷ', 'ŷ', 'Ÿ' -> "y"
            'Ź', 'ź', 'Ż', 'ż', 'Ž', 'ž' -> "z"
            else -> null
        }
}
