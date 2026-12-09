package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the steered lyric clock frame by frame: extrapolation between sparse
 * readings, rate learning (and its clamp), the never-backwards rule without
 * an announced jump, suspect-reading confirmation, seek glides, and holds.
 */
class LyricClockTest {
    private fun reading(
        positionMs: Long,
        sampledAtMs: Double,
        discontinuity: Long = 0L,
        isPlaying: Boolean = true,
    ): LyricClockReading =
        LyricClockReading(
            positionMs = positionMs,
            sampledAtMs = sampledAtMs,
            discontinuity = discontinuity,
            isPlaying = isPlaying,
        )

    /** Drives [clock] on a 16 ms frame grid, feeding the newest reading sampled by each frame. */
    private fun drive(
        clock: LyricClock,
        readings: List<LyricClockReading>,
        untilMs: Double,
        stepMs: Double = 16.0,
    ): List<Pair<Double, Long>> {
        val out = mutableListOf<Pair<Double, Long>>()
        var t = 0.0
        while (t <= untilMs) {
            val current = readings.last { it.sampledAtMs <= t }
            out += t to clock.frame(t, current)
            t += stepMs
        }
        return out
    }

    /** Readings every 200 ms of wall time for a song advancing [rate]x. */
    private fun steadyReadings(
        rate: Double,
        untilMs: Double,
        everyMs: Double = 200.0,
    ): List<LyricClockReading> {
        val out = ArrayList<LyricClockReading>()
        var t = 0.0
        while (t <= untilMs) {
            out += reading((t * rate).toLong(), t)
            t += everyMs
        }
        return out
    }

    @Test
    fun extrapolatesBetweenReadingsAtUnityRate() {
        val clock = LyricClock(0L)
        val shown = drive(clock, steadyReadings(1.0, 1_000.0), untilMs = 1_000.0)
        assertTrue(shown.zipWithNext().all { (a, b) -> b.second >= a.second }, "moved backwards: $shown")
        val atEnd = shown.last().second
        assertTrue(atEnd in 900L..1_000L, "at $atEnd, want ~1000")
    }

    @Test
    fun learnsACustomRateAndTracksIt() {
        val clock = LyricClock(0L)
        // Song advances 1.5x; after the first second the clock has measured it.
        val shown = drive(clock, steadyReadings(1.5, 2_000.0), untilMs = 2_000.0)
        assertTrue(shown.zipWithNext().all { (a, b) -> b.second >= a.second }, "moved backwards: $shown")
        val atEnd = shown.last().second
        assertTrue(atEnd in 2_850L..3_000L, "at $atEnd, want ~3000 (1.5x of 2000ms)")
    }

    @Test
    fun settledRateIsKeptWhenLaterReadingsRampFaster() {
        // Readings every 400 ms whose implied rate ramps 1x, 1.5x, 2x, ... to a 10x
        // plateau. The rate settles early (window average over the first stretch);
        // once settled it is not re-measured upward by readings that fall outside
        // tolerance — they go suspect/reset instead — so the words keep advancing
        // at the settled rate rather than chasing the ramp. (The 4x clamp bounds
        // the measurement itself; sustained faster readings never reach it.)
        val readings = ArrayList<LyricClockReading>()
        var position = 0L
        var t = 0.0
        var step = 0
        while (t <= 12_000.0) {
            readings += reading(position, sampledAtMs = t)
            val impliedRate = minOf(1.0 + step * 0.5, 10.0)
            position += (400.0 * impliedRate).toLong()
            step++
            t += 400.0
        }
        val clock = LyricClock(0L)
        val shown = drive(clock, readings, untilMs = 12_000.0)
        assertTrue(shown.zipWithNext().all { (a, b) -> b.second >= a.second }, "moved backwards: $shown")

        fun at(millis: Double): Long = shown.minByOrNull { kotlin.math.abs(it.first - millis) }!!.second

        val advance = at(12_000.0) - at(11_000.0)
        assertTrue(advance in 1_300L..1_700L, "advanced $advance in the last second, want ~1500 (the settled first-stretch rate)")
    }

    @Test
    fun disagreeingReadingWithoutAnnouncementNeverMovesWordsBackwards() {
        val clock = LyricClock(0L)
        // Steady 1x to t=1000, then a lone bad reading claiming the song is at 200,
        // then a second one agreeing with it (the song really is behind now).
        val readings =
            steadyReadings(1.0, 1_000.0) +
                listOf(
                    reading(200L, sampledAtMs = 1_000.0),
                    reading(400L, sampledAtMs = 1_200.0),
                    reading(600L, sampledAtMs = 1_400.0),
                )
        val shown = drive(clock, readings, untilMs = 2_000.0)
        assertTrue(
            shown.zipWithNext().all { (a, b) -> b.second >= a.second },
            "moved backwards without an announced jump: $shown",
        )
        val atEnd = shown.last().second
        // Absorbed by slowing: behind the 1x trajectory, still moving forward.
        assertTrue(atEnd in 1_200L..2_000L, "at $atEnd, want absorbed-behind, not snapped back to ~800")
    }

    @Test
    fun announcedBackwardJumpGlidesToTheNewPlace() {
        val clock = LyricClock(0L)
        val readings =
            steadyReadings(1.0, 2_000.0) +
                listOf(
                    reading(500L, sampledAtMs = 2_000.0, discontinuity = 1L),
                    reading(700L, sampledAtMs = 2_200.0, discontinuity = 1L),
                    reading(900L, sampledAtMs = 2_400.0, discontinuity = 1L),
                )
        val shown = drive(clock, readings, untilMs = 2_600.0)

        fun at(t: Double): Long = shown.minByOrNull { kotlin.math.abs(it.first - t) }!!.second

        assertTrue(at(2_100.0) < 2_000L, "glide should have started rolling back by 2100, was ${at(2_100.0)}")
        val landed = at(2_600.0)
        assertTrue(landed in 1_050L..1_150L, "at $landed after glide, want ~1100 (500 + 600ms of song)")
    }

    @Test
    fun pauseHoldsAndResumeDoesNotLeap() {
        val clock = LyricClock(0L)
        drive(clock, steadyReadings(1.0, 1_000.0), untilMs = 1_000.0)
        val held =
            clock.observe(
                reading(1_000L, sampledAtMs = 1_000.0, isPlaying = false),
                nowMs = 1_000.0,
                active = true,
            )
        assertNotNull(held)
        assertTrue(held in 900L..1_000L, "held at $held, want ~1000")

        // Four seconds later the same still-standing reading resumes playback:
        // the words continue from where they held, not from where extrapolation ran.
        val resumed =
            clock.frame(
                5_000.0,
                reading(1_000L, sampledAtMs = 1_000.0),
            )
        assertTrue(resumed in 900L..1_100L, "resumed at $resumed, want ~1000 not ~5000")

        val next =
            clock.frame(
                5_016.0,
                reading(1_016L, sampledAtMs = 5_016.0),
            )
        assertTrue(next in 1_008L..1_024L, "next frame at $next, want ~1016")
    }
}