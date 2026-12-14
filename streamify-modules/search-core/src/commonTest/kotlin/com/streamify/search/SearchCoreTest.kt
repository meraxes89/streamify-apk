package com.streamify.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class SearchCoreTest {
    @Test
    fun normalizerStripsNoiseAndFoldsDiacritics() {
        assertEquals(
            "blinding lights",
            SearchNormalizer.normalize("Blinding Lights [Official Music Video] (4K Remastered)"),
        )
        assertEquals("beyonce", SearchNormalizer.normalize("Beyoncé"))
        assertEquals("sigur ros", SearchNormalizer.normalize("Sigur Rós"))
        assertEquals("simon and garfunkel", SearchNormalizer.normalize("Simon & Garfunkel"))
    }

    @Test
    fun normalizerExtractsAcronymsAndBigramsForCjk() {
        val tokens = SearchNormalizer.tokenize(SearchNormalizer.normalize("Red Hot Chili Peppers"))
        assertEquals("rhcp", SearchNormalizer.extractAcronym(tokens))

        val cjk = SearchNormalizer.normalize("夜に駆ける")
        assertTrue(SearchNormalizer.isNonSpacedScript(cjk))
        assertTrue(SearchNormalizer.extractNGramKeys(cjk).isNotEmpty())
    }

    @Test
    fun damerauLevenshteinHandlesTranspositionsAndBounds() {
        assertEquals(1, DamerauLevenshtein.boundedDistance("arijt", "arijit", 1))
        assertEquals(1, DamerauLevenshtein.boundedDistance("biilie", "billie", 1))
        assertEquals(2, DamerauLevenshtein.boundedDistance("wknd", "weeknd", 2))
        assertEquals(-1, DamerauLevenshtein.boundedDistance("abcdef", "xyz", 2))
    }

    @Test
    fun searchSupportsTyposDiacriticsAcronymsAndCjk() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    SearchDocument("v1", SearchEntityType.SONG, "Blinding Lights", "The Weeknd", "After Hours", CorpusSource.LIBRARY),
                    SearchDocument("v2", SearchEntityType.ARTIST, "Beyoncé", "Artist", "", CorpusSource.TASTE_CORE),
                    SearchDocument("v3", SearchEntityType.ARTIST, "Red Hot Chili Peppers", "Artist", "", CorpusSource.LIBRARY),
                    SearchDocument("v4", SearchEntityType.SONG, "Bad Guy", "Billie Eilish", "When We All Fall Asleep", CorpusSource.LIBRARY),
                    SearchDocument("v5", SearchEntityType.SONG, "夜に駆ける", "YOASOBI", "THE BOOK", CorpusSource.HARVESTED_CATALOG),
                ),
            )

            // Typo / transposition
            val wknd = engine.search("the weeknd")
            assertEquals("v1", wknd.firstOrNull()?.doc?.canonicalId)

            val typoBillie = engine.search("biilie eilish")
            assertEquals("v4", typoBillie.firstOrNull()?.doc?.canonicalId)
            assertTrue(typoBillie.first().isFuzzyMatch)

            // Diacritics
            val beyonce = engine.search("beyonce")
            assertEquals("v2", beyonce.firstOrNull()?.doc?.canonicalId)

            // Acronym (2-char / 4-char)
            val rhcp = engine.search("rhcp")
            assertEquals("v3", rhcp.firstOrNull()?.doc?.canonicalId)
            assertEquals(MatchField.ACRONYM, rhcp.first().matchField)

            // CJK non-spaced script
            val yoasobi = engine.search("夜に駆")
            assertEquals("v5", yoasobi.firstOrNull()?.doc?.canonicalId)
        }

    @Test
    fun librarySourceOutranksHarvestedCatalogAndFiltersWork() =
        runTest {
            val engine = InMemoryLocalSearchEngine()
            engine.upsertBatch(
                listOf(
                    SearchDocument("h1", SearchEntityType.SONG, "Starboy", "The Weeknd", "", CorpusSource.HARVESTED_CATALOG),
                    SearchDocument("l1", SearchEntityType.SONG, "Starboy", "The Weeknd", "", CorpusSource.LIBRARY),
                    SearchDocument("a1", SearchEntityType.ARTIST, "Starboy Collective", "Artist", "", CorpusSource.TASTE_CORE),
                ),
            )

            val allHits = engine.search("starboy")
            assertEquals("l1", allHits.first().doc.canonicalId)

            val artistOnly = engine.search("starboy", filter = SearchEntityType.ARTIST)
            assertEquals(1, artistOnly.size)
            assertEquals("a1", artistOnly.first().doc.canonicalId)
        }

    @Test
    fun capsEnforcedAndClearSourceRemovesOnlyTargetSource() =
        runTest {
            val engine = InMemoryLocalSearchEngine(maxTotalDocs = 10, maxHarvestedDocs = 4)
            val harvested =
                (1..6).map { idx ->
                    SearchDocument("h$idx", SearchEntityType.SONG, "Track $idx", "Artist $idx", "", CorpusSource.HARVESTED_CATALOG)
                }
            val library =
                listOf(
                    SearchDocument("lib1", SearchEntityType.SONG, "Saved Song", "Saved Artist", "", CorpusSource.LIBRARY),
                )
            engine.upsertBatch(harvested + library)

            assertEquals(5, engine.stats.value.documentCount)
            assertEquals(2, engine.stats.value.evictedHarvestedCount)

            engine.clearSource(CorpusSource.HARVESTED_CATALOG)
            assertEquals(1, engine.stats.value.documentCount)
            assertEquals(
                "lib1",
                engine
                    .search("saved")
                    .first()
                    .doc.canonicalId,
            )
        }

    @Test
    fun benchmarkTwentyThousandDocsStaysFast() =
        runTest {
            // #625: the corpus below is 18k harvested + 2k library docs, over the
            // DEFAULT_MAX_HARVESTED_DOCS cap of 12k — the default engine would evict
            // 6k of it (this suite only started gating CI with Phase 7, which is how
            // the stale count assertion slipped through). Lift the caps so the
            // benchmark indexes the full corpus it times against.
            val engine = InMemoryLocalSearchEngine(maxTotalDocs = 25_000, maxHarvestedDocs = 20_000)
            val docs =
                (0 until 20_000).map { i ->
                    SearchDocument(
                        canonicalId = "id_$i",
                        type = if (i % 5 == 0) SearchEntityType.ARTIST else SearchEntityType.SONG,
                        title = "Track Title $i Midnight Echo",
                        subtitle = "Artist Name ${i % 500}",
                        secondaryText = "Album ${i % 1000}",
                        source = if (i < 2_000) CorpusSource.LIBRARY else CorpusSource.HARVESTED_CATALOG,
                        affinityScore = (i % 100) / 100f,
                    )
                }
            engine.upsertBatch(docs)
            assertEquals(20_000, engine.stats.value.documentCount)

            // Warm up once before timing to avoid cold-JIT spikes on loaded CI runners.
            engine.search("midnight", limit = 5)

            val mark = TimeSource.Monotonic.markNow()
            val hits = engine.search("midnght echo 42", limit = 20)
            val elapsedMs = mark.elapsedNow().inWholeMilliseconds
            assertTrue(hits.isNotEmpty())
            assertTrue(elapsedMs < 250, "Expected fast local query, took ${elapsedMs}ms")
        }
}