package com.streamify.brain.ope

/**
 * Deterministic 64-bit SplitMix64 PRNG for cross-target (JVM / Native / WasmJS) parity.
 * Never use `kotlin.random.Random.Default` on replay-critical paths.
 */
internal class SplitMix64(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += 0x9E3779B97F4A7C15UL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return z xor (z ushr 31)
    }

    /** Uniform double in [0.0, 1.0) using the top 53 bits. */
    fun nextDouble(): Double {
        val bits = (nextLong() ushr 11)
        return bits.toDouble() / 9007199254740992.0
    }
}