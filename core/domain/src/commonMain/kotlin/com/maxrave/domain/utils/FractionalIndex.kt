package com.maxrave.domain.utils

import kotlin.random.Random

/**
 * Collision-resistant Base-62 jittered fractional indexing for playlist track ordering.
 *
 * Parity invariant: bytewise ASCII ordering (`COLLATE "C"` in Postgres, `BINARY` in SQLite,
 * `String.compareTo` in Kotlin) produces identical ordering across all 4 KMP targets + DB.
 */
object FractionalIndex {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val BASE = 62
    private const val MAX_DIGIT = 61
    const val DEFAULT_ANCHOR = "V"
    const val REBALANCE_THRESHOLD_LENGTH = 64

    fun between(
        prev: String?,
        next: String?,
        jitterRng: () -> Int = { Random.nextInt() },
    ): String {
        require(prev == null || next == null || prev < next) {
            "Invalid bounds: prev ($prev) must be strictly < next ($next)"
        }
        val baseMid = computeStrictMidpoint(prev ?: "", next)
        val jitter = buildJitter(3, jitterRng)
        return baseMid + jitter
    }

    /**
     * Generates [count] evenly spaced valid fixed-width Base-62 keys in strict ascending order.
     *
     * Uses a 4-character Base-62 space (62^4 = 14,776,336 slots) matching the server's
     * `private._plane_g_rebalance_keys` so rebalancing 300+ tracks stays at 4 chars instead
     * of degenerating into a 64-char `zzzz...` chain.
     */
    fun rebalance(
        count: Int,
        jitterRng: () -> Int = { Random.nextInt() },
    ): List<String> {
        if (count <= 0) return emptyList()
        val totalSlots = 14_000_000L
        val step = (totalSlots / (count.toLong() + 1L)).coerceAtLeast(1L)
        val keys = ArrayList<String>(count)
        var lastVal = -1L
        for (i in 1..count) {
            var v = (i.toLong() * step).coerceAtLeast(lastVal + 1L)
            // Keep keys compatible with isValid() (trailing char must not be '0').
            if (v % BASE == 0L) v += 1L
            lastVal = v
            keys.add(encodeBase62Fixed4(v.toInt()))
        }
        return keys
    }

    private fun encodeBase62Fixed4(value: Int): String {
        val v = value.coerceIn(0, 14_776_335)
        val c0 = ALPHABET[(v / (62 * 62 * 62)) % 62]
        val c1 = ALPHABET[(v / (62 * 62)) % 62]
        val c2 = ALPHABET[(v / 62) % 62]
        val c3 = ALPHABET[v % 62]
        return "$c0$c1$c2$c3"
    }

    fun needsRebalance(key: String): Boolean = key.length >= REBALANCE_THRESHOLD_LENGTH

    fun isValid(key: String): Boolean =
        key.length in 1..128 &&
            key.last() != '0' &&
            key.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }

    private fun computeStrictMidpoint(
        prev: String,
        next: String?,
    ): String {
        val sb = StringBuilder()
        var i = 0
        while (true) {
            val dPrev = if (i < prev.length) charToDigit(prev[i]) else 0
            val dNext =
                if (next == null) {
                    BASE
                } else if (i < next.length) {
                    charToDigit(next[i])
                } else {
                    error("Unreachable: next exhausted before divergence")
                }

            if (dNext - dPrev >= 2) {
                val mid = (dPrev + dNext) / 2
                sb.append(ALPHABET[mid])
                return sb.toString()
            }

            sb.append(ALPHABET[dPrev])
            if (dNext - dPrev == 1) {
                return appendAbovePrev(sb, prev, i + 1)
            }
            i++
        }
    }

    private fun appendAbovePrev(
        sb: StringBuilder,
        prev: String,
        startIndex: Int,
    ): String {
        var i = startIndex
        while (true) {
            val dPrev = if (i < prev.length) charToDigit(prev[i]) else 0
            if (dPrev < MAX_DIGIT) {
                val mid = (dPrev + BASE) / 2
                sb.append(ALPHABET[mid])
                return sb.toString()
            }
            sb.append(ALPHABET[MAX_DIGIT])
            i++
        }
    }

    private fun buildJitter(
        length: Int,
        rng: () -> Int,
    ): String {
        val sb = StringBuilder(length)
        for (idx in 0 until length) {
            val nonNeg = rng().and(0x7FFFFFFF)
            val digit =
                if (idx == length - 1) {
                    1 + (nonNeg % (BASE - 1))
                } else {
                    nonNeg % BASE
                }
            sb.append(ALPHABET[digit])
        }
        return sb.toString()
    }

    private fun charToDigit(c: Char): Int =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'A'..'Z' -> c - 'A' + 10
            in 'a'..'z' -> c - 'a' + 36
            else -> error("Invalid fractional index char: $c")
        }
}
