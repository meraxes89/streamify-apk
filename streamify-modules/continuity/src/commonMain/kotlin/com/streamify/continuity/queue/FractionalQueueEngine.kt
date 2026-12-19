package com.streamify.continuity.queue

import com.streamify.continuity.protocol.ConnectQueueDeltaOp
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.QueueDeltaOpType
import kotlin.random.Random

/**
 * Explicit sizing profile for [FractionalQueueEngine.windowAround] so compact
 * wire previews can never silently collapse a hydrated UI queue window.
 */
enum class QueueWindowProfile(val prevCount: Int, val nextCount: Int) {
    SYNC_PREVIEW(prevCount = 1, nextCount = 3),
    FULL_UI(prevCount = 5, nextCount = 50),
}

/**
 * Conflict-free queue engine using immutable `queue_item_id` (UUIDv7) + Base-62 LexoRank
 * fractional sort keys. All mutations are commutative & position-independent.
 */
class FractionalQueueEngine(
    private val deltaRingCapacity: Int = DEFAULT_DELTA_RING_CAPACITY,
) {
    private val itemsById = LinkedHashMap<String, ConnectQueueWindowItem>()
    private val deltaRing = ArrayDeque<ConnectQueueDeltaOp>()

    var version: Long = 0L
        private set

    fun orderedItems(): List<ConnectQueueWindowItem> =
        itemsById.values.sortedWith(compareBy<ConnectQueueWindowItem> { it.sortKey }.thenBy { it.queueItemId })

    fun queueHash(): String = computeQueueHash(orderedItems())

    fun windowAround(
        currentQueueItemId: String?,
        profile: QueueWindowProfile,
    ): List<ConnectQueueWindowItem> {
        val sorted = orderedItems()
        if (sorted.isEmpty()) return emptyList()
        val idx = if (currentQueueItemId != null) {
            sorted.indexOfFirst { it.queueItemId == currentQueueItemId }.coerceAtLeast(0)
        } else {
            0
        }
        val fromIdx = (idx - profile.prevCount).coerceAtLeast(0)
        val toIdx = (idx + 1 + profile.nextCount).coerceAtMost(sorted.size)
        return sorted.subList(fromIdx, toIdx)
    }

    fun replaceAll(items: List<ConnectQueueWindowItem>, newVersion: Long = version + 1L) {
        itemsById.clear()
        for (item in items) {
            itemsById[item.queueItemId] = item
        }
        version = newVersion
        deltaRing.clear()
    }

    fun insert(item: ConnectQueueWindowItem): ConnectQueueDeltaOp {
        itemsById[item.queueItemId] = item
        version++
        val op = ConnectQueueDeltaOp(queueVersion = version, op = QueueDeltaOpType.INSERT, item = item)
        appendDelta(op)
        return op
    }

    fun move(queueItemId: String, newSortKey: String): ConnectQueueDeltaOp? {
        val existing = itemsById[queueItemId] ?: return null
        val updated = existing.copy(sortKey = newSortKey)
        itemsById[queueItemId] = updated
        version++
        val op = ConnectQueueDeltaOp(queueVersion = version, op = QueueDeltaOpType.MOVE, item = updated)
        appendDelta(op)
        return op
    }

    fun delete(queueItemId: String): ConnectQueueDeltaOp? {
        val removed = itemsById.remove(queueItemId) ?: return null
        version++
        val op = ConnectQueueDeltaOp(queueVersion = version, op = QueueDeltaOpType.DELETE, item = removed)
        appendDelta(op)
        return op
    }

    fun deltasSince(sinceVersion: Long): List<ConnectQueueDeltaOp>? {
        if (sinceVersion >= version) return emptyList()
        if (deltaRing.isEmpty() || version - sinceVersion > deltaRing.size) return null
        return deltaRing.filter { it.queueVersion > sinceVersion }
    }

    fun applyDelta(op: ConnectQueueDeltaOp) {
        when (op.op) {
            QueueDeltaOpType.INSERT, QueueDeltaOpType.MOVE -> itemsById[op.item.queueItemId] = op.item
            QueueDeltaOpType.DELETE -> itemsById.remove(op.item.queueItemId)
        }
        if (op.queueVersion > version) version = op.queueVersion
        appendDelta(op)
    }

    private fun appendDelta(op: ConnectQueueDeltaOp) {
        if (deltaRing.size >= deltaRingCapacity) {
            deltaRing.removeFirst()
        }
        deltaRing.addLast(op)
    }

    companion object {
        const val DEFAULT_DELTA_RING_CAPACITY = 16
        private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        private const val BASE = 62

        fun computeQueueHash(ordered: List<ConnectQueueWindowItem>): String {
            var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
            val prime = 1099511628211L
            for (item in ordered) {
                for (ch in item.queueItemId) {
                    hash = (hash xor ch.code.toLong()) * prime
                }
                hash = (hash xor '|'.code.toLong()) * prime
                for (ch in item.sortKey) {
                    hash = (hash xor ch.code.toLong()) * prime
                }
                hash = (hash xor ';'.code.toLong()) * prime
            }
            return hash.toULong().toString(16)
        }

        fun generateUuidV7(nowMs: Long): String {
            val tsHex = nowMs.toULong().toString(16).padStart(12, '0').takeLast(12)
            val randA = Random.nextInt(0, 0x1000).toString(16).padStart(3, '0')
            val randB = (0x8000 or Random.nextInt(0, 0x4000)).toString(16).padStart(4, '0')
            val randC = Random.nextLong(0L, 0x1_0000_0000_0000L).toULong().toString(16).padStart(12, '0')
            return "${tsHex.substring(0, 8)}-${tsHex.substring(8, 12)}-7$randA-$randB-$randC"
        }

        /**
         * Generates a Base-62 fractional sort key strictly between [before] and [after]
         * under standard lexicographical (`String.compareTo`) ordering.
         */
        fun keyBetween(before: String?, after: String?): String {
            val a = before ?: ""
            var upper: String? = after
            val b = after ?: ""
            if (before != null && after != null) {
                require(before < after) { "before ($before) must be < after ($after)" }
            }
            val sb = StringBuilder()
            var i = 0
            while (true) {
                val lo = if (i < a.length) ALPHABET.indexOf(a[i]) else 0
                val hi = if (upper != null && i < b.length) ALPHABET.indexOf(b[i]) else BASE
                if (hi - lo > 1) {
                    val mid = lo + (hi - lo) / 2
                    sb.append(ALPHABET[mid])
                    return sb.toString()
                }
                sb.append(ALPHABET[lo])
                if (upper != null && i < b.length && a.getOrNull(i) != b[i]) {
                    // Prefix diverged by 1 step (e.g. 'A' vs 'B'); append midpoint below BASE on next digit.
                    upper = null
                }
                i++
            }
        }
    }
}
