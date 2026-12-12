package com.streamify.testing

import com.streamify.sdui.SduiPlaybackStatePort
import com.streamify.sdui.contract.SduiNowPlayingSummary
import com.streamify.wrapped.audio.MainPlaybackBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight test double at the composeApp ↔ playback boundary (#615):
 * implements the two commonMain ports UI/ViewModel/sync suites need —
 * [MainPlaybackBridge] (pause/resume/isPlaying for the Wrapped soundtrack
 * coordinator) and [SduiPlaybackStatePort] (the SDUI active-track
 * summary) — with call recording, so suites never depend on a live
 * Media3/libmpv player.
 *
 * Determinism: no platform player, no audio session, no wall-clock — state
 * moves only through the recorded operations below.
 */
class FakePlaybackPort(
    initialPlaying: Boolean = false,
) : MainPlaybackBridge,
    SduiPlaybackStatePort {
    private val _playing = MutableStateFlow(initialPlaying)
    private val _summary = MutableStateFlow(SduiNowPlayingSummary())

    /** Recorded pause/resume call counts — assert after driving the SUT. */
    var pauseCalls: Int = 0
        private set
    var resumeCalls: Int = 0
        private set

    /** Last pause/resume order, for suites asserting on interleaving. */
    val callLog = mutableListOf<String>()

    // ── MainPlaybackBridge ────────────────────────────────────────────────────

    override fun isPlaying(): Boolean = _playing.value

    override suspend fun pause() {
        pauseCalls++
        callLog += "pause"
        _playing.value = false
    }

    override suspend fun resume() {
        resumeCalls++
        callLog += "resume"
        _playing.value = true
    }

    // ── SduiPlaybackStatePort ─────────────────────────────────────────────────

    override val summary: StateFlow<SduiNowPlayingSummary> = _summary.asStateFlow()

    /** Drives the SDUI summary like `DefaultSduiPlaybackStatePort.update` does. */
    fun updateSummary(
        activeMediaId: String?,
        activeCollectionId: String? = null,
        isPlaying: Boolean = _playing.value,
    ) {
        _summary.value =
            SduiNowPlayingSummary(
                activeMediaId = activeMediaId,
                activeCollectionId = activeCollectionId,
                isPlaying = isPlaying,
            )
    }

    /** Flips the playing flag without recording a pause/resume call. */
    fun setPlayingForTest(playing: Boolean) {
        _playing.value = playing
    }
}

/**
 * Queue-side test double (#615): models the enqueue operations ViewModels
 * issue (play-next / add-to-queue / play-collection) against an in-memory
 * list, with a playing-index state machine for order assertions. The real
 * queue lives behind `core/`; this is the composeApp-boundary fake the
 * issue scopes — Media3/libmpv never load.
 */
class FakeQueueController {
    /** Track ids in queue order; the head plays first. */
    val queue = mutableListOf<String>()

    /** Index of the "playing" track inside [queue], or -1 when stopped. */
    var currentIndex: Int = -1

    /** Operation record: `"playNext:vid"`, `"add:vid"`, `"play:idx:vid"`. */
    val operations = mutableListOf<String>()

    /** Currently playing id derived from [currentIndex]; null when stopped. */
    val currentId: String? get() = queue.getOrNull(currentIndex)

    /** True when the queue is a synthetic radio/mix (matches `addToQueueBlock`). */
    var radioMode: Boolean = false

    /** Inserts [id] as the next track (Play next); returns its index. */
    fun playNext(id: String): Int {
        val insertAt = (currentIndex + 1).coerceIn(0, queue.size)
        queue.add(insertAt, id)
        if (currentIndex >= insertAt) currentIndex++
        operations += "playNext:$id"
        return insertAt
    }

    /** Appends [id] to the queue end (Add to queue). */
    fun add(id: String) {
        queue += id
        operations += "add:$id"
    }

    /** Replaces the queue with [ids] and plays [startIndex] (Play collection / shuffle). */
    fun playAll(
        ids: List<String>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        queue.clear()
        queue += ids
        currentIndex = startIndex.coerceIn(0, queue.lastIndex.coerceAtLeast(0))
        operations += "play:$currentIndex:${if (shuffle) "shuffle" else "order"}"
    }

    /** Advances to the next track; returns the new current id, or null at the end. */
    fun skipToNext(): String? {
        if (currentIndex < queue.lastIndex) {
            currentIndex++
        } else {
            currentIndex = queue.lastIndex
        }
        return currentId
    }

    /** Clears the queue and call records (fresh-arrange helper). */
    fun reset() {
        queue.clear()
        currentIndex = -1
        operations.clear()
        radioMode = false
    }
}
