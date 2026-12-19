package com.maxrave.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaStreamKeyTest {
    @Test
    fun videoAndAudioRoundTripCleanly() {
        val videoKey = MediaStreamKey.of("dQw4w9WgXcQ", isVideo = true)
        assertEquals("dQw4w9WgXcQ", videoKey.cleanId)
        assertTrue(videoKey.isVideo)
        assertEquals("${MERGING_DATA_TYPE.VIDEO}dQw4w9WgXcQ", videoKey.encodedKey)

        val parsedVideo = MediaStreamKey.parse(videoKey.encodedKey)
        assertEquals(videoKey, parsedVideo)

        val audioKey = MediaStreamKey.of("dQw4w9WgXcQ", isVideo = false)
        assertEquals("dQw4w9WgXcQ", audioKey.cleanId)
        assertFalse(audioKey.isVideo)
        assertEquals("dQw4w9WgXcQ", audioKey.encodedKey)

        val parsedAudio = MediaStreamKey.parse(audioKey.encodedKey)
        assertEquals(audioKey, parsedAudio)
    }

    @Test
    fun idContainingVideoSubstringIsNotMisparsedAsVideo() {
        val audioWithSubstring = MediaStreamKey.of("abVideocd12", isVideo = false)
        val parsed = MediaStreamKey.parse(audioWithSubstring.encodedKey)
        assertFalse(parsed.isVideo)
        assertEquals("abVideocd12", parsed.cleanId)
    }

    @Test
    fun stripsDuplicatePrefixAndRejectsBlankId() {
        val normalized = MediaStreamKey.of("${MERGING_DATA_TYPE.VIDEO}abc123", isVideo = false)
        assertEquals("abc123", normalized.cleanId)
        assertFalse(normalized.isVideo)

        assertFailsWith<IllegalArgumentException> {
            MediaStreamKey.of("", isVideo = false)
        }
        assertFailsWith<IllegalArgumentException> {
            MediaStreamKey.of(MERGING_DATA_TYPE.VIDEO, isVideo = true)
        }
    }
}
