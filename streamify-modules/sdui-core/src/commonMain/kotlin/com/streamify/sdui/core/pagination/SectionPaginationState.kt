/**
 * Generation-guarded single-flight pagination actor for sourceKey-scoped data sources.
 */
package com.streamify.sdui.core.pagination

import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.core.ports.SduiClockPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One page delivered by the data source through [SectionPaginationState]'s fetch callback.
 */
data class SduiPageResult<T>(
    val items: List<T>,
    val hasMore: Boolean,
)

/**
 * Actor lifecycle. [Failed] carries the consecutive-failure count and the earliest retry time
 * (exponential backoff `min(500 * 2^(attempt-1), 8000)` ms, attempt 1-based).
 */
sealed interface SduiPaginationStatus {
    /** Idle: no load in flight, more pages may be available. */
    object Idle : SduiPaginationStatus

    /** A load for [page] is in flight. */
    data class Loading(val page: Int) : SduiPaginationStatus

    /** The last load failed; retry no earlier than [nextRetryAtMs]. */
    data class Failed(val page: Int, val attempt: Int, val nextRetryAtMs: Long) : SduiPaginationStatus

    /** No more pages (source exhausted or [SduiPaginationSpec.maxPages] reached). */
    object Exhausted : SduiPaginationStatus
}

/**
 * Result of one [SectionPaginationState.loadNext] call. Covariant in `T` so the stateless
 * variants ([DuplicateInFlight], [NoOp], [RetryBackoff], [Superseded]) apply to any item type.
 */
sealed interface SduiPaginationOutcome<out T> {
    /** A page was appended; [newItems] are the caller's items to add to its list. */
    data class Loaded<out T>(val newItems: List<T>, val page: Int) : SduiPaginationOutcome<T>

    /** A load was already in flight (fling protection); nothing fetched. */
    object DuplicateInFlight : SduiPaginationOutcome<Nothing>

    /** The source is exhausted; nothing to do. */
    object NoOp : SduiPaginationOutcome<Nothing>

    /** A previous failure is still backing off; retry later. */
    object RetryBackoff : SduiPaginationOutcome<Nothing>

    /** The result was discarded because the generation was bumped mid-flight. */
    object Superseded : SduiPaginationOutcome<Nothing>

    /** The fetch callback threw; the actor recorded the failure and backoff. */
    data class Failure(val error: Throwable) : SduiPaginationOutcome<Nothing>
}

/**
 * Single-flight, generation-guarded pagination actor for one section's data source.
 *
 * Protocol: mutations and load decisions happen under an internal mutex; the public `val`
 * accessors are best-effort reads (the authoritative transitions are mutex-serialized). The
 * fetch callback runs OUTSIDE the mutex; a generation bump during a flight makes the in-flight
 * result [SduiPaginationOutcome.Superseded] (the bumper's reset owns the status).
 *
 * Page numbering is 1-based: `loadNext` fetches page `loadedPages + 1`. `resetTo` assumes the
 * caller's initial items cover [SduiPaginationSpec.initialPageCount] pages and sets
 * `loadedPages` accordingly. [sectionId] is carried for diagnostics/telemetry correlation.
 */
class SectionPaginationState<T>(
    private val sectionId: String,
    val spec: SduiPaginationSpec,
    private val clock: SduiClockPort,
    private val fetchPage: suspend (page: Int, generation: Long) -> SduiPageResult<T>,
) {

    private val mutex = Mutex()
    private var statusRef: SduiPaginationStatus = SduiPaginationStatus.Idle
    private var generationRef: Long = 0L
    private var loadedPagesRef: Int = 0
    private var itemCountRef: Int = 0

    /** Current lifecycle status (best-effort read). */
    val status: SduiPaginationStatus get() = statusRef

    /** Current generation; bumped by [onGenerationBumped] to invalidate in-flight fetches. */
    val generation: Long get() = generationRef

    /** Pages loaded so far (initial content included after [resetTo]). */
    val loadedPages: Int get() = loadedPagesRef

    /** Items accounted so far (the caller owns the actual list). */
    val itemCount: Int get() = itemCountRef

    /**
     * Loads the next page. Returns [SduiPaginationOutcome.DuplicateInFlight] when a load is
     * already running, [SduiPaginationOutcome.NoOp] when exhausted and
     * [SduiPaginationOutcome.RetryBackoff] while a failure is still backing off. A fetch that
     * throws records [SduiPaginationStatus.Failed] with exponential backoff and returns
     * [SduiPaginationOutcome.Failure]; if the generation was bumped mid-flight the result is
     * discarded as [SduiPaginationOutcome.Superseded].
     */
    suspend fun loadNext(): SduiPaginationOutcome<T> {
        val start = mutex.withLock {
            when (val current = statusRef) {
                is SduiPaginationStatus.Loading -> return SduiPaginationOutcome.DuplicateInFlight
                SduiPaginationStatus.Exhausted -> return SduiPaginationOutcome.NoOp
                is SduiPaginationStatus.Failed -> {
                    if (clock.nowMs() < current.nextRetryAtMs) return SduiPaginationOutcome.RetryBackoff
                    LoadStart(loadedPagesRef + 1, generationRef, current.attempt)
                }
                SduiPaginationStatus.Idle -> LoadStart(loadedPagesRef + 1, generationRef, 0)
            }.also { statusRef = SduiPaginationStatus.Loading(it.page) }
        }

        val fetched: SduiPageResult<T>
        try {
            fetched = fetchPage(start.page, start.generation)
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (generationRef == start.generation && statusRef is SduiPaginationStatus.Loading) {
                        statusRef = SduiPaginationStatus.Idle
                    }
                }
            }
            throw ce
        } catch (t: Throwable) {
            return mutex.withLock {
                if (generationRef != start.generation) {
                    SduiPaginationOutcome.Superseded
                } else {
                    val attempt = start.previousAttempts + 1
                    statusRef = SduiPaginationStatus.Failed(
                        page = start.page,
                        attempt = attempt,
                        nextRetryAtMs = clock.nowMs() + retryDelayMs(attempt - 1),
                    )
                    SduiPaginationOutcome.Failure(t)
                }
            }
        }

        return mutex.withLock {
            if (generationRef != start.generation) {
                SduiPaginationOutcome.Superseded
            } else {
                loadedPagesRef = start.page
                itemCountRef += fetched.items.size
                statusRef =
                    if (!fetched.hasMore || loadedPagesRef >= spec.maxPages) SduiPaginationStatus.Exhausted
                    else SduiPaginationStatus.Idle
                SduiPaginationOutcome.Loaded(fetched.items, start.page)
            }
        }
    }

    /**
     * Bumps the generation (a filter/source change): resets `loadedPages`/`itemCount` to 0 and
     * the status to [SduiPaginationStatus.Idle]; any in-flight fetch of the old generation is
     * discarded ([SduiPaginationOutcome.Superseded]). The caller re-feeds the initial content of
     * the new generation through [resetTo]. Returns the new generation.
     */
    suspend fun onGenerationBumped(): Long = mutex.withLock {
        generationRef += 1L
        loadedPagesRef = 0
        itemCountRef = 0
        statusRef = SduiPaginationStatus.Idle
        generationRef
    }

    /**
     * Re-seeds the actor after a generation bump: [initialItems] are assumed to cover
     * [SduiPaginationSpec.initialPageCount] pages; the status becomes
     * [SduiPaginationStatus.Exhausted] when [hasMore] is false or the page budget is reached.
     */
    suspend fun resetTo(initialItems: List<T>, hasMore: Boolean) {
        mutex.withLock {
            itemCountRef = initialItems.size
            loadedPagesRef = spec.initialPageCount
            statusRef =
                if (!hasMore || loadedPagesRef >= spec.maxPages) SduiPaginationStatus.Exhausted
                else SduiPaginationStatus.Idle
        }
    }

    /** True when the remaining items below the last visible row are within prefetch distance. */
    fun shouldPrefetch(lastVisibleIndex: Int, totalItems: Int): Boolean {
        if (totalItems <= 0 || lastVisibleIndex < 0) return false
        return totalItems - lastVisibleIndex <= spec.prefetchDistance
    }

    /** True when a `loadNext` call would actually attempt a fetch (not in flight/backoff/exhausted). */
    fun canRetryNow(): Boolean = when (val current = statusRef) {
        is SduiPaginationStatus.Failed -> clock.nowMs() >= current.nextRetryAtMs
        SduiPaginationStatus.Idle -> true
        is SduiPaginationStatus.Loading, SduiPaginationStatus.Exhausted -> false
    }

    override fun toString(): String =
        "SectionPaginationState(sectionId=$sectionId, status=$statusRef, " +
            "generation=$generationRef, loadedPages=$loadedPagesRef, itemCount=$itemCountRef)"

    // ------------------------------------------------------------------ private helpers

    /** Page/generation/attempt bookkeeping captured when a load transitions to Loading. */
    private data class LoadStart(
        val page: Int,
        val generation: Long,
        val previousAttempts: Int,
    )

    /** Exponential backoff: min(500 * 2^failuresBefore, 8000) ms. */
    private fun retryDelayMs(failuresBefore: Int): Long {
        val exponent = when {
            failuresBefore < 0 -> 0
            failuresBefore > 20 -> 20
            else -> failuresBefore
        }
        return minOf(BASE_BACKOFF_MS * (1L shl exponent), MAX_BACKOFF_MS)
    }

    private companion object {
        const val BASE_BACKOFF_MS: Long = 500L
        const val MAX_BACKOFF_MS: Long = 8_000L
    }
}
