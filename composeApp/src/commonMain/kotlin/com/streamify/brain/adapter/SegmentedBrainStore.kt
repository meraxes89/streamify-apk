package com.streamify.brain.adapter

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.policy.PropensityRecord
import com.streamify.brain.spi.CachedCandidatePool
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.PropensityLedgerPort
import com.streamify.brain.spi.PropensityLedgerQuery
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.StoredTasteModel
import com.streamify.brain.spi.TasteStorePort
import com.streamify.brain.api.SubjectRef
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Minimal append + snapshot persistence the HomeBrain adapters need, implemented per platform
 * (segmented append log + compacted snapshot files on Android/JVM/iOS; localStorage on wasmJs).
 * Writes are whole-string; the platform side decides how to make them cheap.
 *
 * Public (not internal) because the Android actual's `install(Context)` hook is called from the
 * `:androidApp` module at process start, before Koin resolves any brain adapter.
 */
interface BrainSegmentWriter {
    /** Appends one JSON line to `log` and returns the new line count. */
    suspend fun appendLine(segment: String, line: String): Long

    /** Rewrites a segment's compacted snapshot (whole value). */
    suspend fun writeSnapshot(segment: String, json: String)

    /** Reads a segment's compacted snapshot, or null when none exists. */
    suspend fun readSnapshot(segment: String): String?

    /** Reads the append log lines of a segment in order. */
    suspend fun readLines(segment: String): List<String>

    /** Clears both log and snapshot of a segment. */
    suspend fun clearSegment(segment: String)

    /** Truncates the append log once its lines are folded into the snapshot. */
    suspend fun truncateLog(segment: String)

    /**
     * Preserves a corrupt snapshot under `<segment>_corrupt` so malformed data is not silently
     * discarded or re-read as empty without trace.
     */
    suspend fun quarantineCorruptSnapshot(segment: String, raw: String) {
        writeSnapshot("${segment}_corrupt", raw)
    }
}

internal object BrainSegments {
    const val SIGNALS = "signals"
    const val EXPOSURES = "exposures"
    const val TASTE = "taste"
    const val CANDIDATES = "candidates"
    const val RESTORE_PENDING = "restore_pending"
    const val AFFECT = "affect"
    const val PROPENSITY = "propensity"

    val EXPORTABLE_SEGMENTS: Set<String> = setOf(SIGNALS, EXPOSURES, TASTE, AFFECT, PROPENSITY)

    fun scoped(baseSegment: String, profileScopeKey: String?): String {
        val clean = profileScopeKey?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_-]"), "_")
        return if (clean.isNullOrEmpty() || clean == "default") baseSegment else "${baseSegment}__$clean"
    }
}

internal const val HOME_BRAIN_BACKUP_FOLDER = "home-brain"

/**
 * Trust-boundary validation for `.backup` archive entries targeting [HOME_BRAIN_BACKUP_FOLDER].
 * Rejects path traversal, backslashes, empty names, and non-exportable transient segments.
 */
internal fun isExportableHomeBrainEntry(relativePath: String): Boolean {
    if (relativePath.isBlank() || relativePath.startsWith("/") || relativePath.contains('\\')) {
        return false
    }
    val segments = relativePath.split('/')
    if (segments.size != 2) return false
    if (segments.any { it.isBlank() || it == "." || it == ".." || it.contains("..") }) return false
    val segmentName = segments[0]
    val fileName = segments[1]
    val baseSegment = segmentName.substringBefore("__")
    val isTelemetry = baseSegment.startsWith("telemetry-")
    if (!isTelemetry && baseSegment !in BrainSegments.EXPORTABLE_SEGMENTS) return false
    return fileName == "$segmentName.log" || fileName == "$baseSegment.log" || fileName == "snapshot.json"
}

/**
 * Reconciles HomeBrain segments after importing a `.backup` archive and before process restart:
 * - When the archive carried `home-brain/` segments, retain them and clear stale `candidates`.
 * - Otherwise (legacy or DB-only `.backup`), wipe stale segments and stage a
 *   [BrainSegments.RESTORE_PENDING] marker so the next boot mines fresh [Signal]s from the
 *   restored Room database instead of reusing pre-restore brain state or stale DataStore blobs.
 */
suspend fun prepareHomeBrainAfterBackupRestore(
    writer: BrainSegmentWriter = createPlatformBrainSegmentWriter(),
    restoredHomeBrainFromArchive: Boolean,
) {
    if (restoredHomeBrainFromArchive) {
        writer.clearSegment(BrainSegments.CANDIDATES)
        writer.clearSegment(BrainSegments.RESTORE_PENDING)
    } else {
        writer.clearSegment(BrainSegments.SIGNALS)
        writer.clearSegment(BrainSegments.EXPOSURES)
        writer.clearSegment(BrainSegments.TASTE)
        writer.clearSegment(BrainSegments.AFFECT)
        writer.clearSegment(BrainSegments.CANDIDATES)
        writer.writeSnapshot(BrainSegments.RESTORE_PENDING, "room")
    }
}

/**
 * Platform constructor for the segmented writer: real directory-backed files on JVM/Android,
 * app-sandbox files on iOS, and localStorage-backed on wasmJs. Each target supplies its own
 * storage root; the interface semantics stay identical.
 */
expect fun createPlatformBrainSegmentWriter(): BrainSegmentWriter

/**
 * [SignalLogPort] over segmented storage: an append log of single [Signal]s plus a compacted
 * snapshot of the trimmed [PersistedSignalLogState]. An append writes exactly one new log line —
 * never a re-serialization of the full 2,000-entry log — and the snapshot recompacts only when
 * trimming actually evicts entries (at most once per [SNAPSHOT_EVERY] appends).
 */
class SegmentedSignalLogAdapter(
    private val writer: BrainSegmentWriter,
    private val onBootstrapRequired: suspend () -> List<Signal>,
    private val onRestoreBootstrapRequired: suspend () -> List<Signal> = onBootstrapRequired,
) : SignalLogPort {
    private val mutex = Mutex()
    private val tailFlow = MutableSharedFlow<SignalEnvelope>(extraBufferCapacity = 64)

    @Serializable
    internal data class PersistedSignalLogState(
        val nextCursor: Long = 1L,
        val entries: List<SignalEnvelope> = emptyList(),
        val bootstrapped: Boolean = false,
        val schemaVersion: Int = SignalEnvelope.SIGNAL_SCHEMA_VERSION,
    )

    private var loaded: PersistedSignalLogState? = null
    private var appendsSinceSnapshot = 0

    override suspend fun append(signal: Signal): Long = mutex.withLock {
        val current = ensureLoadedLocked()
        val cursor = current.nextCursor
        val envelope = SignalEnvelope(cursor = cursor, signal = signal)
        writer.appendLine(BrainSegments.SIGNALS, homeBrainJson.encodeToString(envelope))
        val trimmed = trimRetainingPinned(current.entries + envelope, MAX_LOG_ENTRIES)
        val updated = current.copy(nextCursor = cursor + 1L, entries = trimmed)
        appendsSinceSnapshot++
        // Recompact at most once per SNAPSHOT_EVERY appends (or when trimming evicted entries),
        // never on every append — that is the whole point of the segmented log.
        if (appendsSinceSnapshot >= SNAPSHOT_EVERY || trimmed.size < (current.entries.size + 1)) {
            writer.writeSnapshot(BrainSegments.SIGNALS, homeBrainJson.encodeToString(updated))
            writer.truncateLog(BrainSegments.SIGNALS)
            appendsSinceSnapshot = 0
        }
        loaded = updated
        tailFlow.tryEmit(envelope)
        cursor
    }

    override suspend fun readAfter(cursor: Long, limit: Int): List<SignalEnvelope> = mutex.withLock {
        val current = ensureLoadedLocked()
        current.entries
            .asSequence()
            .filter { it.cursor > cursor }
            .take(limit)
            .toList()
    }

    override suspend fun latestCursor(): Long = mutex.withLock {
        val current = ensureLoadedLocked()
        (current.nextCursor - 1L).coerceAtLeast(0L)
    }

    override fun tail(): Flow<SignalEnvelope> = tailFlow.asSharedFlow()

    override suspend fun clear() {
        mutex.withLock {
            loaded = PersistedSignalLogState()
            writer.clearSegment(BrainSegments.SIGNALS)
        }
    }

    private suspend fun ensureLoadedLocked(): PersistedSignalLogState {
        loaded?.let { return it }

        val pendingRestore = writer.readSnapshot(BrainSegments.RESTORE_PENDING)
        if (pendingRestore != null) {
            val seedsResult = runCatching { onRestoreBootstrapRequired() }
                .onFailure { if (it is CancellationException) throw it }
            if (seedsResult.isFailure) {
                // Keep RESTORE_PENDING and loaded = null so the next call retries restore mining.
                return PersistedSignalLogState()
            }
            val state = buildBootstrappedState(seedsResult.getOrThrow())
            writer.writeSnapshot(BrainSegments.SIGNALS, homeBrainJson.encodeToString(state))
            writer.truncateLog(BrainSegments.SIGNALS)
            writer.clearSegment(BrainSegments.EXPOSURES)
            writer.clearSegment(BrainSegments.TASTE)
            writer.clearSegment(BrainSegments.CANDIDATES)
            writer.clearSegment(BrainSegments.RESTORE_PENDING)
            loaded = state
            return state
        }

        val snapshotRaw = writer.readSnapshot(BrainSegments.SIGNALS)
        val snapshot = if (!snapshotRaw.isNullOrBlank()) {
            runCatching { homeBrainJson.decodeFromString<PersistedSignalLogState>(snapshotRaw) }
                .onFailure {
                    if (it is CancellationException) throw it
                    runCatching { writer.quarantineCorruptSnapshot(BrainSegments.SIGNALS, snapshotRaw) }
                        .onFailure { qErr -> if (qErr is CancellationException) throw qErr }
                }
                .getOrNull()
        } else {
            null
        }

        val logEnvelopes = writer.readLines(BrainSegments.SIGNALS).mapNotNull { line ->
            runCatching { homeBrainJson.decodeFromString<SignalEnvelope>(line) }.getOrNull()
        }

        val base = snapshot ?: PersistedSignalLogState()
        val merged = LinkedHashMap<Long, SignalEnvelope>(base.entries.size + logEnvelopes.size)
        for (env in base.entries) merged[env.cursor] = env
        for (env in logEnvelopes) merged[env.cursor] = env
        val entries = merged.values.sortedBy { it.cursor }

        if (base.bootstrapped || entries.isNotEmpty()) {
            val state = PersistedSignalLogState(
                nextCursor = (entries.lastOrNull()?.cursor ?: (base.nextCursor - 1L)) + 1L,
                entries = entries,
                bootstrapped = true,
            )
            loaded = state
            return state
        }

        // Day-1 bootstrap: convert existing history into seed signals once.
        val seedsResult = runCatching { onBootstrapRequired() }
            .onFailure { if (it is CancellationException) throw it }
        if (seedsResult.isFailure) {
            // Leave loaded = null and do not persist bootstrapped = true so the next call retries.
            return PersistedSignalLogState()
        }
        val state = buildBootstrappedState(seedsResult.getOrThrow())
        writer.writeSnapshot(BrainSegments.SIGNALS, homeBrainJson.encodeToString(state))
        writer.truncateLog(BrainSegments.SIGNALS)
        loaded = state
        return state
    }

    private fun buildBootstrappedState(seeds: List<Signal>): PersistedSignalLogState {
        var cursor = 1L
        val seeded = ArrayList<SignalEnvelope>(seeds.size)
        for (sig in seeds.sortedBy { it.atEpochMs }) {
            seeded.add(SignalEnvelope(cursor = cursor++, signal = sig))
        }
        return PersistedSignalLogState(
            nextCursor = cursor,
            entries = trimRetainingPinned(seeded, MAX_LOG_ENTRIES),
            bootstrapped = true,
        )
    }

    /**
     * Retains the latest [Signal.Anchor] and latest active [Signal.Vetoed] per subject when trimming
     * the rolling log so calibration selections and blocked items are never evicted by tail history,
     * while a subsequent [Signal.Unvetoed] unpins the superseded veto.
     */
    private fun trimRetainingPinned(
        entries: List<SignalEnvelope>,
        maxEntries: Int,
    ): List<SignalEnvelope> {
        if (entries.size <= maxEntries) return entries

        val latestAnchorCursor = entries.lastOrNull { it.signal is Signal.Anchor }?.cursor
        val latestVetoBySubject = HashMap<SubjectRef, Pair<Long, Boolean>>()
        for (env in entries) {
            when (val sig = env.signal) {
                is Signal.Vetoed -> latestVetoBySubject[sig.subject] = env.cursor to true
                is Signal.Unvetoed -> latestVetoBySubject[sig.subject] = env.cursor to false
                else -> Unit
            }
        }

        val pinned = ArrayList<SignalEnvelope>()
        val unpinned = ArrayList<SignalEnvelope>()
        for (env in entries) {
            val isPinnedAnchor = env.signal is Signal.Anchor && env.cursor == latestAnchorCursor
            val sig = env.signal
            val isPinnedVeto = sig is Signal.Vetoed && latestVetoBySubject[sig.subject] == (env.cursor to true)
            if (isPinnedAnchor || isPinnedVeto) {
                pinned.add(env)
            } else {
                unpinned.add(env)
            }
        }

        if (pinned.size >= maxEntries) {
            return pinned.takeLast(maxEntries)
        }
        val remainingBudget = maxEntries - pinned.size
        val kept = pinned + unpinned.takeLast(remainingBudget)
        return kept.sortedBy { it.cursor }
    }

    internal companion object {
        const val MAX_LOG_ENTRIES = 2_000
        const val SNAPSHOT_EVERY = 200
    }
}

/**
 * [ExposureStorePort] with in-memory write-behind buffering: [append] only touches memory and
 * never blocks; the buffered records flush to the segment log as one batch after
 * [flushDelayMs] of quiet (scheduled on [flushScope]), when the buffer reaches
 * [MAX_BUFFER_BEFORE_FLUSH], or immediately when [flush] is called from a lifecycle stop.
 * [readRecent] folds the buffer with the persisted records so fresh impressions are visible to
 * the very next refresh.
 */
class BufferedExposureStoreAdapter(
    private val writer: BrainSegmentWriter,
    private val flushScope: CoroutineScope,
    private val flushDelayMs: Long = FLUSH_DEBOUNCE_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) : ExposureStorePort {
    private val mutex = Mutex()
    private val buffer = ArrayList<ExposureRecord>()
    private var persisted: List<ExposureRecord>? = null
    private var pendingFlushJob: Job? = null

    override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> = mutex.withLock {
        ensureLoadedLocked().filter { it.atEpochMs >= sinceEpochMs } + buffer.filter { it.atEpochMs >= sinceEpochMs }
    }

    override suspend fun append(record: ExposureRecord) {
        val hitCap = mutex.withLock {
            buffer.add(record)
            if (buffer.size >= MAX_BUFFER_BEFORE_FLUSH) {
                pendingFlushJob?.cancel()
                pendingFlushJob = null
                true
            } else {
                // True quiet-window debounce: replace any active timer so bursts coalesce into one write.
                pendingFlushJob?.cancel()
                pendingFlushJob = flushScope.launch {
                    delayFn(flushDelayMs)
                    flush()
                }
                false
            }
        }
        if (hitCap) {
            flush()
        }
    }

    /** Flushes the buffer now — call from a lifecycle stop or before process teardown. */
    override suspend fun flush() {
        val callerJob = currentCoroutineContext()[Job]
        mutex.withLock {
            pendingFlushJob?.let { job ->
                if (job !== callerJob) job.cancel()
            }
            pendingFlushJob = null
            flushLocked()
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            pendingFlushJob?.cancel()
            pendingFlushJob = null
            buffer.clear()
            persisted = null
            writer.clearSegment(BrainSegments.EXPOSURES)
        }
    }

    private suspend fun flushLocked() {
        if (buffer.isEmpty()) return
        val batch = buffer.toList()
        val base = ensureLoadedLocked()
        val combined = (base + batch).takeLast(MAX_EXPOSURES)
        writer.writeSnapshot(BrainSegments.EXPOSURES, homeBrainJson.encodeToString(combined))
        writer.truncateLog(BrainSegments.EXPOSURES)
        persisted = combined
        buffer.clear()
    }

    override suspend fun pruneBefore(cutoffEpochMs: Long) {
        mutex.withLock {
            val base = ensureLoadedLocked()
            val prunedBase = base.filter { it.atEpochMs >= cutoffEpochMs }
            val prunedBuffer = buffer.filter { it.atEpochMs >= cutoffEpochMs }
            if (prunedBase.size != base.size || prunedBuffer.size != buffer.size) {
                writer.writeSnapshot(BrainSegments.EXPOSURES, homeBrainJson.encodeToString(prunedBase))
                writer.truncateLog(BrainSegments.EXPOSURES)
                persisted = prunedBase
                buffer.clear()
                buffer.addAll(prunedBuffer)
            }
        }
    }

    override suspend fun clearDismissed(
        trackKey: TrackKey?,
        artistIds: List<ArtistId>,
    ) {
        if (trackKey == null && artistIds.isEmpty()) return
        mutex.withLock {
            val base = ensureLoadedLocked()
            val filteredBase = base.filterNot { it.matchesDismissal(trackKey, artistIds) }
            val filteredBuffer = buffer.filterNot { it.matchesDismissal(trackKey, artistIds) }
            if (filteredBase.size != base.size || filteredBuffer.size != buffer.size) {
                writer.writeSnapshot(BrainSegments.EXPOSURES, homeBrainJson.encodeToString(filteredBase))
                writer.truncateLog(BrainSegments.EXPOSURES)
                persisted = filteredBase
                buffer.clear()
                buffer.addAll(filteredBuffer)
            }
        }
    }

    private suspend fun ensureLoadedLocked(): List<ExposureRecord> {
        persisted?.let { return it }
        val snapshotRaw = writer.readSnapshot(BrainSegments.EXPOSURES)
        val snapshot = if (!snapshotRaw.isNullOrBlank()) {
            runCatching {
                homeBrainJson.decodeFromString<List<ExposureRecord>>(snapshotRaw)
            }.onFailure {
                if (it is CancellationException) throw it
                runCatching { writer.quarantineCorruptSnapshot(BrainSegments.EXPOSURES, snapshotRaw) }
                    .onFailure { qErr -> if (qErr is CancellationException) throw qErr }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val logRecords = writer.readLines(BrainSegments.EXPOSURES).mapNotNull { line ->
            runCatching { homeBrainJson.decodeFromString<ExposureRecord>(line) }.getOrNull()
        }
        val merged = (snapshot + logRecords)
            .distinctBy { it.atEpochMs to it.trackKey to it.shelfId to it.slotIndex to it.kind }
            .sortedBy { it.atEpochMs }
            .takeLast(MAX_EXPOSURES)
        persisted = merged
        return merged
    }

    internal companion object {
        const val MAX_EXPOSURES = 1_500
        const val MAX_BUFFER_BEFORE_FLUSH = 64
        const val FLUSH_DEBOUNCE_MS = 2_000L
    }
}

/** [TasteStorePort] over segmented storage — whole-model snapshot per write (model is one unit). */
class SegmentedTasteStoreAdapter(
    private val writer: BrainSegmentWriter,
) : TasteStorePort {
    private val mutex = Mutex()

    override suspend fun read(): StoredTasteModel? = mutex.withLock {
        val raw = writer.readSnapshot(BrainSegments.TASTE)
        if (raw.isNullOrBlank()) null else runCatching { homeBrainJson.decodeFromString<StoredTasteModel>(raw) }.getOrNull()
    }

    override suspend fun write(stored: StoredTasteModel) {
        mutex.withLock {
            writer.writeSnapshot(BrainSegments.TASTE, homeBrainJson.encodeToString(stored))
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            writer.clearSegment(BrainSegments.TASTE)
        }
    }
}

/** [CandidateCachePort] over segmented storage — whole-pool snapshot per write. */
class SegmentedCandidateCacheAdapter(
    private val writer: BrainSegmentWriter,
) : CandidateCachePort {
    private val mutex = Mutex()

    override suspend fun read(maxAgeMs: Long, nowEpochMs: Long): CachedCandidatePool? = mutex.withLock {
        val raw = writer.readSnapshot(BrainSegments.CANDIDATES)
        if (raw.isNullOrBlank()) return@withLock null
        val decoded = runCatching { homeBrainJson.decodeFromString<CachedCandidatePool>(raw) }.getOrNull()
            ?: return@withLock null
        if (nowEpochMs - decoded.cachedAtEpochMs <= maxAgeMs) decoded else null
    }

    override suspend fun write(pool: CachedCandidatePool) {
        mutex.withLock {
            writer.writeSnapshot(BrainSegments.CANDIDATES, homeBrainJson.encodeToString(pool))
        }
    }
}

/**
 * Key-value storage abstraction used by targets without a POSIX filesystem (e.g. `wasmJs`
 * `localStorage`).
 */
interface BrainKeyValueStorage {
    fun getItem(key: String): String?
    fun setItem(key: String, value: String)
    fun removeItem(key: String)
}

/**
 * [BrainSegmentWriter] backed by a [BrainKeyValueStorage] with an in-memory fallback cache.
 * Write failures are recorded in the in-memory fallback so the current session stays consistent,
 * surfaced via [onPersistFailure], and rethrown so callers do not silently assume durability.
 */
open class KeyValueBrainSegmentWriter(
    private val storage: BrainKeyValueStorage,
    private val onPersistFailure: (String, Throwable) -> Unit = { _, _ -> },
) : BrainSegmentWriter {
    private val mutex = Mutex()
    private val fallbackCache = HashMap<String, String>()

    var isStorageDegraded: Boolean = false
        private set

    private fun logKey(segment: String) = "hb_${segment}_log"
    private fun snapKey(segment: String) = "hb_${segment}_snap"

    private fun readStorage(key: String): String? {
        val persisted = try {
            storage.getItem(key)
        } catch (t: Throwable) {
            isStorageDegraded = true
            onPersistFailure("Failed reading HomeBrain key '$key'; using in-memory fallback", t)
            null
        }
        return persisted ?: fallbackCache[key]
    }

    private fun writeStorage(key: String, value: String) {
        fallbackCache[key] = value
        try {
            storage.setItem(key, value)
            isStorageDegraded = false
        } catch (t: Throwable) {
            isStorageDegraded = true
            onPersistFailure("Failed persisting HomeBrain key '$key'; keeping in-memory fallback only", t)
            throw t
        }
    }

    private fun removeStorage(key: String) {
        fallbackCache.remove(key)
        try {
            storage.removeItem(key)
        } catch (t: Throwable) {
            isStorageDegraded = true
            onPersistFailure("Failed removing HomeBrain key '$key'", t)
            throw t
        }
    }

    override suspend fun appendLine(segment: String, line: String): Long = mutex.withLock {
        val existing = readStorage(logKey(segment)).orEmpty()
        val updated = existing + line + "\n"
        writeStorage(logKey(segment), updated)
        updated.count { it == '\n' }.toLong()
    }

    override suspend fun writeSnapshot(segment: String, json: String) = mutex.withLock {
        writeStorage(snapKey(segment), json)
    }

    override suspend fun readSnapshot(segment: String): String? = mutex.withLock {
        readStorage(snapKey(segment))
    }

    override suspend fun readLines(segment: String): List<String> = mutex.withLock {
        readStorage(logKey(segment)).orEmpty().split('\n').filter { it.isNotBlank() }
    }

    override suspend fun clearSegment(segment: String) = mutex.withLock {
        removeStorage(logKey(segment))
        removeStorage(snapKey(segment))
    }

    override suspend fun truncateLog(segment: String) = mutex.withLock {
        removeStorage(logKey(segment))
    }
}

/**
 * Bounded 90-day / 15,000-record [PropensityLedgerPort] WAL backed by [BrainSegmentWriter].
 * Deduplicates by `token.decisionId` and compacts periodically to keep disk/RAM bounded.
 */
class SegmentedPropensityLedgerAdapter(
    private val writer: BrainSegmentWriter,
) : PropensityLedgerPort {
    private val mutex = Mutex()
    private var cached: MutableList<PropensityRecord>? = null
    private val seenIds = HashSet<String>()
    private var nextSeq = 1L
    private var appendsSinceCompact = 0

    override suspend fun record(entry: PropensityRecord) = mutex.withLock {
        val records = loadLocked()
        val id = entry.token.decisionId
        if (id.isNotEmpty() && id in seenIds) {
            return@withLock
        }
        val stamped = if (entry.seq > 0L) entry else entry.copy(seq = nextSeq++)
        writer.appendLine(BrainSegments.PROPENSITY, homeBrainJson.encodeToString(stamped))
        if (id.isNotEmpty()) {
            seenIds.add(id)
        }
        records.add(stamped)
        val cutoff = stamped.recordedEpochMs - NINETY_DAYS_MS
        if (records.size > MAX_RECORDS) {
            records.removeAll { it.recordedEpochMs < cutoff }
            while (records.size > MAX_RECORDS) {
                val removed = records.removeAt(0)
                if (removed.token.decisionId.isNotEmpty()) seenIds.remove(removed.token.decisionId)
            }
        }
        appendsSinceCompact++
        if (appendsSinceCompact >= COMPACT_INTERVAL) {
            compactLocked(records)
        }
    }

    override suspend fun window(query: PropensityLedgerQuery): List<PropensityRecord> = mutex.withLock {
        val records = loadLocked()
        return@withLock records
            .asSequence()
            .filter { it.recordedEpochMs >= query.sinceEpochMs }
            .sortedBy { it.recordedEpochMs }
            .toList()
            .takeLast(query.limit.coerceAtLeast(0))
    }

    override suspend fun pruneBefore(cutoffEpochMs: Long) = mutex.withLock {
        val records = loadLocked()
        if (records.removeAll { it.recordedEpochMs < cutoffEpochMs }) {
            compactLocked(records)
        }
    }

    override suspend fun clear() = mutex.withLock {
        cached = mutableListOf()
        seenIds.clear()
        appendsSinceCompact = 0
        writer.clearSegment(BrainSegments.PROPENSITY)
    }

    private suspend fun loadLocked(): MutableList<PropensityRecord> {
        cached?.let { return it }
        val snap = writer.readSnapshot(BrainSegments.PROPENSITY)?.let { raw ->
            runCatching { homeBrainJson.decodeFromString<List<PropensityRecord>>(raw) }.getOrNull()
        }.orEmpty()
        val lines = writer.readLines(BrainSegments.PROPENSITY).mapNotNull { line ->
            runCatching { homeBrainJson.decodeFromString<PropensityRecord>(line) }.getOrNull()
        }
        val merged = (snap + lines)
            .distinctBy {
                it.token.decisionId.ifEmpty {
                    "${it.recordedEpochMs}_${it.token.shelfId}_${it.token.rankPosition}_${it.seq}"
                }
            }
            .sortedWith(compareBy<PropensityRecord> { it.recordedEpochMs }.thenBy { it.seq })
            .takeLast(MAX_RECORDS)
            .toMutableList()
        seenIds.clear()
        var maxSeq = 0L
        for (rec in merged) {
            if (rec.token.decisionId.isNotEmpty()) seenIds.add(rec.token.decisionId)
            if (rec.seq > maxSeq) maxSeq = rec.seq
        }
        nextSeq = maxSeq + 1L
        cached = merged
        return merged
    }

    private suspend fun compactLocked(records: List<PropensityRecord>) {
        writer.writeSnapshot(BrainSegments.PROPENSITY, homeBrainJson.encodeToString(records))
        writer.truncateLog(BrainSegments.PROPENSITY)
        appendsSinceCompact = 0
    }

    internal companion object {
        const val MAX_RECORDS = 15_000
        const val COMPACT_INTERVAL = 200
        const val NINETY_DAYS_MS = 90L * 86_400_000L
    }
}
