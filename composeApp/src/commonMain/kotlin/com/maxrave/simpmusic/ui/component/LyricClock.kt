package com.maxrave.simpmusic.ui.component

import kotlin.math.abs

/** One player reading and its transport state, consumed identically by the observer and the frame loop. */
internal data class LyricClockReading(
    val positionMs: Long,
    /** When the reading was sampled, on the caller's monotonic ms clock; NaN when unstamped. */
    val sampledAtMs: Double,
    /** Changes whenever the playhead jumps on purpose (seek, skip, restart); only change matters. */
    val discontinuity: Long,
    val isPlaying: Boolean,
)

/**
 * The lyric playhead: a clock that runs on its own frames and is *steered* by
 * player readings rather than set by them.
 *
 * Three rules:
 *  1. A reading is dated by when it was taken, not when it was seen, and is
 *     compared with where the song was at that moment — snapping to a late
 *     reading rolled the words back, refusing to froze them, easing to it
 *     rolled them back a line.
 *  2. Nothing but an announced jump moves the words backwards. A disagreeing
 *     reading without one is held until the next confirms it, and a confirmed
 *     gap behind the words is absorbed by running slower — never by stopping
 *     or reversing.
 *  3. Readings steer, they don't set: the newest believed reading carried
 *     forward at the learned playback rate is where the song is, and the
 *     words close the gap to it by running a little faster or slower. The
 *     rate is learned from the readings themselves, which is how a song at
 *     1.25x stays in step without being told.
 *
 * All times are milliseconds on the caller's monotonic clock. Plain
 * arithmetic with no Compose in it, so it can be tested frame by frame;
 * `rememberSweepPlayhead` is the composable that drives it.
 */
internal class LyricClock(
    startMs: Long,
) {
    /** Where the lyrics are drawn, in song milliseconds. */
    var displayedMs: Double = startMs.toDouble()
        private set

    private var lastNowMs = Double.NaN

    // The newest reading seen, to tell a new one from the same one again.
    private var lastReportMs = Long.MIN_VALUE
    private var lastSampledAtMs = Double.NaN

    /** When playback was last seen stopped; a reading taken before then was taken standing still. */
    private var heldAtMs = Double.NEGATIVE_INFINITY
    private var heldDiscontinuity: Long? = null

    private var lastDiscontinuity: Long? = null
    private var jumpPending = false

    // The newest reading believed: where the song was, and when.
    private var anchorAtMs = Double.NaN
    private var anchorMs = 0.0

    /** The playback rate, learned from how far the song moves between readings. */
    private var rate = 1.0

    // Readings believed since the playhead last jumped, oldest first.
    private val historyAt = DoubleArray(HISTORY)
    private val historyMs = DoubleArray(HISTORY)
    private var historySize = 0

    /** Whether the rate has been measured across a long enough stretch to be trusted. */
    private var rateSettled = false

    // A reading that disagreed with the anchor, kept until the next says whether it was real.
    private var suspectAtMs = Double.NaN
    private var suspectMs = 0L
    private var rejections = 0

    private var glideStartMs = Double.NaN
    private var glideOffsetMs = 0.0
    private var correctionGlide = false

    /** Forgets the run so far: frames stopped arriving, and the next [frame] starts a new one. */
    fun restart() {
        lastNowMs = Double.NaN
        jumpPending = false
        glideStartMs = Double.NaN
        clearSuspect()
    }

    /**
     * Playback is not moving as of [nowMs]. [preserveDisplay] freezes the
     * active visual baseline; initialization and announced jumps settle on
     * [positionMs] outright instead.
     */
    fun hold(
        positionMs: Long,
        nowMs: Double,
        discontinuity: Long? = lastDiscontinuity,
        preserveDisplay: Boolean = false,
    ) {
        restart()
        if (!preserveDisplay) displayedMs = positionMs.toDouble()
        heldAtMs = nowMs
        heldDiscontinuity = discontinuity
    }

    /**
     * Folds a transport reading in without advancing a frame. Returns the
     * value to display when the reading settles the display outright (paused,
     * or a hidden running panel following its reports), or null when the
     * frame loop should keep steering.
     */
    fun observe(
        reading: LyricClockReading,
        nowMs: Double,
        active: Boolean = true,
    ): Long? {
        if (reading.isPlaying) {
            if (active) return null
            restart()
            displayedMs = reading.positionMs.toDouble()
            heldAtMs = Double.NEGATIVE_INFINITY
            heldDiscontinuity = null
        } else {
            val sameDiscontinuity = (heldDiscontinuity ?: lastDiscontinuity) == reading.discontinuity
            hold(reading.positionMs, nowMs, reading.discontinuity, preserveDisplay = active && sameDiscontinuity)
        }
        return displayedMs.toLong()
    }

    /** Frame entry point taking a whole [reading]; see the four-argument [frame]. */
    fun frame(
        nowMs: Double,
        reading: LyricClockReading,
    ): Long {
        observe(reading, nowMs)?.let { return it }
        return frame(nowMs, reading.positionMs, reading.sampledAtMs, reading.discontinuity)
    }

    /**
     * Advances to the frame at [nowMs] and returns where the lyrics draw.
     *
     * [reportedMs] is the player's latest reading and [sampledAtMs] when it
     * was taken (NaN = unstamped, dated by the first frame that sees it).
     * [discontinuity] is any value that changes when the playhead jumps on
     * purpose; only its changing matters.
     */
    fun frame(
        nowMs: Double,
        reportedMs: Long,
        sampledAtMs: Double,
        discontinuity: Long,
    ): Long {
        val firstOfRun = lastNowMs.isNaN()
        if (discontinuity != lastDiscontinuity) {
            if (lastDiscontinuity != null && !firstOfRun) jumpPending = true
            lastDiscontinuity = discontinuity
        }
        val isNew =
            reportedMs != lastReportMs ||
                (!sampledAtMs.isNaN() && sampledAtMs != lastSampledAtMs)
        lastReportMs = reportedMs
        lastSampledAtMs = sampledAtMs

        if (firstOfRun) {
            lastNowMs = nowMs
            val resuming = heldDiscontinuity == discontinuity
            heldDiscontinuity = null
            // Taken while stopped, the song is still there however long ago it
            // was taken; taken while playing, it has moved on since by as much.
            val takenAt =
                when {
                    sampledAtMs.isNaN() || sampledAtMs <= heldAtMs -> nowMs
                    else -> minOf(sampledAtMs, nowMs)
                }
            anchor(takenAt, reportedMs)
            val target = targetAt(nowMs)
            // A resume estimate behind the held display is not a seek: keep the
            // held display and steer to the new anchor from here.
            if (!resuming || target >= displayedMs) displayedMs = target
            return displayedMs.toLong()
        }

        // Carried up to this frame on what was known before it, and only then
        // corrected by anything new: a jump folded in first would be advanced
        // by this frame a second time.
        val dt = (nowMs - lastNowMs).coerceAtLeast(0.0)
        lastNowMs = nowMs
        advance(nowMs, dt)

        if (isNew) {
            val takenAt = if (sampledAtMs.isNaN()) nowMs else minOf(sampledAtMs, nowMs)
            val previousTarget = targetAt(nowMs)
            if (takenAt >= anchorAtMs || jumpPending) take(nowMs, takenAt, reportedMs)
            if (correctionGlide && !glideStartMs.isNaN() && targetAt(nowMs) < previousTarget) {
                // A correction glide's offset belongs to its old target; a lower
                // anchor would drag the next frame back, so return to steering.
                glideStartMs = Double.NaN
            }
        }
        return displayedMs.toLong()
    }

    /** Folds one new reading in — or holds it back, if it disagrees with the song so far. */
    private fun take(
        nowMs: Double,
        takenAt: Double,
        reportedMs: Long,
    ) {
        if (jumpPending) {
            jumpPending = false
            clearSuspect()
            anchor(takenAt, reportedMs)
            jumpTo(nowMs)
            return
        }
        val elapsed = takenAt - anchorAtMs
        if (abs(reportedMs - (anchorMs + elapsed * rate)) <= tolerance(elapsed)) {
            clearSuspect()
            anchor(takenAt, reportedMs, continues = true)
            return
        }
        // Off with nothing announced. One such reading is a bad reading; a
        // second agreeing with it is the song somewhere else. A run of them
        // means the picture so far is wrong — taken rather than refused
        // forever, which is a clock that has stopped listening.
        val sinceSuspect = takenAt - suspectAtMs
        val agrees =
            !suspectAtMs.isNaN() && sinceSuspect >= 0 &&
                abs(reportedMs - (suspectMs + sinceSuspect * rate)) <= tolerance(sinceSuspect)
        rejections++
        if (agrees) {
            val firstAt = suspectAtMs
            val first = suspectMs
            clearSuspect()
            anchor(firstAt, first)
            anchor(takenAt, reportedMs, continues = true)
        } else if (rejections > MAX_REJECTIONS) {
            clearSuspect()
            anchor(takenAt, reportedMs)
            // From here advance() closes the gap: glides forward when ahead,
            // slows when behind — still never backwards.
        } else {
            suspectAtMs = takenAt
            suspectMs = reportedMs
        }
    }

    /** How far a reading [elapsedMs] after the last may stray before it is doubted. */
    private fun tolerance(elapsedMs: Double): Double = OUTLIER_MS + abs(elapsedMs) * if (rateSettled) RATE_SLACK else UNSETTLED_RATE_SLACK

    /** Believes a reading. [continues] says the song did not jump between it and the last, so they measure the rate. */
    private fun anchor(
        atMs: Double,
        positionMs: Long,
        continues: Boolean = false,
    ) {
        anchorAtMs = atMs
        anchorMs = positionMs.toDouble()
        if (!continues) historySize = 0
        if (historySize == HISTORY) {
            historyAt.copyInto(historyAt, 0, 1, HISTORY)
            historyMs.copyInto(historyMs, 0, 1, HISTORY)
            historySize--
        }
        historyAt[historySize] = atMs
        historyMs[historySize] = anchorMs
        historySize++
        learnRate()
    }

    /**
     * The rate, measured from the oldest reading within [RATE_WINDOW_MS] to the
     * newest — across seconds, player jitter is a fraction of a percent. Until
     * enough span exists, a rough step from the last pair at half weight.
     */
    private fun learnRate() {
        val newest = historySize - 1
        if (newest < 1) return
        var oldest = 0
        while (oldest < newest && historyAt[newest] - historyAt[oldest] > RATE_WINDOW_MS) oldest++
        val span = historyAt[newest] - historyAt[oldest]
        if (span >= MIN_RATE_SPAN_MS) {
            rate = ((historyMs[newest] - historyMs[oldest]) / span).coerceIn(MIN_RATE, MAX_RATE)
            rateSettled = true
            return
        }
        val pairSpan = historyAt[newest] - historyAt[newest - 1]
        if (!rateSettled && pairSpan >= MIN_PAIR_SPAN_MS) {
            val measured = ((historyMs[newest] - historyMs[newest - 1]) / pairSpan).coerceIn(MIN_RATE, MAX_RATE)
            rate += (measured - rate) * PAIR_LEARNING
        }
    }

    private fun clearSuspect() {
        suspectAtMs = Double.NaN
        rejections = 0
    }

    private fun advance(
        nowMs: Double,
        dt: Double,
    ) {
        val target = targetAt(nowMs)
        val step = dt * rate
        val error = target - (displayedMs + step)
        when {
            !glideStartMs.isNaN() -> {
                val progress = (nowMs - glideStartMs) / GLIDE_MS
                if (progress >= 1.0) {
                    displayedMs = target
                    glideStartMs = Double.NaN
                } else {
                    // The offset eases out while the target keeps moving, so
                    // the glide lands on a playhead that is still running.
                    displayedMs = target + glideOffsetMs * (1.0 - smoothstep(progress))
                }
            }
            // Confirmed, unannounced, and far: another part of the song, jumped to.
            error <= -LOST_MS || error >= LOST_MS -> {
                displayedMs = target
            }
            error >= GLIDE_FROM_MS -> {
                startGlide(nowMs - dt, displayedMs - (target - step), correction = true)
                displayedMs = target + glideOffsetMs * (1.0 - smoothstep(dt / GLIDE_MS))
            }
            else -> {
                // Behind runs fast, ahead runs slow — floored well above zero,
                // so the words never stop to wait.
                val closing = error * (dt / (dt + CORRECTION_MS))
                displayedMs += step + closing.coerceIn(-MAX_SLOW * step, MAX_SLEW * step)
            }
        }
    }

    /** An announced jump: rolled to over [GLIDE_MS] when near, taken at once when far. */
    private fun jumpTo(nowMs: Double) {
        val offset = displayedMs - targetAt(nowMs)
        if (abs(offset) > GLIDE_MAX_MS) {
            displayedMs = targetAt(nowMs)
            glideStartMs = Double.NaN
        } else {
            startGlide(nowMs, offset)
        }
    }

    private fun startGlide(
        startMs: Double,
        offsetMs: Double,
        correction: Boolean = false,
    ) {
        glideStartMs = startMs
        glideOffsetMs = offsetMs
        correctionGlide = correction
    }

    /** Where the song is at [atMs]: the newest reading believed, carried forward. */
    private fun targetAt(atMs: Double): Double = anchorMs + (atMs - anchorAtMs) * rate
}

private fun smoothstep(fraction: Double): Double {
    val t = fraction.coerceIn(0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
}

/** A dated reading this far off where the song should be is not noise. */
private const val OUTLIER_MS = 250.0

/** Extra allowance per millisecond between readings, wider until the rate is measured. */
private const val RATE_SLACK = 0.2
private const val UNSETTLED_RATE_SLACK = 0.75

/** Readings refused in a row before the next is taken whatever it says. */
private const val MAX_REJECTIONS = 2

/** The rate is measured across spans of at least this and at most [RATE_WINDOW_MS]. */
private const val MIN_RATE_SPAN_MS = 900.0
private const val RATE_WINDOW_MS = 4_000.0
private const val HISTORY = 16

/** Before then, a rough step from each pair at least this far apart. */
private const val MIN_PAIR_SPAN_MS = 300.0
private const val PAIR_LEARNING = 0.5

/** Playback rates the clock may conclude; a measurement outside is noise. */
private const val MIN_RATE = 0.25
private const val MAX_RATE = 4.0

/** Gap-closing time constant, capped at [MAX_SLEW] faster and [MAX_SLOW] slower. */
private const val CORRECTION_MS = 600.0
private const val MAX_SLEW = 0.25
private const val MAX_SLOW = 0.5

/** Behind by this much, the words catch up over [GLIDE_MS] rather than by running fast. */
private const val GLIDE_FROM_MS = 300.0
private const val GLIDE_MS = 260.0

/** An announced jump further than this is taken at once rather than rolled through. */
private const val GLIDE_MAX_MS = 2_000.0

/** A confirmed gap this wide either way is another part of the song, and is jumped to. */
private const val LOST_MS = 3_000.0