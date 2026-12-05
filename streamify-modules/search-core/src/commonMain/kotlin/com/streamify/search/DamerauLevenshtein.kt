package com.streamify.search

import kotlin.math.abs

/**
 * Bounded optimal string alignment (restricted Damerau-Levenshtein) distance.
 * Returns -1 when the edit distance exceeds [maxDistance].
 */
object DamerauLevenshtein {
    fun maxAllowedEdits(tokenLength: Int): Int =
        when {
            tokenLength <= 3 -> 0
            tokenLength <= 5 -> 1
            else -> 2
        }

    fun boundedDistance(
        a: String,
        b: String,
        maxDistance: Int,
    ): Int {
        if (a == b) return 0
        val n = a.length
        val m = b.length
        if (abs(n - m) > maxDistance) return -1
        if (maxDistance == 0) return -1
        if (n == 0) return m
        if (m == 0) return n

        var prevPrev = IntArray(m + 1)
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)

        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            val ai = a[i - 1]
            for (j in 1..m) {
                val cost = if (ai == b[j - 1]) 0 else 1
                var best =
                    minOf(
                        prev[j] + 1,
                        curr[j - 1] + 1,
                        prev[j - 1] + cost,
                    )
                if (i > 1 && j > 1 && ai == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, prevPrev[j - 2] + 1)
                }
                curr[j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > maxDistance) return -1

            val tmp = prevPrev
            prevPrev = prev
            prev = curr
            curr = tmp
        }

        val result = prev[m]
        return if (result <= maxDistance) result else -1
    }
}
