package com.maxrave.simpmusic.data.lyrics

/** Declared voice types, as both TTML and LyricsPlus name them. */
private const val PERSON = "person"
private const val GROUP = "group"
private const val OTHER = "other"

/** Apple's two reserved voices: everyone at once, and the other singer. */
private const val GROUP_AGENT = "v1000"
private const val OTHER_AGENT = "v2000"

/** Past this share of right-side lines the whole song is flipped (see below). */
private const val MOSTLY_RIGHT = 0.85f

/**
 * Which side each line is sung from, given the voice that sang it.
 *
 * Sides alternate whenever the voice changes, which keeps a three-way duet
 * reading as a conversation instead of stacking two voices on top of each
 * other. A group line belongs to neither side and stays left without
 * disturbing whose turn it is. If nearly every line came out on the right
 * anyway — the song opened on the voice this walk starts away from — the
 * whole layout is flipped back.
 *
 * [types] maps a voice to its declared type; an undeclared voice is a person.
 */
internal fun lineAlignments(
    singers: List<String?>,
    types: Map<String, String>,
): List<LyricAlignment> {
    var left = true
    var lastVoice: String? = null
    var rightward = 0
    var placed = 0

    val sides =
        singers.map { singer ->
            if (singer.isNullOrEmpty()) return@map LyricAlignment.Start
            val type =
                types[singer]
                    ?: when (singer) {
                        GROUP_AGENT -> GROUP
                        OTHER_AGENT -> OTHER
                        else -> PERSON
                    }
            placed += 1
            if (type == GROUP) return@map LyricAlignment.Start

            when {
                lastVoice == null -> left = type != OTHER
                singer != lastVoice -> left = !left
            }
            lastVoice = singer

            if (!left) rightward += 1
            if (left) LyricAlignment.Start else LyricAlignment.End
        }

    if (placed == 0 || rightward.toFloat() / placed < MOSTLY_RIGHT) return sides
    return sides.map {
        if (it == LyricAlignment.Start) LyricAlignment.End else LyricAlignment.Start
    }
}