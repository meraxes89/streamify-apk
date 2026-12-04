package com.streamify.search

internal class SearchIndexSnapshot(
    val docs: Array<SearchDocument>,
    val normTitles: Array<String>,
    val normSubtitles: Array<String>,
    val normSecondary: Array<String>,
    val acronyms: Array<String>,
    val titleTokens: Array<List<String>>,
    val subtitleTokens: Array<List<String>>,
    val secondaryTokens: Array<List<String>>,
    val ngramPostings: Map<Long, IntArray>,
    val prefixPostings: Map<String, IntArray>,
    val acronymPostings: Map<String, IntArray>,
) {
    companion object {
        val EMPTY =
            SearchIndexSnapshot(
                docs = emptyArray(),
                normTitles = emptyArray(),
                normSubtitles = emptyArray(),
                normSecondary = emptyArray(),
                acronyms = emptyArray(),
                titleTokens = emptyArray(),
                subtitleTokens = emptyArray(),
                secondaryTokens = emptyArray(),
                ngramPostings = emptyMap(),
                prefixPostings = emptyMap(),
                acronymPostings = emptyMap(),
            )

        fun build(docsList: List<SearchDocument>): SearchIndexSnapshot {
            if (docsList.isEmpty()) return EMPTY

            // Pre-sort docs by prior score descending so short 1-2 char prefix lookups
            // can take the top M docIds directly without re-sorting all postings.
            val sortedDocs =
                docsList.sortedWith(
                    compareByDescending<SearchDocument> { it.source.trustWeight }
                        .thenByDescending { it.affinityScore }
                        .thenByDescending { it.lastInteractedEpochMs },
                )

            val n = sortedDocs.size
            val docs = sortedDocs.toTypedArray()
            val normTitles = Array(n) { "" }
            val normSubtitles = Array(n) { "" }
            val normSecondary = Array(n) { "" }
            val acronyms = Array(n) { "" }
            val titleTokens = Array(n) { emptyList<String>() }
            val subtitleTokens = Array(n) { emptyList<String>() }
            val secondaryTokens = Array(n) { emptyList<String>() }

            val ngramAcc = HashMap<Long, MutableList<Int>>(n * 8)
            val prefixAcc = HashMap<String, MutableList<Int>>(n * 4)
            val acronymAcc = HashMap<String, MutableList<Int>>()

            for (docId in 0 until n) {
                val doc = docs[docId]
                val nt = SearchNormalizer.normalize(doc.title)
                val ns = SearchNormalizer.normalize(doc.subtitle)
                val nsec = SearchNormalizer.normalize(doc.secondaryText)

                normTitles[docId] = nt
                normSubtitles[docId] = ns
                normSecondary[docId] = nsec

                val tTokens = SearchNormalizer.tokenize(nt)
                val sTokens = SearchNormalizer.tokenize(ns)
                val secTokens = SearchNormalizer.tokenize(nsec)

                titleTokens[docId] = tTokens
                subtitleTokens[docId] = sTokens
                secondaryTokens[docId] = secTokens

                val acr = SearchNormalizer.extractAcronym(tTokens)
                acronyms[docId] = acr
                if (acr.isNotEmpty()) {
                    acronymAcc.getOrPut(acr) { ArrayList(2) }.add(docId)
                    for (len in 1..minOf(acr.length, 4)) {
                        prefixAcc.getOrPut(acr.substring(0, len)) { ArrayList(4) }.add(docId)
                    }
                }

                val docPrefixes = HashSet<String>()
                docPrefixes.addAll(SearchNormalizer.extractPrefixes(tTokens))
                docPrefixes.addAll(SearchNormalizer.extractPrefixes(sTokens))
                docPrefixes.addAll(SearchNormalizer.extractPrefixes(secTokens))
                for (prefix in docPrefixes) {
                    prefixAcc.getOrPut(prefix) { ArrayList(4) }.add(docId)
                }

                val docNGrams = HashSet<Long>()
                docNGrams.addAll(SearchNormalizer.extractNGramKeys(nt))
                docNGrams.addAll(SearchNormalizer.extractNGramKeys(ns))
                docNGrams.addAll(SearchNormalizer.extractNGramKeys(nsec))
                for (gram in docNGrams) {
                    ngramAcc.getOrPut(gram) { ArrayList(4) }.add(docId)
                }
            }

            return SearchIndexSnapshot(
                docs = docs,
                normTitles = normTitles,
                normSubtitles = normSubtitles,
                normSecondary = normSecondary,
                acronyms = acronyms,
                titleTokens = titleTokens,
                subtitleTokens = subtitleTokens,
                secondaryTokens = secondaryTokens,
                ngramPostings = ngramAcc.mapValues { (_, list) -> list.toIntArray() },
                prefixPostings = prefixAcc.mapValues { (_, list) -> list.toIntArray() },
                acronymPostings = acronymAcc.mapValues { (_, list) -> list.toIntArray() },
            )
        }
    }
}
