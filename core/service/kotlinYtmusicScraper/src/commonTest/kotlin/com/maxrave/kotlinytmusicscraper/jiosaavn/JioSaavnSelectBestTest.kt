package com.maxrave.kotlinytmusicscraper.jiosaavn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JioSaavnSelectBestTest {
    @Test
    fun rewritesTo320WhenCatalogueSupportsIt() {
        val stream = selectBestSaavnStream("https://aac.saavncdn.com/1/abc_96.mp4", supports320 = true)
        assertEquals("https://aac.saavncdn.com/1/abc_320.mp4", stream?.url)
        assertEquals(320, stream?.kbps)
    }

    @Test
    fun keepsOfferedBitrateWhenCatalogueSaysNo320() {
        val stream = selectBestSaavnStream("https://aac.saavncdn.com/1/abc_96.mp4", supports320 = false)
        assertEquals("https://aac.saavncdn.com/1/abc_96.mp4", stream?.url)
        assertEquals(96, stream?.kbps)
    }

    @Test
    fun preservesQueryAndFragment() {
        val withQuery = selectBestSaavnStream("https://aac.saavncdn.com/1/abc_160.aac?auth=1", supports320 = true)
        assertEquals("https://aac.saavncdn.com/1/abc_320.aac?auth=1", withQuery?.url)
        val withFragment = selectBestSaavnStream("https://aac.saavncdn.com/1/abc_48.mp3#x", supports320 = true)
        assertEquals("https://aac.saavncdn.com/1/abc_320.mp3#x", withFragment?.url)
        assertEquals(320, withFragment?.kbps)
    }

    @Test
    fun extensionCaseIsPreserved() {
        val stream = selectBestSaavnStream("https://aac.saavncdn.com/1/abc_96.MP4", supports320 = true)
        assertEquals("https://aac.saavncdn.com/1/abc_320.MP4", stream?.url)
    }

    @Test
    fun unrecognisedRenditionIsNeverLabelled320() {
        val stream = selectBestSaavnStream("https://aac.saavncdn.com/1/abc.mp4", supports320 = true)
        assertEquals("https://aac.saavncdn.com/1/abc.mp4", stream?.url)
        assertNull(stream?.kbps)
    }

    @Test
    fun blankUrlIsNull() {
        assertNull(selectBestSaavnStream("", supports320 = true))
        assertNull(selectBestSaavnStream("   ", supports320 = true))
    }

    @Test
    fun explicitRowsSortFirstStably() {
        val clean = RawSongItem(id = "clean", explicitContent = "0")
        val explicitOne = RawSongItem(id = "exp1", explicitContent = "1")
        val explicitTwo = RawSongItem(id = "exp2", explicitContent = "true")
        val ordered = prioritizeExplicit(listOf(clean, explicitOne, explicitTwo))
        assertEquals(listOf("exp1", "exp2", "clean"), ordered.map { it.id })
    }
}