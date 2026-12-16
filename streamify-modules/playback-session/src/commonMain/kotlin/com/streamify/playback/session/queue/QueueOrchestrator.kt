package com.streamify.playback.session.queue

import com.streamify.playback.contract.EpochId
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Repeat behaviour of a logical queue, mirroring the three Media3 modes the handler exposes.
 */
enum class RepeatMode {
    OFF,
    ONE,
    ALL,
}

/**
 * One logical queue entry, identified solely by `mediaId`. The orchestrator never knows about
 * stream providers, codecs or player slots — mapping a logical track to physical audio is
 * Phase 1A/1B's `SlotTargetSpec` world, not this one.
 */
data class QueueEntry(
    val mediaId: String,
) {
    init {
        require(mediaId.isNotBlank()) { "QueueEntry.mediaId must not be blank" }
    }
}

/**
 * The logical queue a session is playing: order, shuffle order, repeat mode, current position.
 *
 * Pure state: no ExoPlayer, no repositories, no Android. `MediaServiceHandlerImpl` keeps owning
 * the physical player and asks the orchestrator for the *logical* answers — shuffle/repeat
 * navigation, view↔logical index translation, continuation math — which today live inline in
 * the handler and are untestable there (RFC-009 Phase 1C). The orchestrator never touches
 * `CrossfadeExoPlayerAdapter` or `StreamRepositoryImpl`.
 *
 * Shuffle is a stable permutation of logical indices, exactly like the shuffled timeline the
 * player maintains: [logicalIndexOfShuffled] / [shuffledIndexOfLogical] translate between the
 * shuffled view (what the queue UI shows) and the underlying list, so "tap row N" and "remove
 * slot N" land on the intended logical track — the same translation `playMediaItemInMediaSource`
 * and `moveQueueItem` perform today via `getUnshuffledIndex` / `moveShuffledItem`, now in one
 * testable place.
 */
class QueueOrchestrator(
    /** Injectable so tests get reproducible shuffles; production keeps the default. */
    private val random: Random = Random.Default,
) {
    /** Snapshot of the logical queue state, published after every mutation. */
    data class State(
        val tracks: List<QueueEntry> = emptyList(),
        val shuffleEnabled: Boolean = false,
        val repeatMode: RepeatMode = RepeatMode.OFF,
        /** Shuffled view of [tracks] indices; only meaningful with [shuffleEnabled]. */
        val shuffleOrder: List<Int> = emptyList(),
        /** Logical index of the playing track, or -1 before the first play. */
        val currentIndex: Int = -1,
        /** Bumped on every state change, so observers can fence stale reads. */
        val epoch: EpochId = EpochId.INITIAL,
    )

    private val _state = MutableStateFlow(State())

    val state: StateFlow<State> = _state.asStateFlow()

    private fun mutate(block: (State) -> State) {
        _state.update { st ->
            val next = block(st)
            if (next == st) st else next.copy(epoch = st.epoch.next())
        }
    }

    /** Replaces the whole queue (a new queue is loaded). */
    fun setQueue(
        tracks: List<QueueEntry>,
        startIndex: Int = 0,
    ) {
        require(tracks.isNotEmpty()) { "setQueue requires a non-empty track list" }
        require(startIndex in tracks.indices) { "startIndex $startIndex out of bounds for ${tracks.size} tracks" }
        mutate { st ->
            st.copy(
                tracks = tracks,
                // Built only when shuffle is already on, so a queue loaded mid-shuffle carries a
                // fresh permutation (Media3 re-shuffles on load too); with shuffle off the order
                // stays empty, matching setShuffle(false).
                shuffleOrder =
                    if (st.shuffleEnabled) {
                        buildShuffleOrder(tracks.size, anchor = startIndex)
                    } else {
                        emptyList()
                    },
                currentIndex = startIndex,
            )
        }
    }

    /** Appends tracks (radio / HomeBrain continuation batches land here). */
    fun onTracksAdded(entries: List<QueueEntry>) {
        if (entries.isEmpty()) return
        mutate { st ->
            val tracks = st.tracks + entries
            // Only a live permutation is extended; with shuffle off the order stays empty so it
            // can never be mistaken for one.
            val order =
                if (st.shuffleEnabled && st.shuffleOrder.size == st.tracks.size) {
                    st.shuffleOrder + (st.tracks.size until tracks.size)
                } else {
                    st.shuffleOrder
                }
            st.copy(tracks = tracks, shuffleOrder = order)
        }
    }

    /**
     * Re-builds the shuffle order from the shuffled id sequence the player timeline reported
     * (`onTimelineChanged` / `onShuffleModeEnabledChanged` carry one). Ids repeat in radios, so
     * the match is positional per id, not a set lookup. A no-op when the ids are not exactly the
     * queue's ids — the queue changed while the event was in flight, and writing a partial
     * order would misalign every row after the first gap.
     */
    fun onTimelineShuffled(shuffledIds: List<String>) {
        mutate { st ->
            if (shuffledIds.size != st.tracks.size) return@mutate st
            val remainingById = HashMap<String, MutableList<Int>>()
            st.tracks.forEachIndexed { i, t ->
                remainingById.getOrPut(t.mediaId) { mutableListOf() }.add(i)
            }
            val order = IntArray(shuffledIds.size)
            for (pos in shuffledIds.indices) {
                val candidates = remainingById[shuffledIds[pos]]
                val logical =
                    if (candidates.isNullOrEmpty()) null else candidates.removeAt(0)
                if (logical == null) return@mutate st
                order[pos] = logical
            }
            st.copy(shuffleEnabled = true, shuffleOrder = order.toList())
        }
    }

    /**
     * Turns shuffle on/off. When enabling with [anchorIndex], that logical track stays first in
     * the shuffled view, matching the "current track keeps playing" contract Media3 honours.
     */
    fun setShuffle(
        enabled: Boolean,
        anchorIndex: Int = -1,
    ) {
        mutate { st ->
            if (enabled) {
                st.copy(shuffleEnabled = true, shuffleOrder = buildShuffleOrder(st.tracks.size, anchor = anchorIndex))
            } else {
                st.copy(shuffleEnabled = false, shuffleOrder = emptyList())
            }
        }
    }

    fun setRepeatMode(mode: RepeatMode) = mutate { it.copy(repeatMode = mode) }

    /**
     * The next logical target under the current repeat mode and shuffle order, or `null` when the
     * queue would end. Repeat ONE stays on the current track; OFF and ALL advance, but only ALL
     * wraps at the end.
     */
    fun nextIndex(current: Int = _state.value.currentIndex): Int? = nextIndexIn(_state.value, current)

    private fun nextIndexIn(
        st: State,
        current: Int,
    ): Int? {
        if (st.tracks.isEmpty()) return null
        // Nothing current yet (-1): the next target is the first track, not the
        // track after a clamped-to-0 phantom current.
        if (current < 0) return 0
        val clamped = current.coerceIn(0, st.tracks.size - 1)
        return when (st.repeatMode) {
            RepeatMode.ONE ->
                clamped
            else ->
                if (shuffledViewActive(st)) {
                    val pos = st.shuffleOrder.indexOf(clamped)
                    when {
                        pos == -1 -> clamped
                        pos + 1 < st.shuffleOrder.size -> st.shuffleOrder[pos + 1]
                        st.repeatMode == RepeatMode.ALL -> st.shuffleOrder.first()
                        else -> null
                    }
                } else {
                    when {
                        clamped + 1 < st.tracks.size -> clamped + 1
                        st.repeatMode == RepeatMode.ALL -> 0
                        else -> null
                    }
                }
        }
    }

    /**
     * The previous logical target. At the head of the queue (or start of the shuffled view) with
     * Repeat OFF it returns the current index — Media3 restarts the track there, which is
     * exactly the `hasPreviousMediaItem || currentOrderIndex() == 0` availability the handler
     * computes for the UI button.
     */
    fun previousIndex(current: Int = _state.value.currentIndex): Int? {
        val st = _state.value
        if (st.tracks.isEmpty()) return null
        val clamped = current.coerceIn(0, st.tracks.size - 1)
        return when (st.repeatMode) {
            RepeatMode.ONE ->
                clamped
            else ->
                if (shuffledViewActive(st)) {
                    val pos = st.shuffleOrder.indexOf(clamped)
                    when {
                        pos == -1 -> clamped
                        pos - 1 >= 0 -> st.shuffleOrder[pos - 1]
                        st.repeatMode == RepeatMode.ALL -> st.shuffleOrder.last()
                        else -> clamped
                    }
                } else {
                    when {
                        clamped - 1 >= 0 -> clamped - 1
                        st.repeatMode == RepeatMode.ALL -> st.tracks.size - 1
                        else -> clamped
                    }
                }
        }
    }

    /** Current + next logical track targets, for the slot driver / prefetcher. */
    data class Selection(
        val current: QueueEntry?,
        val next: QueueEntry?,
    )

    fun currentAndNext(): Selection {
        // One snapshot for both halves: re-reading state for the next-index half
        // could pair a stale current with a freshly mutated next.
        val st = _state.value
        val current = st.tracks.getOrNull(st.currentIndex)
        val next = nextIndexIn(st, st.currentIndex)?.let { st.tracks.getOrNull(it) }
        return Selection(current, next)
    }

    /** Seeks the logical index. Accepts the shuffled-view index when shuffle is on. */
    fun skipTo(viewIndex: Int) {
        mutate { st ->
            if (st.tracks.isEmpty() || viewIndex !in st.tracks.indices) return@mutate st
            val logical = if (shuffledViewActive(st)) st.shuffleOrder[viewIndex] else viewIndex
            st.copy(currentIndex = logical)
        }
    }

    /**
     * Moves [from] → [to] in the view the queue shows (shuffled view under shuffle).
     * Returns false — and changes nothing — when either index is out of bounds.
     */
    fun moveInView(
        from: Int,
        to: Int,
    ): Boolean {
        val st = _state.value
        if (from == to || from !in st.tracks.indices || to !in st.tracks.indices) return false
        // Revalidated inside the atomic mutate: the snapshot check above can race
        // a concurrent mutation, and an unchecked removeAt would throw out of
        // the update instead of reporting false. `moved` resets per attempt so a
        // CAS retry re-derives it from the state it actually applies to.
        var moved = false
        mutate { s ->
            moved = false
            if (!shuffledViewActive(s)) {
                if (from !in s.tracks.indices || to !in s.tracks.indices) return@mutate s
                val list = s.tracks.toMutableList()
                list.add(to, list.removeAt(from))
                moved = true
                s.copy(tracks = list, currentIndex = reindexAfterMove(s.currentIndex, from, to))
            } else {
                if (from !in s.shuffleOrder.indices || to !in s.shuffleOrder.indices) return@mutate s
                val view = s.shuffleOrder.toMutableList()
                val logicalFrom = view.removeAt(from)
                view.add(to, logicalFrom)
                moved = true
                s.copy(shuffleOrder = view)
            }
        }
        return moved
    }

    private fun reindexAfterMove(current: Int, from: Int, to: Int): Int =
        when {
            current == from -> to
            from < current && to >= current -> current - 1
            from > current && to <= current -> current + 1
            else -> current
        }

    /**
     * Removes the entry at shuffled-view [viewIndex] (logical index with shuffle off).
     * Returns the removed entry, or null when out of bounds / empty.
     */
    fun removeAtView(viewIndex: Int): QueueEntry? {
        var removed: QueueEntry? = null
        mutate { st ->
            // Reset per attempt: StateFlow.update may re-execute this lambda on a
            // newer state, and a stale capture would return an entry never removed.
            removed = null
            if (st.tracks.isEmpty()) return@mutate st
            if (shuffledViewActive(st)) {
                if (viewIndex !in st.shuffleOrder.indices) return@mutate st
                val logical = st.shuffleOrder[viewIndex]
                removed = st.tracks[logical]
                val tracks = st.tracks.filterIndexed { i, _ -> i != logical }
                val order = st.shuffleOrder.filter { it != logical }.map { if (it > logical) it - 1 else it }
                val newIdx =
                    when {
                        logical < st.currentIndex -> st.currentIndex - 1
                        logical == st.currentIndex -> st.currentIndex.coerceAtMost(tracks.size - 1)
                        else -> st.currentIndex
                    }
                st.copy(tracks = tracks, shuffleOrder = order, currentIndex = newIdx)
            } else {
                if (viewIndex !in st.tracks.indices) return@mutate st
                removed = st.tracks[viewIndex]
                val tracks = st.tracks.filterIndexed { i, _ -> i != viewIndex }
                val newIdx =
                    when {
                        viewIndex < st.currentIndex -> st.currentIndex - 1
                        viewIndex == st.currentIndex -> st.currentIndex.coerceAtMost(tracks.size - 1)
                        else -> st.currentIndex
                    }
                st.copy(tracks = tracks, shuffleOrder = emptyList(), currentIndex = newIdx)
            }
        }
        return removed
    }

    /**
     * Whether the HomeBrain autoplay/radio continuation should fetch another batch: true when
     * at most [threshold] logical entries remain after the current one. The handler keeps
     * deciding the "endless queue enabled / state initialized" half from its settings exactly
     * as today; this answers the index math half, testable without DataStore. The default
     * threshold mirrors the shipped handler gate (`list.size - currentMediaItemIndex <= 3`).
     */
    fun shouldTriggerContinuation(
        queueSize: Int,
        currentIndex: Int,
        threshold: Int = 2,
    ): Boolean {
        if (queueSize <= 0 || currentIndex < 0 || currentIndex >= queueSize) return false
        val remaining = queueSize - currentIndex - 1
        return remaining <= threshold
    }

    /** Shuffled view index of a logical index (identity when shuffle is off). */
    fun shuffledIndexOfLogical(logical: Int): Int {
        val st = _state.value
        if (!shuffledViewActive(st)) return logical
        return st.shuffleOrder.indexOf(logical)
    }

    /** Logical index for a shuffled-view slot (identity when shuffle is off). */
    fun logicalIndexOfShuffled(viewIndex: Int): Int {
        val st = _state.value
        if (!shuffledViewActive(st)) return viewIndex
        return st.shuffleOrder.getOrNull(viewIndex) ?: viewIndex
    }

    private fun buildShuffleOrder(size: Int, anchor: Int): List<Int> {
        if (size <= 0) return emptyList()
        if (size == 1) return listOf(0)
        // Media3 keeps the current track in place when shuffle engages: the anchor leads the
        // shuffled view and the rest is any permutation of the remaining logical indices.
        val head = if (anchor in 0 until size) anchor else 0
        val rest = (0 until size).filter { it != head }
        return listOf(head) + rest.shuffled(random)
    }

    /** Shuffle is only addressable when the order is a complete permutation of the tracks. */
    private fun shuffledViewActive(st: State): Boolean =
        st.shuffleEnabled && st.tracks.size > 1 && st.shuffleOrder.size == st.tracks.size
}
