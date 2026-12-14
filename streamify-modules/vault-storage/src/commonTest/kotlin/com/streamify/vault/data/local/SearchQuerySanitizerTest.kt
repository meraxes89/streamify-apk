package com.streamify.vault.data.local

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SearchQuerySanitizerTest {
    @Test
    fun punctuationInFilenameProducesSafePrefixMatchExpression() {
        val expr = VaultCatalogRepositoryImpl.toFts5MatchQuery("my-song_01.mp3")
        assertEquals("\"my\"* \"song_01\"* \"mp3\"*", expr)
    }

    @Test
    fun symbolsOnlyOrBlankReturnsNull() {
        assertNull(VaultCatalogRepositoryImpl.toFts5MatchQuery("   "))
        assertNull(VaultCatalogRepositoryImpl.toFts5MatchQuery("---...///"))
    }
}