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
        assertEquals(StreamLeg.VIDEO, videoKey.leg)
        assertEquals("streamify://media/video/dQw4w9WgXcQ", videoKey.streamUri)
        assertEquals("${MERGING_DATA_TYPE.VIDEO}dQw4w9WgXcQ", videoKey.cacheKey)
        assertEquals("${MERGING_DATA_TYPE.VIDEO}dQw4w9WgXcQ", videoKey.encodedKey)

        assertEquals(videoKey, MediaStreamKey.parse(videoKey.encodedKey))
        assertEquals(videoKey, MediaStreamKey.parse(videoKey.streamUri))

        val audioKey = MediaStreamKey.of("dQw4w9WgXcQ", isVideo = false)
        assertEquals("dQw4w9WgXcQ", audioKey.cleanId)
        assertFalse(audioKey.isVideo)
        assertEquals(StreamLeg.AUDIO, audioKey.leg)
        assertEquals("streamify://media/audio/dQw4w9WgXcQ", audioKey.streamUri)
        assertEquals("dQw4w9WgXcQ", audioKey.cacheKey)
        assertEquals("dQw4w9WgXcQ", audioKey.encodedKey)

        assertEquals(audioKey, MediaStreamKey.parse(audioKey.encodedKey))
        assertEquals(audioKey, MediaStreamKey.parse(audioKey.streamUri))
    }

    @Test
    fun idContainingVideoSubstringIsNotMisparsedAsVideo() {
        val audioWithSubstring = MediaStreamKey.of("abVideocd12", isVideo = false)
        val parsed = MediaStreamKey.parse(audioWithSubstring.encodedKey)
        assertFalse(parsed.isVideo)
        assertEquals("abVideocd12", parsed.cleanId)
        assertEquals(StreamLeg.AUDIO, parsed.leg)
    }

    @Test
    fun forLegAlwaysProducesCanonicalIdAndDistinctUris() {
        val audio = MediaStreamKey.forLeg("${MERGING_DATA_TYPE.VIDEO}abc123", StreamLeg.AUDIO)
        val video = MediaStreamKey.forLeg("streamify://media/audio/abc123", StreamLeg.VIDEO)

        assertEquals("abc123", audio.cleanId)
        assertEquals("abc123", video.cleanId)
        assertEquals("streamify://media/audio/abc123", audio.streamUri)
        assertEquals("streamify://media/video/abc123", video.streamUri)
        assertEquals("abc123", audio.cacheKey)
        assertEquals("${MERGING_DATA_TYPE.VIDEO}abc123", video.cacheKey)
        assertTrue(MediaStreamKey.isTypedStreamUri(audio.streamUri))
        assertTrue(MediaStreamKey.isTypedStreamUri(video.streamUri))
        assertFalse(MediaStreamKey.isTypedStreamUri("abc123"))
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
        assertFailsWith<IllegalArgumentException> {
            MediaStreamKey.parse("streamify://media/video/")
        }
    }
}
