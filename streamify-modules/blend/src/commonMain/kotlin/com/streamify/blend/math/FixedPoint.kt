package com.streamify.blend.math

import kotlin.math.roundToLong

object FixedPoint {
    val YT_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    fun quantize1e6(value: Double): Long = (value * 1_000_000.0).roundToLong()

    fun isValidVideoId(videoId: String): Boolean = YT_ID_REGEX.matches(videoId)

    fun compareAscii(
        a: String,
        b: String,
    ): Int = a.compareTo(b)

    fun clamp(
        value: Double,
        min: Double,
        max: Double,
    ): Double = value.coerceIn(min, max)
}