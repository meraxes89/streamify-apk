package com.maxrave.simpmusic.data.lyrics

/**
 * One word of a line, sung over `[startMs, endMs]`.
 *
 * Word-timed sources split long words into syllables, but the word stays the
 * unit a line is laid out in — so a word carries its syllables' own timings
 * with it for the sweep to follow ("e" clipped, "nough" held) while its span
 * is first-syllable-start to last-syllable-end.
 */
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<LyricSyllable> = emptyList(),
) {
    /** How many of [text]'s characters have been sung at [positionMs], as a fraction count. */
    fun charsSungAt(positionMs: Long): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (syllable.endMs - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * One separately timed piece of a [LyricWord]: characters `[startChar, endChar)`
 * of the word's text, sung from [startMs] to [endMs].
 */
data class LyricSyllable(
    val startMs: Long,
    val endMs: Long,
    val startChar: Int,
    val endChar: Int,
) {
    companion object {
        /**
         * Tidies syllables as a parser collected them into what [LyricWord.charsSungAt]
         * expects: in order, covering the whole [length]-character word with no
         * gaps or overlaps. Fewer than two usable pieces collapses to empty —
         * one syllable is just the word.
         */
        fun normalized(
            parts: List<LyricSyllable>,
            length: Int,
        ): List<LyricSyllable> {
            val usable =
                parts
                    .filter { it.endChar > it.startChar && it.startChar < length }
                    .sortedBy { it.startChar }
            if (usable.size < 2) return emptyList()
            return usable.mapIndexed { index, part ->
                LyricSyllable(
                    startMs = part.startMs,
                    endMs = maxOf(part.startMs, part.endMs),
                    startChar = if (index == 0) 0 else part.startChar,
                    endChar = usable.getOrNull(index + 1)?.startChar ?: length,
                )
            }
        }
    }
}

/** Which side a line is sung from in a duet layout; [Start] is the single-voice default. */
enum class LyricAlignment { Start, End }

/**
 * One synced line. A blank [text] marks an instrumental stretch.
 *
 * [words] is populated only by word-timed providers. [background] is the
 * answering vocal sung over this line — never nested (its own is always null).
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val sungUntilMs: Long? = null,
    val background: LyricLine? = null,
    val alignment: LyricAlignment = LyricAlignment.Start,
) {
    val isGap: Boolean get() = text.isEmpty()

    val isWordSynced: Boolean get() = words.isNotEmpty()

    /**
     * Whether anything told us when this line's singing stops: word timings,
     * or a provider-stated end. The distance to the next line's stamp is not
     * evidence — it is this line's own slot, however long it is sung over.
     */
    val hasKnownEnd: Boolean get() = words.isNotEmpty() || sungUntilMs != null

    /** When the last word finishes, counting the answering vocal; [timeMs] when nothing did. */
    val endMs: Long
        get() {
            val lead = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs
            return maxOf(lead, background?.endMs ?: lead)
        }

    /** Where each of [words] sits in [text], walked from the previous word's end. */
    val wordSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        var offset = 0
        words.map { word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            offset = end
            start until end
        }
    }

    /**
     * How far through the line the singing has got at [positionMs], as a
     * fractional character index into [text]. Within a word it follows that
     * word's own span; whitespace between words fills over the pause before
     * the next word rather than jumping ahead of it.
     */
    fun revealedChars(positionMs: Long): Float {
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        var offset = 0
        words.forEachIndexed { index, word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) return start + word.charsSungAt(positionMs)
            val next = words.getOrNull(index + 1)
            if (next != null && positionMs < next.startMs) {
                val gapStart = text.indexOf(next.text, end).takeIf { it >= 0 } ?: end
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val through = (positionMs - word.endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
            offset = end
        }
        return text.length.toFloat()
    }

    /**
     * Where each separately timed piece of the line sits in [text]: a word's
     * syllables where the provider split it, the word itself where it did not.
     * The sweep crosses each of these at a steady pace of its own.
     */
    val sweepSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        words.flatMapIndexed { index, word ->
            val span = wordSpans[index]
            if (word.syllables.isEmpty()) {
                listOf(span)
            } else {
                word.syllables.map { (span.first + it.startChar) until (span.first + it.endChar) }
            }
        }
    }

    /**
     * Whether anything on this line is off the floor at [positionMs].
     *
     * Two comparisons, so the lines that are not being sung — which is every
     * line but one, on every frame — settle the question without walking their
     * words to find out that none of them have moved.
     */
    fun isLifted(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        if (positionMs <= first.startMs) return false
        // A word animated letter by letter runs on past the ordinary fall — its
        // last letter only starts moving as the word ends. Stopping at the fall
        // would drop that letter back to the line mid-swell.
        return positionMs < words.last().endMs + RISE_MS || isGrowing(positionMs)
    }

    /**
     * The stretch of the song over which anything drawn for this line moves —
     * the sweep, the lift and its settle, a held word's letters — from
     * [animatesFromMs] to [animatesUntilMs]. Before it the line is drawn
     * unsung, after it sung and at rest, and either way exactly the same on
     * every frame.
     *
     * Which is what lets a line outside it stop listening to the clock. Every
     * line on screen reading it redrew on every frame of playback — and the
     * blur on the lines away from the playing one then had to be worked out
     * again each time, for a picture that had not changed.
     */
    val animatesFromMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        minOf(timeMs, words.firstOrNull()?.startMs ?: timeMs)
    }

    /** See [animatesFromMs]. */
    val animatesUntilMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        val settled = words.lastOrNull()?.let { it.endMs + RISE_MS.toLong() } ?: endMs
        val grown = growingWords.maxOfOrNull { it.restsAtMs } ?: Long.MIN_VALUE
        maxOf(endMs, settled, grown)
    }

    /**
     * How far the word covering [positionMs] has lifted, 0..1.
     *
     * Apple Music's words don't only light up, they rise as they land and
     * settle back once they are past — the lift travelling along the line is
     * most of what separates singing from a bar sliding across the text.
     *
     * How high a word goes is set by how long it is held — see [liftHeight]:
     * patter barely leaves the line and a carried note goes all the way up.
     * It rises over its own length, so a quick word's small lift is also a
     * quick one, and settles back over [RISE_MS] from its end.
     */
    fun wordLift(
        index: Int,
        positionMs: Long,
    ): Float {
        val word = words.getOrNull(index) ?: return 0f
        val riseMs = (word.endMs - word.startMs).toFloat().coerceIn(RISE_MIN_MS, RISE_MS)
        val rising = ((positionMs - word.startMs) / riseMs).coerceIn(0f, 1f)
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smoothStepCurve(minOf(rising, falling))
    }

    /**
     * How much of a word's lift is left at [positionMs] — its full
     * [liftHeight] while it is being sung, easing to 0 over [RISE_MS] once it
     * is past. Carries the height so a letter-by-letter word comes to rest at
     * exactly the lift [wordLift] hands it over to.
     */
    fun wordFall(
        index: Int,
        positionMs: Long,
    ): Float {
        val word = words.getOrNull(index) ?: return 0f
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smoothStepCurve(falling)
    }

    /**
     * The words held long enough to be worth animating letter by letter. Rare
     * by design — most lines have none and pay a walk of their words once, on
     * the first frame they are drawn.
     */
    val growingWords: List<GrowingWord> by lazy(LazyThreadSafetyMode.NONE) {
        words.mapIndexedNotNull { index, word ->
            if (word.canGrow()) GrowingWord(index, word) else null
        }
    }

    /** The letter-by-letter treatment for word [index], where it has earned one. */
    fun growingAt(index: Int): GrowingWord? = growingWords.firstOrNull { it.index == index }

    /**
     * Whether any word on this line is mid-flight at [positionMs], answered
     * without touching the words themselves.
     */
    fun isGrowing(positionMs: Long): Boolean =
        growingWords.any {
            positionMs >= it.startMs && positionMs <= it.restsAtMs
        }

    /**
     * This line's text with outer backing-vocal parentheses stripped once for
     * display, leaving [text] intact for LRC export and provider fidelity.
     */
    val displayText: String by lazy(LazyThreadSafetyMode.NONE) {
        text
            .trim()
            .removePrefix("(")
            .removeSuffix(")")
            .trim()
    }

    /**
     * Pre-stripped view of this line (text + word tokens) computed once per
     * instance for backing-vocal rendering so composables never strip brackets.
     */
    val displayLine: LyricLine by lazy(LazyThreadSafetyMode.NONE) {
        withoutBracketPunctuation()
    }
}

/**
 * One word held long enough to be animated a letter at a time.
 *
 * Every letter runs the same three-beat move — swell up and forward, hold, then
 * settle back to the small lift every sung word carries — but each one starts
 * [GROW_STAGGER] of the word's own length after the one before it, so the
 * movement travels along the word instead of the whole thing pulsing at once.
 *
 * Peaks are precomputed here because they depend only on the word — its length
 * and how long it is held — while the frame only ever asks where in the move a
 * given letter has got to.
 */
class GrowingWord internal constructor(
    /** Which of the line's words this is. */
    val index: Int,
    word: LyricWord,
) {
    val startMs: Long = word.startMs
    val endMs: Long = word.endMs

    private val chars: Int = word.text.length
    private val scalePeak = FloatArray(chars)
    private val shiftPeak = FloatArray(chars)
    private val risePeak = FloatArray(chars)
    private val bloomPeak = FloatArray(chars)

    /** When the last letter has finished moving and is just sitting lifted. */
    val restsAtMs: Long

    init {
        val held = (endMs - startMs).coerceAtLeast(1L).toFloat()
        // How much of the full treatment this word has earned. Cubed, so the
        // difference between a word held for a second and one held for three is
        // most of the range and everything under a second is barely anything.
        val earned =
            ((held - GROW_RAMP_MIN_MS) / (GROW_RAMP_MAX_MS - GROW_RAMP_MIN_MS))
                .coerceIn(0f, 1f)
                .let { it * it * it }
        val decay = decayRate(chars, held)
        // A word barely over the line glows less than one held twice as long,
        // and a long word spreads what it has over more letters.
        val bloomPace = minOf(GROW_BLOOM_PACE_MAX, held / GROW_BLOOM_PACE_MS)
        val bloomSpread =
            when {
                chars <= 3 -> GROW_BLOOM_SHORT
                chars >= 6 -> GROW_BLOOM_LONG
                else -> 1f
            }
        // Short words swell a little more, having fewer letters to do it with.
        val base = if (chars <= 3) GROW_BASE_SHORT else GROW_BASE_LONG
        val liftPace = (held / GROW_LIFT_PACE_MS).coerceIn(GROW_LIFT_FLOOR, 1f)

        for (i in 0 until chars) {
            val place = if (chars > 1) i.toFloat() / (chars - 1) else 0f
            val reach = earned * (1f - place * decay)
            val scale = 1f + base + reach * GROW_SCALE_RANGE
            scalePeak[i] = scale * GROW_SCALE_TRIM
            bloomPeak[i] = (GROW_BLOOM_FLOOR + reach * GROW_BLOOM_RANGE) * bloomPace * bloomSpread
            // The lift is read off the swell rather than set on its own: a
            // letter that grows more rises further, which is what keeps the two
            // reading as one movement instead of two.
            risePeak[i] = ((scale - 1f) / GROW_SCALE_CEILING) * liftPace
            // Letters lean away from the middle of the word as it swells, so it
            // opens outwards rather than every letter sliding the same way.
            val centre = (i + 0.5f) / chars
            shiftPeak[i] = (centre - 0.5f) * 2f * (scale - 1f) * GROW_SHIFT_EM * GROW_SCALE_TRIM
        }

        val last = (chars - 1).coerceAtLeast(0) * GROW_STAGGER + GROW_SPAN
        restsAtMs = startMs + (held * last).toLong()
    }

    /**
     * Where letter [charIndex] has got to at [positionMs], written into [into]
     * rather than returned: this runs for every letter of the word on every
     * frame, three times over — dim copy, lit copy and bloom — and a line's
     * worth of short-lived objects per frame is a cost with nothing to show
     * for it.
     */
    fun sampleInto(
        charIndex: Int,
        positionMs: Long,
        into: CharGrowth,
    ) {
        val span = (endMs - startMs).coerceAtLeast(1L).toFloat()
        val elapsed = positionMs - startMs - charIndex * span * GROW_STAGGER
        val phase = (elapsed / (span * GROW_SPAN)).coerceIn(0f, 1f)
        val peakScale = scalePeak[charIndex]
        when {
            phase < GROW_IN -> {
                val t = smoothStepCurve(phase / GROW_IN)
                into.scale = 1f + (peakScale - 1f) * t
                into.shift = shiftPeak[charIndex] * t
                into.rise = risePeak[charIndex] * t
                into.bloom = bloomPeak[charIndex] * t
            }
            phase < GROW_HOLD -> {
                into.scale = peakScale
                into.shift = shiftPeak[charIndex]
                into.rise = risePeak[charIndex]
                into.bloom = bloomPeak[charIndex]
            }
            phase < GROW_OUT -> {
                val t = smoothStepCurve((phase - GROW_HOLD) / (GROW_OUT - GROW_HOLD))
                into.scale = peakScale + (1f - peakScale) * t
                into.shift = shiftPeak[charIndex] * (1f - t)
                into.rise = risePeak[charIndex] + (GROW_REST - risePeak[charIndex]) * t
                into.bloom = bloomPeak[charIndex] * (1f - t)
            }
            else -> {
                into.scale = 1f
                into.shift = 0f
                into.rise = GROW_REST
                into.bloom = 0f
            }
        }
    }
}

/** Where one letter of a [GrowingWord] is, filled in by [GrowingWord.sampleInto]. */
class CharGrowth {
    /** Swell, about the letter's own centre. 1 is the letter as laid out. */
    var scale: Float = 1f

    /** Lean away from the middle of the word, in ems. */
    var shift: Float = 0f

    /** Lift, in multiples of the ordinary sung-word rise. */
    var rise: Float = 0f

    /** Bloom, 0..1, at its own peak partway up rather than at the top. */
    var bloom: Float = 0f
}

/** How long a word takes to rise, and to settle back down once it is past. */
private const val RISE_MS = 700f

/** The quickest a word ever rises: a 90 ms syllable snapping up reads as a twitch. */
private const val RISE_MIN_MS = 250f

/**
 * How far up a word goes, as a share of the full lift, from how long it is held.
 * A word sung in [LIFT_QUICK_MS] or less only nudges up by [LIFT_FLOOR]; one
 * held for [LIFT_HELD_MS] or more goes the whole way.
 */
private fun liftHeight(word: LyricWord): Float {
    val held = (word.endMs - word.startMs).toFloat()
    val through = ((held - LIFT_QUICK_MS) / (LIFT_HELD_MS - LIFT_QUICK_MS)).coerceIn(0f, 1f)
    return LIFT_FLOOR + (1f - LIFT_FLOOR) * smoothStepCurve(through)
}

private const val LIFT_QUICK_MS = 150f
private const val LIFT_HELD_MS = 900f
private const val LIFT_FLOOR = 0.25f

/** Ease in and out of the ends, so the lift has no corners on it. */
private fun smoothStepCurve(fraction: Float) = fraction * fraction * (3f - 2f * fraction)

/**
 * Whether this word is held long enough, and is short enough, to be animated a
 * letter at a time. Scripts whose letters are not laid out side by side
 * independently are left alone — Han, kana and Hangul draw as blocks, and
 * right-to-left scripts join up. A hyphenated word is really two words.
 */
private fun LyricWord.canGrow(): Boolean {
    val length = text.length
    if (length == 0 || length > GROW_MAX_CHARS) return false
    if ('-' in text || text.any { it.isBlockScript() || it.isJoinedScript() }) return false
    val held = endMs - startMs
    return when {
        length == 1 -> held >= GROW_MIN_SOLO_MS
        length <= 3 -> held >= GROW_MIN_SHORT_MS + (length - 2) * GROW_SHORT_STEP_MS
        length == 4 -> held >= GROW_MIN_FOUR_MS
        else -> held >= GROW_MIN_LONG_MS && held >= length * GROW_MS_PER_CHAR
    }
}

/**
 * How much of the movement is taken back off the later letters of a word: a
 * long word's tail is still swelling after the singer has moved on, and a word
 * held only just long enough to qualify has no room for a wave at all.
 */
private fun decayRate(
    length: Int,
    heldMs: Float,
): Float {
    val long = length > GROW_DECAY_LONG_CHARS
    val quick = heldMs < GROW_DECAY_QUICK_MS
    if (!long && !quick) return 0f
    var strength = 0f
    if (long) {
        strength += minOf((length - GROW_DECAY_LONG_CHARS) / 5f, 1f) * GROW_DECAY_LONG
    }
    if (quick) {
        val short = maxOf(0f, 1f - (heldMs - GROW_DECAY_QUICK_FLOOR_MS) / 400f)
        strength += short * if (length > 3) GROW_DECAY_QUICK else GROW_DECAY_QUICK_TINY
    }
    return minOf(strength, GROW_DECAY_MAX)
}

private fun Char.isBlockScript(): Boolean =
    this in '一'..'鿿' || this in '぀'..'ゟ' ||
        this in '゠'..'ヿ' || this in '가'..'힯'

private fun Char.isJoinedScript(): Boolean = this in '֐'..'ࣿ'

/** Longest word worth running a wave through; past this it reads as a ripple. */
private const val GROW_MAX_CHARS = 7

/** How long a word of each length has to be held before it qualifies. */
private const val GROW_MIN_SOLO_MS = 1_100L
private const val GROW_MIN_SHORT_MS = 1_360L
private const val GROW_SHORT_STEP_MS = 140L
private const val GROW_MIN_FOUR_MS = 1_050L
private const val GROW_MIN_LONG_MS = 900L
private const val GROW_MS_PER_CHAR = 200L

private const val GROW_DECAY_LONG_CHARS = 5
private const val GROW_DECAY_QUICK_MS = 1_200f
private const val GROW_DECAY_QUICK_FLOOR_MS = 800f
private const val GROW_DECAY_LONG = 0.4f
private const val GROW_DECAY_QUICK = 0.3f
private const val GROW_DECAY_QUICK_TINY = 0.1f
private const val GROW_DECAY_MAX = 0.7f

/**
 * Each letter starts this far — as a share of the word's own length — after the
 * one before it, so the swell travels rather than pulsing.
 */
private const val GROW_STAGGER = 0.09f

/** The whole move runs half again as long as the word is held. */
private const val GROW_SPAN = 1.5f

/** Up by [GROW_IN], held to [GROW_HOLD], settled by [GROW_OUT]. */
private const val GROW_IN = 0.25f
private const val GROW_HOLD = 0.30f
private const val GROW_OUT = 0.75f

/** Where a letter comes to rest: the same small lift every sung word carries. */
private const val GROW_REST = 1f

/** The window over which a longer hold earns more of the treatment. */
private const val GROW_RAMP_MIN_MS = 400f
private const val GROW_RAMP_MAX_MS = 3_000f

/** Swell every qualifying letter gets, and the range the hold adds on top. */
private const val GROW_BASE_SHORT = 0.05f
private const val GROW_BASE_LONG = 0.04f
private const val GROW_SCALE_RANGE = 0.08f

/** The most any letter swells, which is what [GrowingWord] reads the lift off. */
private const val GROW_SCALE_CEILING = 0.1f

/** Taken back off the swell so it stops a hair short of the ceiling. */
private const val GROW_SCALE_TRIM = 0.98f

/** Lean, as a share of the font size at full swell. */
private const val GROW_SHIFT_EM = 25f / 34f

/** The bloom's floor, and what the hold adds to it. */
private const val GROW_BLOOM_FLOOR = 0.35f
private const val GROW_BLOOM_RANGE = 0.45f
private const val GROW_BLOOM_PACE_MS = 1_500f
private const val GROW_BLOOM_PACE_MAX = 1.1f
private const val GROW_BLOOM_SHORT = 0.85f
private const val GROW_BLOOM_LONG = 1.1f

/** A word held this long lifts as far as it is going to. */
private const val GROW_LIFT_PACE_MS = 2_000f
private const val GROW_LIFT_FLOOR = 0.3f