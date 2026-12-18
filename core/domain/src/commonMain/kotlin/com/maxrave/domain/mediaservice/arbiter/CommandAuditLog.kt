package com.maxrave.domain.mediaservice.arbiter

/** Immutable forensic record emitted for every [PlaybackCommandArbiter] dispatch. */
data class CommandAuditEntry(
    val tsMonoMs: Long,
    val seq: Long,
    val queueEpoch: Long,
    val source: CommandSource,
    val commandName: String,
    val activeLease: PlaybackLease,
    val accepted: Boolean,
    val rejectReason: RejectReason? = null,
)

/**
 * Bounded circular ring buffer storing the most recent [capacity] command decisions
 * for fast root-cause forensics (~16 KB RAM at the default 128-entry capacity).
 *
 * Designed for single-thread confinement on the playback control thread.
 */
class CommandAuditLog(
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity > 0) { "capacity must be positive: $capacity" }
    }

    private val entries = arrayOfNulls<CommandAuditEntry>(capacity)
    private var writeIndex = 0
    private var count = 0

    fun record(entry: CommandAuditEntry) {
        entries[writeIndex] = entry
        writeIndex = (writeIndex + 1) % capacity
        if (count < capacity) {
            count++
        }
    }

    /** Returns recorded entries in chronological order (oldest first). */
    fun snapshot(): List<CommandAuditEntry> {
        if (count == 0) return emptyList()
        val start = if (count < capacity) 0 else writeIndex
        return List(count) { offset ->
            entries[(start + offset) % capacity]!!
        }
    }

    fun clear() {
        entries.fill(null)
        writeIndex = 0
        count = 0
    }

    companion object {
        const val DEFAULT_CAPACITY = 128
    }
}
