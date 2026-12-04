/**
 * Pure, deterministic experiment bucketing: FNV-1a 64 hashing of the salted subject key plus
 * weighted variant assignment. Stickiness across sessions is the caller's job (persist the
 * chosen variant through the runtime store's `"exp.<name>"` refs).
 */
package com.streamify.sdui.core.experiment

import com.streamify.sdui.contract.SduiExperimentSpec

/**
 * One assignment: the chosen [variant] and the [bucket] (0..9999) that produced it.
 */
data class SduiExperimentAssignment(
    val variant: String,
    val bucket: Int,
)

/**
 * Deterministic bucketer — same inputs always yield the same assignment, on every target.
 *
 * Hash input: `"<salt>|<name>|<subjectKey>"` where `<salt>` is the experiment's salt or its
 * name when null. The digest is FNV-1a 64 over the string's UTF-16 code units (Char values) —
 * NOT its UTF-8 bytes: this keeps JVM/Native/Wasm behavior byte-identical without a UTF-8
 * encoder in common code, and for the ASCII experiment/subject keys used in practice the two
 * are identical.
 */
class SduiExperimentBucketer {

    /**
     * FNV-1a 64: offset basis 14695981039346656037, prime 1099511628211, iterated over the
     * UTF-16 code units of [input].
     */
    fun fnv1a64(input: String): ULong {
        var hash = FNV_OFFSET_BASIS
        for (index in input.indices) {
            hash = (hash xor input[index].code.toULong()) * FNV_PRIME
        }
        return hash
    }

    /**
     * Bucket of [subjectKey] in [experiment]: `(fnv1a64("<salt>|<name>|<subject>") mod 10000)`,
     * i.e. 0..9999.
     */
    fun bucket(experiment: SduiExperimentSpec, subjectKey: String): Int {
        val digest = fnv1a64("${experiment.salt ?: experiment.name}|${experiment.name}|$subjectKey")
        return (digest % BUCKET_SPACE).toInt()
    }

    /**
     * Weighted assignment for [subjectKey]: effective variants are those with weight > 0 (at
     * least one is required — [IllegalArgumentException] otherwise, matching the validator's
     * BAD_EXPERIMENT rule). The bucket is folded into [0, totalWeight) and the cumulative walk
     * picks the covering variant.
     */
    fun assign(experiment: SduiExperimentSpec, subjectKey: String): SduiExperimentAssignment {
        val effective = experiment.variants.filter { it.weight > 0 }
        require(effective.isNotEmpty()) {
            "experiment '${experiment.name}' has no variant with positive weight"
        }
        val totalWeight: Long = effective.sumOf { it.weight.toLong() }
        require(totalWeight > 0L) { "experiment '${experiment.name}' has zero total weight" }
        val bucket = bucket(experiment, subjectKey)
        var position: Long = if (totalWeight <= BUCKET_SPACE.toLong()) {
            bucket.toLong() % totalWeight
        } else {
            (bucket.toLong() * totalWeight) / BUCKET_SPACE.toLong()
        }
        for (variant in effective) {
            position -= variant.weight.toLong()
            if (position < 0L) {
                return SduiExperimentAssignment(variant = variant.name, bucket = bucket)
            }
        }
        // Unreachable when totalWeight > 0; last resort for numerical safety.
        return SduiExperimentAssignment(variant = effective.last().name, bucket = bucket)
    }

    private companion object {
        const val FNV_OFFSET_BASIS: ULong = 14695981039346656037uL
        const val FNV_PRIME: ULong = 1099511628211uL
        const val BUCKET_SPACE: ULong = 10_000uL
    }
}
