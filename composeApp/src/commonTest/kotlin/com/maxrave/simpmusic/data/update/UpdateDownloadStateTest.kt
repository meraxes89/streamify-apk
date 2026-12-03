package com.maxrave.simpmusic.data.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateDownloadStateTest {
    @Test
    fun truncatedStreamIsNotMarkedComplete() {
        assertFalse(isDownloadComplete(downloadedBytes = 10_485_760L, totalBytes = 22_375_433L))
        assertFalse(isDownloadComplete(downloadedBytes = 0L, totalBytes = 22_375_433L))
    }

    @Test
    fun exactOrUnknownTotalLengthIsComplete() {
        assertTrue(isDownloadComplete(downloadedBytes = 22_375_433L, totalBytes = 22_375_433L))
        assertTrue(isDownloadComplete(downloadedBytes = 1_024L, totalBytes = -1L))
        assertTrue(isDownloadComplete(downloadedBytes = 1_024L, totalBytes = 0L))
    }

    @Test
    fun downloadingProgressClampsBetweenZeroAndOne() {
        assertEquals(0f, UpdateDownloadState.Downloading(512L, -1L).progress)
        assertEquals(0.5f, UpdateDownloadState.Downloading(500L, 1_000L).progress)
        assertEquals(1f, UpdateDownloadState.Downloading(1_500L, 1_000L).progress)
    }
}
