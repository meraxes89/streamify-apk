package com.maxrave.media3.service.mediasourcefactory

import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.MediaStreamKey
import com.maxrave.common.MediaVersion
import com.maxrave.common.StreamLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MergingMediaSourceFactoryTest {
    @Test
    fun shouldMergeVideoRespectsExplicitVersionAndReachability() {
        assertTrue(
            MergingMediaSourceFactory.shouldMergeVideo(
                requestedVersion = MediaVersion.AUDIO_VIDEO,
                isVideoUnreachable = false,
            ),
        )
        assertFalse(
            MergingMediaSourceFactory.shouldMergeVideo(
                requestedVersion = MediaVersion.AUDIO_VIDEO,
                isVideoUnreachable = true,
            ),
        )
        assertFalse(
            MergingMediaSourceFactory.shouldMergeVideo(
                requestedVersion = MediaVersion.AUDIO_ONLY,
                isVideoUnreachable = false,
            ),
        )
    }

    @Test
    fun audioAndVideoLegsShareCanonicalIdAndAudioMatchesAudioOnlyCacheKey() {
        val trackId = "dQw4w9WgXcQ"
        val audioOnlyKey = MediaStreamKey.forLeg(trackId, StreamLeg.AUDIO)
        val mergedAudioKey = MediaStreamKey.forLeg("${MERGING_DATA_TYPE.VIDEO}$trackId", StreamLeg.AUDIO)
        val mergedVideoKey = MediaStreamKey.forLeg(mergedAudioKey.streamUri, StreamLeg.VIDEO)

        assertEquals(trackId, audioOnlyKey.cleanId)
        assertEquals(trackId, mergedAudioKey.cleanId)
        assertEquals(trackId, mergedVideoKey.cleanId)

        // Instant audio cache hit on audio <-> video toggle (legacy-compatible key).
        assertEquals(audioOnlyKey.cacheKey, mergedAudioKey.cacheKey)
        assertEquals(trackId, mergedAudioKey.cacheKey)

        // Video leg keeps legacy "Video<id>" cache key while carrying typed URI intent.
        assertEquals("${MERGING_DATA_TYPE.VIDEO}$trackId", mergedVideoKey.cacheKey)
        assertEquals("streamify://media/audio/$trackId", mergedAudioKey.streamUri)
        assertEquals("streamify://media/video/$trackId", mergedVideoKey.streamUri)
    }
}
