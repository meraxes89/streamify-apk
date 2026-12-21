package com.maxrave.media3.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompanionVideoLoadErrorHandlingPolicyTest {
    private val policy = CompanionVideoLoadErrorHandlingPolicy()

    private fun loadErrorInfo(exception: IOException): LoadErrorHandlingPolicy.LoadErrorInfo {
        val dataSpec = DataSpec.Builder().setUri(Uri.parse("https://example.googlevideo.com/videoplayback")).build()
        val loadEvent = LoadEventInfo(1L, dataSpec, 0L)
        val mediaLoadData = MediaLoadData(C.DATA_TYPE_MEDIA)
        return LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, mediaLoadData, exception, 1)
    }

    private fun httpError(code: Int): HttpDataSource.InvalidResponseCodeException {
        val dataSpec = DataSpec.Builder().setUri(Uri.parse("https://example.googlevideo.com/videoplayback")).build()
        return HttpDataSource.InvalidResponseCodeException(code, "HTTP $code", null, emptyMap(), dataSpec, ByteArray(0))
    }

    @Test
    fun terminalClientRejectionCodesFailFastWithTimeUnset() {
        for (code in listOf(403, 404, 410, 416)) {
            assertTrue(CompanionVideoLoadErrorHandlingPolicy.isTerminalClientRejection(code))
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(loadErrorInfo(httpError(code))))
        }
    }

    @Test
    fun transientServerErrorsRemainRetryable() {
        assertFalse(CompanionVideoLoadErrorHandlingPolicy.isTerminalClientRejection(503))
        val delayMs = policy.getRetryDelayMsFor(loadErrorInfo(httpError(503)))
        assertTrue(delayMs >= 0L && delayMs != C.TIME_UNSET)
    }
}