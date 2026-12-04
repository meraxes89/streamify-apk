package com.streamify.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.exp
import kotlin.time.TimeSource

/**
 * Pure-KMP in-memory Trigram + Prefix + Bounded Damerau-Levenshtein search engine.
 * Lock-free reads against an immutable [SearchIndexSnapshot]; serialized writes under [writeMutex].
 */
class InMemoryLocalSearchEngine(
    private val maxTotalDocs: Int = DEFAULT_MAX_TOTAL_DOCS,
    private val maxHarvestedDocs: Int = DEFAULT_MAX_HARVESTED_DOCS,
    private val nowEpochMsProvider: () -> Long = { 0L },
) : LocalSearchEngine {
    private val writeMutex = Mutex()
    private val activeDocs = LinkedHashMap<String, SearchDocument>()
    private val snapshotRef = MutableStateFlow(SearchIndexSnapshot.EMPTY)
    private val _stats = MutableStateFlow(SearchIndexStats())
    override val stats: StateFlow<SearchIndexStats> = _stats.asStateFlow()

    private var evictedHarvestedTotal = 0

    override fun search(
        query: String,
        limit: Int,
        filter: SearchEntityType?,
    ): List<LocalSearchHit> {
        if (limit <= 0) return emptyList()
        val snap = snapshotRef.value
        if (snap.docs.isEmpty()) return emptyList()

        val normQuery = SearchNormalizer.normalize(query)
        if (normQuery.isEmpty()) return emptyList()

        val queryTokens = SearchNormalizer.tokenize(normQuery)
        val candidates = recallCandidates(snap, normQuery, queryTokens, filter)
        if (candidates.isEmpty()) return emptyList()

        val nowMs = nowEpochMsProvider()
        val hits = ArrayList<LocalSearchHit>(minOf(candidates.size, limit * 2))

        for (docId in candidates) {
            val doc = snap.docs[docId]
            if (filter != null && doc.type != filter) continue
            val scored = scoreCandidate(snap, docId, normQuery, queryTokens, nowMs) ?: continue
            hits.add(scored)
        }

        hits.sortByDescending { it.score }
        return if (hits.size > limit) hits.subList(0, limit) else hits
    }

    override suspend fun upsertBatch(docs: List<SearchDocument>) {
        if (docs.isEmpty()) return
        writeMutex.withLock {
            for (raw in docs) {
                if (raw.canonicalId.isBlank() || raw.title.isBlank()) continue
                val sanitized =
                    raw.copy(
                        title = raw.title.take(MAX_FIELD_LENGTH),
                        subtitle = raw.subtitle.take(MAX_FIELD_LENGTH),
                        secondaryText = raw.secondaryText.take(MAX_FIELD_LENGTH),
                    )
                // Re-insert so LinkedHashMap reflects most recent touch for LRU eviction.
                activeDocs.remove(sanitized.canonicalId)
                activeDocs[sanitized.canonicalId] = sanitized
            }
            enforceCapsLocked()
            rebuildSnapshotLocked()
        }
    }

    override suspend fun removeIds(canonicalIds: Set<String>) {
        if (canonicalIds.isEmpty()) return
        writeMutex.withLock {
            var changed = false
            for (id in canonicalIds) {
                if (activeDocs.remove(id) != null) changed = true
            }
            if (changed) rebuildSnapshotLocked()
        }
    }

    override suspend fun clearSource(source: CorpusSource) {
        writeMutex.withLock {
            val iterator = activeDocs.entries.iterator()
            var changed = false
            while (iterator.hasNext()) {
                if (iterator.next().value.source == source) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) rebuildSnapshotLocked()
        }
    }

    private fun enforceCapsLocked() {
        var harvestedCount = activeDocs.values.count { it.source == CorpusSource.HARVESTED_CATALOG }
        if (harvestedCount > maxHarvestedDocs) {
            val iter = activeDocs.entries.iterator()
            while (iter.hasNext() && harvestedCount > maxHarvestedDocs) {
                if (iter.next().value.source == CorpusSource.HARVESTED_CATALOG) {
                    iter.remove()
                    harvestedCount--
                    evictedHarvestedTotal++
                }
            }
        }

        if (activeDocs.size > maxTotalDocs) {
            evictBySourcePriorityLocked(CorpusSource.HARVESTED_CATALOG)
        }
        if (activeDocs.size > maxTotalDocs) {
            evictBySourcePriorityLocked(CorpusSource.HISTORY)
        }
        if (activeDocs.size > maxTotalDocs) {
            val iter = activeDocs.entries.iterator()
            while (iter.hasNext() && activeDocs.size > maxTotalDocs) {
                iter.next()
                iter.remove()
            }
        }
    }

    private fun evictBySourcePriorityLocked(targetSource: CorpusSource) {
        val iter = activeDocs.entries.iterator()
        while (iter.hasNext() && activeDocs.size > maxTotalDocs) {
            if (iter.next().value.source == targetSource) {
                iter.remove()
                if (targetSource == CorpusSource.HARVESTED_CATALOG) {
                    evictedHarvestedTotal++
                }
            }
        }
    }

    private fun rebuildSnapshotLocked() {
        val mark = TimeSource.Monotonic.markNow()
        val snap = SearchIndexSnapshot.build(activeDocs.values.toList())
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds
        snapshotRef.value = snap
        _stats.value =
            SearchIndexStats(
                documentCount = snap.docs.size,
                ngramBucketCount = snap.ngramPostings.size,
                lastBuildDurationMs = elapsedMs,
                evictedHarvestedCount = evictedHarvestedTotal,
            )
    }

    private fun recallCandidates(
        snap: SearchIndexSnapshot,
        normQuery: String,
        queryTokens: List<String>,
        filter: SearchEntityType?,
    ): IntArray {
        val docCount = snap.docs.size
        if (normQuery.length <= 2 && !SearchNormalizer.isNonSpacedScript(normQuery)) {
            val out = IntArray(MAX_CANDIDATES)
            var outLen = 0
            val seen = HashSet<Int>(MAX_CANDIDATES)

            val acronymMatches = snap.acronymPostings[normQuery]
            if (acronymMatches != null) {
                for (docId in acronymMatches) {
                    if (filter != null && snap.docs[docId].type != filter) continue
                    if (seen.add(docId)) {
                        out[outLen++] = docId
                        if (outLen >= MAX_CANDIDATES) return out
                    }
                }
            }
            val prefixMatches = snap.prefixPostings[normQuery]
            if (prefixMatches != null) {
                for (docId in prefixMatches) {
                    if (filter != null && snap.docs[docId].type != filter) continue
                    if (seen.add(docId)) {
                        out[outLen++] = docId
                        if (outLen >= MAX_CANDIDATES) return out
                    }
                }
            }
            return out.copyOf(outLen)
        }

        val overlap = IntArray(docCount)
        val touched = IntArray(docCount)
        var touchedCount = 0

        fun addPosting(
            postings: IntArray?,
            weight: Int,
        ) {
            if (postings == null) return
            for (docId in postings) {
                if (overlap[docId] == 0) {
                    touched[touchedCount++] = docId
                }
                overlap[docId] += weight
            }
        }

        for (token in queryTokens) {
            val prefixKey = if (token.length > 4) token.substring(0, 4) else token
            addPosting(snap.prefixPostings[prefixKey], weight = 3)
            addPosting(snap.acronymPostings[token], weight = 4)
        }

        val grams = SearchNormalizer.extractNGramKeys(normQuery)
        for (gram in grams) {
            addPosting(snap.ngramPostings[gram], weight = 1)
        }

        if (touchedCount == 0) return IntArray(0)

        // Filter before selecting top M candidates so a specific tab filter isn't starved.
        val filteredTouched =
            if (filter == null) {
                touched.copyOf(touchedCount)
            } else {
                val tmp = IntArray(touchedCount)
                var k = 0
                for (i in 0 until touchedCount) {
                    val docId = touched[i]
                    if (snap.docs[docId].type == filter) {
                        tmp[k++] = docId
                    }
                }
                tmp.copyOf(k)
            }

        if (filteredTouched.size <= MAX_CANDIDATES) return filteredTouched

        val boxed = filteredTouched.toTypedArray()
        boxed.sortWith { a, b ->
            val cmp = overlap[b].compareTo(overlap[a])
            if (cmp != 0) cmp else a.compareTo(b) // smaller docId has higher prior
        }
        return IntArray(MAX_CANDIDATES) { boxed[it] }
    }

    private fun scoreCandidate(
        snap: SearchIndexSnapshot,
        docId: Int,
        normQuery: String,
        queryTokens: List<String>,
        nowMs: Long,
    ): LocalSearchHit? {
        val doc = snap.docs[docId]
        val titleEval = evaluateField(normQuery, queryTokens, snap.normTitles[docId], snap.titleTokens[docId], snap.acronyms[docId])
        val subEval = evaluateField(normQuery, queryTokens, snap.normSubtitles[docId], snap.subtitleTokens[docId], "")
        val secEval = evaluateField(normQuery, queryTokens, snap.normSecondary[docId], snap.secondaryTokens[docId], "")

        val weightedTitle = titleEval.score * 1.0f
        val weightedSub = subEval.score * 0.85f
        val weightedSec = secEval.score * 0.55f

        var bestField = MatchField.TITLE
        var bestScore = weightedTitle
        var isFuzzy = titleEval.isFuzzy
        if (titleEval.isAcronym && weightedTitle > 0f) {
            bestField = MatchField.ACRONYM
        }
        if (weightedSub > bestScore) {
            bestScore = weightedSub
            bestField = MatchField.SUBTITLE
            isFuzzy = subEval.isFuzzy
        }
        if (weightedSec > bestScore) {
            bestScore = weightedSec
            bestField = MatchField.SECONDARY
            isFuzzy = secEval.isFuzzy
        }

        // Cross-field multi-token coverage bonus (e.g. "blinding lights weeknd")
        if (queryTokens.size > 1) {
            var matchedTokens = 0
            for (qt in queryTokens) {
                val inTitle = tokenMatchesAny(qt, snap.titleTokens[docId])
                val inSub = tokenMatchesAny(qt, snap.subtitleTokens[docId])
                if (inTitle || inSub) matchedTokens++
            }
            val coverage = matchedTokens.toFloat() / queryTokens.size.toFloat()
            if (coverage >= 0.75f) {
                bestScore = maxOf(bestScore, 0.72f * coverage)
            }
        }

        if (bestScore <= 0.05f) return null

        val recencyDecay =
            if (nowMs > 0L && doc.lastInteractedEpochMs > 0L && nowMs >= doc.lastInteractedEpochMs) {
                val ageDays = (nowMs - doc.lastInteractedEpochMs).toDouble() / 86_400_000.0
                exp(-0.05 * ageDays).toFloat()
            } else {
                0f
            }
        val personalPrior = (0.7f * doc.affinityScore.coerceIn(0f, 1f)) + (0.3f * recencyDecay)
        val finalScore = (0.65f * bestScore) + (0.25f * doc.source.trustWeight) + (0.10f * personalPrior)

        return LocalSearchHit(
            doc = doc,
            score = finalScore,
            matchField = bestField,
            isFuzzyMatch = isFuzzy,
        )
    }

    private data class FieldEval(
        val score: Float,
        val isFuzzy: Boolean,
        val isAcronym: Boolean = false,
    )

    private fun evaluateField(
        normQuery: String,
        queryTokens: List<String>,
        normField: String,
        fieldTokens: List<String>,
        acronym: String,
    ): FieldEval {
        if (normField.isEmpty()) return FieldEval(0f, isFuzzy = false)
        if (normField == normQuery) return FieldEval(1.0f, isFuzzy = false)
        if (acronym.isNotEmpty() && acronym == normQuery) {
            return FieldEval(0.88f, isFuzzy = false, isAcronym = true)
        }
        if (normField.startsWith(normQuery)) return FieldEval(0.90f, isFuzzy = false)
        if (fieldTokens.any { it.startsWith(normQuery) }) return FieldEval(0.85f, isFuzzy = false)
        if (normField.contains(normQuery)) return FieldEval(0.72f, isFuzzy = false)
        if (acronym.isNotEmpty() && acronym.startsWith(normQuery)) {
            return FieldEval(0.70f, isFuzzy = false, isAcronym = true)
        }

        // Token-level prefix & bounded Damerau-Levenshtein matching
        var tokenScoreSum = 0f
        var anyFuzzy = false
        for (qt in queryTokens) {
            var bestToken = 0f
            var tokenFuzzy = false
            for (ft in fieldTokens) {
                if (ft == qt) {
                    bestToken = 1.0f
                    tokenFuzzy = false
                    break
                }
                if (ft.startsWith(qt)) {
                    if (0.85f > bestToken) {
                        bestToken = 0.85f
                        tokenFuzzy = false
                    }
                    continue
                }
                val maxEdits = DamerauLevenshtein.maxAllowedEdits(qt.length)
                if (maxEdits > 0) {
                    val dist = DamerauLevenshtein.boundedDistance(qt, ft, maxEdits)
                    if (dist >= 0) {
                        val fuzzyScore = (0.60f - 0.15f * dist).coerceAtLeast(0.15f)
                        if (fuzzyScore > bestToken) {
                            bestToken = fuzzyScore
                            tokenFuzzy = true
                        }
                    }
                }
            }
            if (bestToken == 0f && SearchNormalizer.isNonSpacedScript(normQuery)) {
                // Substring/fuzzy check against compact non-spaced field
                val maxEdits = DamerauLevenshtein.maxAllowedEdits(normQuery.length)
                if (maxEdits > 0) {
                    val dist = DamerauLevenshtein.boundedDistance(normQuery, normField, maxEdits)
                    if (dist >= 0) {
                        bestToken = (0.60f - 0.15f * dist).coerceAtLeast(0.15f)
                        tokenFuzzy = true
                    }
                }
            }
            tokenScoreSum += bestToken
            if (tokenFuzzy) anyFuzzy = true
        }

        val avg = tokenScoreSum / queryTokens.size.coerceAtLeast(1)
        return FieldEval(avg, isFuzzy = anyFuzzy)
    }

    private fun tokenMatchesAny(
        qt: String,
        fieldTokens: List<String>,
    ): Boolean {
        for (ft in fieldTokens) {
            if (ft.startsWith(qt)) return true
            val maxEdits = DamerauLevenshtein.maxAllowedEdits(qt.length)
            if (maxEdits > 0 && DamerauLevenshtein.boundedDistance(qt, ft, maxEdits) >= 0) return true
        }
        return false
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_DOCS = 25_000
        const val DEFAULT_MAX_HARVESTED_DOCS = 12_000
        const val MAX_FIELD_LENGTH = 256
        const val MAX_CANDIDATES = 150
    }
}
