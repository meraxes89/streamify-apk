package com.maxrave.simpmusic.data.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** One provider's usable answer before the repository stamps its source on it. */
internal data class ProviderHit(
    val lines: List<LyricLine>,
    val externalId: String? = null,
    val externalVote: Int? = null,
    /** Recording facts to run past [LyricsMatchGate]; null for self-gated or exact-server hits. */
    val candidate: LyricsCandidate? = null,
)

/** Fetches one source's lyrics for a query; [get] shares document downloads across sources. */
internal fun interface LyricsFetcher {
    suspend fun fetch(
        query: LyricsQuery,
        isrc: String?,
        get: suspend (String) -> String?,
    ): ProviderHit?
}

/**
 * Where the player gets its lyrics: every enabled source is asked at the same
 * time, but answers are taken in priority order — a fast low-priority source
 * finishing first never preempts a pending higher-priority one. A word-timed
 * answer wins outright; a merely line-timed one is held as fallback while
 * word-timed sources are still pending ([prioritizeSyllableSync]), and plain
 * text never shadows either. GENIUS starts lazily and is skipped entirely
 * once any timed fallback exists.
 *
 * Before the race, the recording is settled by one small BiniLyrics search
 * (2.5 s cap, remembered per video id): an ISRC names one recording, where a
 * title matches several edits. Skipped when BINI_LYRICS is not enabled.
 */
internal class LyricsRepository(
    private val http: LyricsHttp = LyricsHttp(),
    private val extraFetchers: Map<LyricsSource, LyricsFetcher> = emptyMap(),
    private val identifyHit: suspend (LyricsQuery) -> BiniLyricsProvider.Hit? =
        defaultIdentify(http),
) {
    /** Lyrics, which source they came from, and any community record id/vote. */
    data class Result(
        val source: LyricsSource,
        val lines: List<LyricLine>,
        val externalId: String? = null,
        val externalVote: Int? = null,
    )

    /**
     * [sources] is the enabled set; anything not in it is not contacted. An
     * empty set means no lyrics. [order] is tried first-to-last; a source
     * missing from it falls in after everything named, in declaration order.
     */
    suspend fun lyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        sources: Set<LyricsSource> = LyricsSource.entries.toSet(),
        order: List<LyricsSource> = LyricsSource.entries,
        prioritizeSyllableSync: Boolean = false,
        isrc: String? = null,
        artists: List<String>? = null,
        /** Called from the provider job itself, including for lazily-started providers. */
        onSourceStarted: ((LyricsSource) -> Unit)? = null,
        /**
         * Reports a completed provider attempt. A null result is a genuine miss;
         * a cancelled race loser is deliberately not reported as one.
         */
        onSourceResult: ((LyricsSource, Result?) -> Unit)? = null,
        /** Lets callers turn a cancelled race loser back into "not fetched". */
        onSourceCancelled: ((LyricsSource) -> Unit)? = null,
    ): Result? =
        coroutineScope {
            val sequence =
                (order + LyricsSource.offered)
                    .distinct()
                    .filter { it in sources && !it.hidden }

            // Cleaned once for every source, rather than by whichever source
            // thought to do it for itself: YouTube's title is not the name a
            // catalogue filed.
            val cleanedArtists =
                artists
                    .orEmpty()
                    .map { it.artistForLyricsSearch() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            val primaryArtist = cleanedArtists.firstOrNull() ?: artist.artistForLyricsSearch()
            val query =
                LyricsQuery(
                    videoId = videoId,
                    title = title.forLyricsSearch(),
                    artist = primaryArtist,
                    durationMs = durationMs,
                    album = album,
                    isrc = isrc,
                    artists = cleanedArtists.ifEmpty { listOf(primaryArtist) },
                )

            val known = isrc?.takeIf { it.isNotBlank() } ?: rememberedIsrc(videoId)
            val hit =
                if (known == null) {
                    identify(query, sequence)
                } else {
                    null
                }
            val recording = known ?: hit?.isrc?.takeIf { it.isNotBlank() }
            val documents = SharedDocuments(this, http)

            val racing: List<Pair<LyricsSource, Deferred<Result?>>> =
                sequence.map { source ->
                    val startMode =
                        if (source == LyricsSource.GENIUS) CoroutineStart.LAZY else CoroutineStart.DEFAULT
                    source to
                        async(Dispatchers.IO, start = startMode) {
                            onSourceStarted?.invoke(source)
                            try {
                                val found =
                                    fetch(source, query, recording, hit, documents::get)
                                        ?.let { hitResult -> result(source, hitResult) }
                                onSourceResult?.invoke(source, found)
                                found
                            } catch (cancelled: CancellationException) {
                                onSourceCancelled?.invoke(source)
                                throw cancelled
                            } catch (_: Exception) {
                                onSourceResult?.invoke(source, null)
                                null
                            }
                        }
                }

            try {
                pick(racing.map { (source, job) -> source to suspend { job.await() } }, prioritizeSyllableSync)
            } finally {
                // Whoever lost the race is no longer worth waiting on, and
                // coroutineScope will not return while they are still running.
                racing.forEach { it.second.cancel() }
                documents.cancel()
            }
        }

    /**
     * The first word-synced result to arrive; failing that, the
     * highest-priority line-synced one; failing that, the first plain one.
     *
     * With [prioritizeSyllableSync] a word-timed answer preempts everything,
     * whatever its ladder position, and the first line-synced answer starts
     * one bounded [WORD_GRACE_MS] window in which a later word-timed answer
     * can still win. Without it, answers are taken strictly in [racing]
     * order, so a fast low-priority source never preempts a pending
     * higher-priority one. GENIUS is skipped once any fallback exists.
     */
    internal suspend fun pick(
        racing: List<Pair<LyricsSource, suspend () -> Result?>>,
        prioritizeSyllableSync: Boolean,
    ): Result? {
        if (!prioritizeSyllableSync) return pickInOrder(racing)

        val eager = racing.filter { it.first != LyricsSource.GENIUS }
        val lazyGenius = racing.filter { it.first == LyricsSource.GENIUS }

        return coroutineScope {
            // `null` is the grace-window sentinel: a LINE answer is held but a
            // word-timed one may still arrive inside the window. The channel is
            // UNLIMITED so a loser's arrival never blocks, and it is never
            // closed: closing it while cancelled sources are still unwinding
            // makes their send throw out of its launch and crashes the lookup
            // instead of losing it.
            val arrivals = Channel<Pair<Int, Result?>?>(Channel.UNLIMITED)
            val jobs =
                eager.mapIndexed { index, (_, await) ->
                    launch {
                        val result =
                            try {
                                await()
                            } catch (cancelled: CancellationException) {
                                // The lookup itself was cancelled: propagate
                                // instead of scoring this source as a miss.
                                currentCoroutineContext().ensureActive()
                                null
                            } catch (_: Throwable) {
                                null
                            }
                        // trySend never suspends and never throws on a channel
                        // nobody closed — exactly why it, not send, belongs here.
                        arrivals.trySend(index to result)
                    }
                }
            var graceTimer: Job? = null
            var lineSynced: Result? = null
            var lineIndex = Int.MAX_VALUE
            var plain: Result? = null
            var winner: Result? = null
            try {
                var remaining = eager.size
                while (remaining > 0) {
                    val arrival = arrivals.receive()
                    // The grace window closed on a held line-synced answer.
                    if (arrival == null) {
                        winner = lineSynced ?: plain
                        break
                    }
                    val (index, found) = arrival
                    remaining--
                    if (found == null) continue

                    if (found.lines.any { it.isWordSynced }) {
                        winner = found
                        break
                    }
                    if (found.lines.any { it.timeMs > 0 }) {
                        if (lineSynced == null || index < lineIndex) {
                            lineSynced = found
                            lineIndex = index
                        }
                        if (graceTimer == null) {
                            graceTimer =
                                launch {
                                    delay(WORD_GRACE_MS)
                                    arrivals.trySend(null)
                                }
                        }
                    } else if (plain == null) {
                        plain = found
                    }
                }
                if (winner == null) winner = lineSynced ?: plain
                // GENIUS stays strictly lazy: only start it when every other
                // enabled source came back empty.
                if (winner == null) {
                    for ((_, await) in lazyGenius) {
                        val found =
                            try {
                                await()
                            } catch (cancelled: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                null
                            } catch (_: Throwable) {
                                null
                            }
                        if (found != null) {
                            winner = found
                            break
                        }
                    }
                }
                // A cancelled lookup never returns a winner, not even the
                // stale one in hand — the caller must see the cancellation.
                currentCoroutineContext().ensureActive()
                winner
            } finally {
                // Cancelling the timer before the jobs is the whole point: the
                // grace send raced this cancel from the moment it fired.
                graceTimer?.cancel()
                jobs.forEach { it.cancel() }
            }
        }
    }

    /** Strict ladder order: the first timed answer wins, plain text only fills a total miss. */
    private suspend fun pickInOrder(racing: List<Pair<LyricsSource, suspend () -> Result?>>): Result? {
        var plain: Result? = null
        for ((source, await) in racing) {
            if (plain != null && source == LyricsSource.GENIUS) continue

            val found =
                try {
                    await()
                } catch (cancelled: CancellationException) {
                    // The lookup itself was cancelled: propagate, never a miss.
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Throwable) {
                    null
                } ?: continue
            if (found.lines.any { it.timeMs > 0 }) {
                currentCoroutineContext().ensureActive()
                return found
            }
            if (plain == null) plain = found
        }
        currentCoroutineContext().ensureActive()
        return plain
    }

    private suspend fun fetch(
        source: LyricsSource,
        query: LyricsQuery,
        recording: String?,
        hit: BiniLyricsProvider.Hit?,
        get: suspend (String) -> String?,
    ): ProviderHit? {
        extraFetchers[source]?.let { return it.fetch(query, recording, get) }

        val found: ProviderHit? =
            when (source) {
                LyricsSource.LRC_RED -> {
                    LrcRedLyrics.lyrics(query, recording, get, http)?.let { ProviderHit(it) }
                }

                LyricsSource.BETTER_LYRICS -> {
                    BetterLyricsProvider.lyrics(query, http)?.let { ProviderHit(it) }
                }

                LyricsSource.BETTER_LYRICS_PORTATO -> {
                    BetterLyricsProvider.portato(query, http)?.let { ProviderHit(it) }
                }

                LyricsSource.LYRICS_PLUS -> {
                    LyricsPlusProvider.lyrics(query, recording, http)?.let { ProviderHit(it) }
                }

                LyricsSource.BINI_LYRICS -> {
                    val match =
                        hit?.let { BiniLyricsProvider.lyricsFor(it, get) }
                            ?: BiniLyricsProvider.lyrics(query, http, get)
                    match
                        ?.also { rememberIsrc(query.videoId, it.isrc) }
                        ?.let { ProviderHit(it.lines) }
                }

                LyricsSource.UNISON -> {
                    UnisonProvider.lyrics(query, http)?.let { ProviderHit(it) }
                }

                LyricsSource.SIMP_MUSIC -> {
                    SimpMusicLyricsProvider
                        .lyrics(query.videoId, query.durationMs, http)
                        ?.let { ProviderHit(it.lines, it.recordId, it.vote) }
                }

                LyricsSource.LRCLIB -> {
                    LrcLibLyrics.lyrics(query, http)
                }

                LyricsSource.KUGOU -> {
                    KuGouProvider.lyrics(query, http)
                }

                LyricsSource.MEGALOBIZ -> {
                    MegalobizProvider.lyrics(query, http)?.let { ProviderHit(it) }
                }

                LyricsSource.GENIUS -> {
                    GeniusProvider.lyrics(query, http)?.let { ProviderHit(it) }
                }

                LyricsSource.LRC_CX -> {
                    LrcCxLyricsProvider.lyrics(query, http)
                }

                LyricsSource.PAXSENIX -> {
                    PaxsenixLyricsProvider.lyrics(query, http)
                }

                // Only ever answered by an injected fetcher (see extraFetchers).
                LyricsSource.YOUTUBE_TRANSCRIPT, LyricsSource.YOUTUBE_MUSIC -> {
                    null
                }
            }
        // Answers carrying recording metadata must pass the match gate before
        // they can win — or reach the Room cache downstream. The gate reads
        // strictness off the candidate itself: a provider, not a call site,
        // knows whether its duration is exact (TTML/KRC) or community-seconds.
        val gated =
            found?.takeUnless { hit ->
                val candidate = hit.candidate
                candidate != null &&
                    !LyricsMatchGate.accept(
                        query.copy(isrc = recording ?: query.isrc),
                        candidate,
                    )
            }
        // An instrumental's "pure music, please enjoy" is no lyrics, whoever relays it.
        return gated?.takeUnless { KuGouProvider.isInstrumentalNotice(it.lines) }
    }

    /** Whichever source won gets the same last pass: backing vocals split under the lead. */
    private fun result(
        source: LyricsSource,
        hit: ProviderHit,
    ): Result =
        Result(
            source = source,
            lines = hit.lines.withBackgroundVocals(),
            externalId = hit.externalId,
            externalVote = hit.externalVote,
        )

    /**
     * The one request made before the race: which recording is this? Skipped
     * when the answering source is switched off, and given up on rather than
     * waited out. What it finds is remembered against the video id.
     */
    private suspend fun identify(
        query: LyricsQuery,
        sequence: List<LyricsSource>,
    ): BiniLyricsProvider.Hit? {
        if (LyricsSource.BINI_LYRICS !in sequence) return null
        val hit =
            withTimeoutOrNull(IDENTIFY_TIMEOUT_MS) {
                try {
                    identifyHit(query)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            } ?: return null
        rememberIsrc(query.videoId, hit.isrc)
        return hit
    }

    // ── Remembered recordings ───────────────────────────────────────────────

    private val isrcLock = Mutex()
    private val isrcs = LinkedHashMap<String, String>()

    private suspend fun rememberedIsrc(videoId: String): String? =
        isrcLock.withLock {
            // Reinsert to mark most-recently-used.
            isrcs.remove(videoId)?.also { isrcs[videoId] = it }
        }

    private suspend fun rememberIsrc(
        videoId: String,
        isrc: String?,
    ) {
        if (isrc.isNullOrBlank() || videoId.isEmpty()) return
        isrcLock.withLock {
            isrcs.remove(videoId)
            isrcs[videoId] = isrc
            while (isrcs.size > REMEMBERED_ISRCS) {
                isrcs.remove(isrcs.keys.first())
            }
        }
    }

    /**
     * Documents fetched during one lookup, by URL, so two sources after the
     * same file make one request between them — the ordinary case, since
     * BiniLyrics' search answers with an lrc.red URL that LrcRed, handed the
     * ISRC that search found, asks for too. Each download runs in the lookup's
     * own scope, so the asking source losing the race doesn't cancel it.
     */
    private class SharedDocuments(
        private val scope: CoroutineScope,
        private val http: LyricsHttp,
    ) {
        private val lock = Mutex()
        private val inFlight = mutableMapOf<String, Deferred<String?>>()

        suspend fun get(url: String): String? =
            lock
                .withLock {
                    inFlight.getOrPut(url) { scope.async(Dispatchers.IO) { http.get(url) } }
                }.await()

        suspend fun cancel() {
            // Snapshot under the lock first: callers may still be registering downloads.
            lock.withLock { inFlight.values.toList() }.forEach { it.cancel() }
        }
    }

    companion object {
        private const val IDENTIFY_TIMEOUT_MS = 2_500L
        private const val REMEMBERED_ISRCS = 100

        /** How long a held line-synced answer waits for a word-timed one. */
        internal const val WORD_GRACE_MS = 1_500L

        private fun defaultIdentify(http: LyricsHttp): suspend (LyricsQuery) -> BiniLyricsProvider.Hit? =
            { query -> BiniLyricsProvider.identify(query.copy(isrc = null), http) }
    }
}