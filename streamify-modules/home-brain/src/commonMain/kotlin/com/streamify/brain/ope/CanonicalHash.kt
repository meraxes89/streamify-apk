package com.streamify.brain.ope

/**
 * Pure-Kotlin 64-bit FNV-1a hashing utilities for deterministic canonical IDs and candidate-set hashes.
 * Never hashes floating-point bits so WasmJS, JVM, and iOS Native produce identical hashes.
 */
internal object CanonicalHash {
    private const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325
    private const val FNV_PRIME = 1099511628211L // 0x100000001b3

    fun hash64(value: String): Long {
        var h = FNV_OFFSET_BASIS
        for (i in value.indices) {
            val c = value[i].code
            h = (h xor (c and 0xFF).toLong()) * FNV_PRIME
            h = (h xor ((c ushr 8) and 0xFF).toLong()) * FNV_PRIME
        }
        return h
    }

    /**
     * Order-independent 64-bit hash over sorted canonical item IDs.
     */
    fun candidateSetHash(ids: Collection<String>): Long {
        if (ids.isEmpty()) return 0L
        val sorted = ids.distinct().sorted()
        var h = FNV_OFFSET_BASIS
        for (id in sorted) {
            h = (h xor hash64(id)) * FNV_PRIME
        }
        return h
    }
}