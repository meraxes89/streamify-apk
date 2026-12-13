package com.streamify.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ranking edge cases for the local engine (#625, S13) beyond the recall cases
 * pinned by [SearchCoreTest]: per-field score tiers, cross-field multi-token
 * coverage, the recency × affinity personal prior, trust weighting, limit
 * semantics, and write-path hygiene (blank rejection, field truncation,
 * LRU touch on re-upsert, targeted removal).
 */
class SearchRankingEdgeCasesTest {
    private fun doc(
        id: String,
        title: String,
        subtitle: String = "",
        secondary: String = "",
        source: CorpusSource = CorpusSource.LIBRARY,
        affinity: Float = 0f,
        lastInteracted: Long = 0L,
        type: SearchEntityType = SearchEntityType.SONG,
    ): SearchDocument =
        SearchDocument(
            canonicalId = id,
            type = type,
            title = title,
            subtitle = subtitle,
            secondaryText = secondary,
            source = source,
            affinityScore = affinity,
            lastInteractedEpochMs = lastInteracted,
        )

    @Test
    fun exactTitleOutranksPrefixAndContainsMatches() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    doc("exact", "Starlight"),
                    doc("prefix", "Starlight Express"),
                    doc("contains", "Dark Starlight Vibes"),
                    doc("tokenPrefix", "Starlight"),
                ),
            )

            val hits = engine.search("starlight", limit = 10)
            assertEquals(4, hits.size)
            assertEquals("exact", hits[0].doc.canonicalId)
            assertEquals(MatchField.TITLE, hits[0].matchField)
            // Contains matches still surface, below the exact/prefix tiers.
            val ids = hits.map { it.doc.canonicalId }
            assertTrue("contains" in ids)
            assertTrue(ids.indexOf("contains") > ids.indexOf("exact"))
        }

    @Test
    fun crossFieldCoverageBeatsSingleFieldPartialMatches() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    // Only the title covers one token of the query.
                    doc("partial", title = "Blinding", subtitle = "Unrelated Artist"),
                    // Title + subtitle together cover the full query.
                    doc("covered", title = "Blinding", subtitle = "The Weeknd"),
                    // Subtitle alone covers one token.
                    doc("subtitleOnly", title = "Random", subtitle = "Weeknd"),
                ),
            )

            val hits = engine.search("blinding weeknd", limit = 10)
            val ids = hits.map { it.doc.canonicalId }
            assertTrue("covered" in ids)
            if (ids.contains("covered") && ids.contains("partial")) {
                assertTrue(
                    ids.indexOf("covered") < ids.indexOf("partial"),
                    "full cross-field coverage must outrank a single-field partial match",
                )
            }
        }

    @Test
    fun recencyAndAffinityLiftEqualTextMatches() =
        runTest {
            val engine = InMemoryLocalSearchEngine(nowEpochMsProvider = { 100 * 86_400_000L })
            engine.upsertBatch(
                listOf(
                    // Equal affinity, never played: the coldest prior.
                    doc("cold", "Same Song", affinity = 0.5f, lastInteracted = 0L),
                    // Equal affinity, played 50 days ago.
                    doc("stale", "Same Song", affinity = 0.5f, lastInteracted = 50 * 86_400_000L),
                    // Equal affinity, played yesterday: the warmest prior.
                    doc("yesterday", "Same Song", affinity = 0.5f, lastInteracted = 99 * 86_400_000L),
                    // Played yesterday but barely liked: recency alone cannot
                    // rescue a weak affinity prior.
                    doc("lowAff", "Same Song", affinity = 0.05f, lastInteracted = 99 * 86_400_000L),
                ),
            )

            val ids = engine.search("same song", limit = 10).map { it.doc.canonicalId }
            assertEquals(listOf("yesterday", "stale", "cold", "lowAff"), ids)
        }

    @Test
    fun trustWeightsOrderIdenticalTextAcrossSources() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    doc("harvested", "Identical", source = CorpusSource.HARVESTED_CATALOG),
                    doc("taste", "Identical", source = CorpusSource.TASTE_CORE),
                    doc("library", "Identical", source = CorpusSource.LIBRARY),
                    doc("history", "Identical", source = CorpusSource.HISTORY),
                ),
            )

            val ids = engine.search("identical", limit = 10).map { it.doc.canonicalId }
            assertEquals(listOf("library", "taste", "history", "harvested"), ids)
        }

    @Test
    fun limitAndFilterSemanticsHoldForRankingAndRecall() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    doc("s1", "Echo One", type = SearchEntityType.SONG),
                    doc("s2", "Echo Two", type = SearchEntityType.SONG),
                    doc("s3", "Echo Three", type = SearchEntityType.SONG),
                    doc("a1", "Echo Artist", type = SearchEntityType.ARTIST),
                ),
            )

            assertEquals(4, engine.search("echo", limit = 10).size)
            assertEquals(2, engine.search("echo", limit = 2).size)
            // The filter applies before the limit cut, so tab filters are never starved.
            val artistOnly = engine.search("echo", limit = 1, filter = SearchEntityType.ARTIST)
            assertEquals(1, artistOnly.size)
            assertEquals("a1", artistOnly.first().doc.canonicalId)
            assertEquals(0, engine.search("echo", limit = 5, filter = SearchEntityType.PODCAST).size)
            // Non-positive limits return nothing, and noise-only queries recall nothing.
            assertEquals(0, engine.search("echo", limit = 0).size)
            assertEquals(0, engine.search("!!!", limit = 5).size)
            assertEquals(0, engine.search("", limit = 5).size)
        }

    @Test
    fun transposedQueriesFlagFuzzyHitsAndRankVerbatimPrefixesFirst() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    doc("correct", "Blinding Lights"),
                    doc("transposed", "Blidning Lights"),
                ),
            )

            // "blidning" is a transposition of "blinding":
            val hits = engine.search("blidning", limit = 10)
            assertEquals(2, hits.size)

            // The doc whose title verbatim-prefixes the misspelling wins and is not fuzzy…
            val verbatim = hits[0]
            assertEquals("transposed", verbatim.doc.canonicalId)
            assertFalse(verbatim.isFuzzyMatch)

            // …while the correctly-spelled doc is reached only through the bounded
            // Damerau-Levenshtein transposition and is flagged as a fuzzy match.
            val fuzzy = hits[1]
            assertEquals("correct", fuzzy.doc.canonicalId)
            assertTrue(fuzzy.isFuzzyMatch)
        }

    @Test
    fun writePathRejectsBlanksTruncatesFieldsAndRefreshesLru() =
        runTest {
            val engine = InMemoryLocalSearchEngine(maxTotalDocs = 2)
            engine.upsertBatch(
                listOf(
                    doc(id = "  ", title = "Blank id is dropped"),
                    doc(id = "b", title = "  "),
                    doc(
                        id = "long",
                        title = "T".repeat(300),
                        subtitle = "S".repeat(300),
                        secondary = "X".repeat(300),
                    ),
                ),
            )
            assertEquals(1, engine.stats.value.documentCount)
            val stored = engine.search("t".repeat(8), limit = 1).single()
            assertEquals(InMemoryLocalSearchEngine.MAX_FIELD_LENGTH, stored.doc.title.length)
            assertEquals(InMemoryLocalSearchEngine.MAX_FIELD_LENGTH, stored.doc.subtitle.length)
            assertEquals(InMemoryLocalSearchEngine.MAX_FIELD_LENGTH, stored.doc.secondaryText.length)

            // LRU touch: re-upserting the eldest doc keeps it alive past the cap.
            engine.upsertBatch(listOf(doc("long", title = "Truncated Title")))
            engine.upsertBatch(listOf(doc("other", title = "Unrelated Title")))
            engine.upsertBatch(listOf(doc("long", title = "Truncated Title")))
            engine.upsertBatch(listOf(doc("third", title = "Third Title")))
            // "long" was refreshed last, so the eviction must have taken "other"/"third",
            // never the refreshed "long".
            val stillThere = engine.search("truncated", limit = 5)
            assertTrue(stillThere.isNotEmpty(), "refreshed doc must survive LRU eviction")

            // Targeted removal takes documents out of recall.
            engine.removeIds(setOf("long"))
            assertEquals(0, engine.search("truncated", limit = 5).size)
        }
}
