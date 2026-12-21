package com.maxrave.media3.video

import androidx.media3.common.C
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompanionVideoLoadErrorHandlingPolicyTest {
    private val policy = CompanionVideoLoadErrorHandlingPolicy()

    @Test
    fun terminalClientRejectionCodesFailFastWithTimeUnset() {
        for (code in listOf(403, 404, 410, 416)) {
            assertTrue(CompanionVideoLoadErrorHandlingPolicy.isTerminalClientRejection(code))
            assertEquals(C.TIME_UNSET, CompanionVideoLoadErrorHandlingPolicy.resolveRetryDelayMs(code))
        }
    }

    @Test
    fun transientServerErrorsRemainRetryable() {
        for (code in listOf(500, 502, 503, 504, 429)) {
            assertFalse(CompanionVideoLoadErrorHandlingPolicy.isTerminalClientRejection(code))
            assertNull(CompanionVideoLoadErrorHandlingPolicy.resolveRetryDelayMs(code))
        }
        assertEquals(
            CompanionVideoLoadErrorHandlingPolicy.MAX_TRANSIENT_RETRIES,
            policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA),
        )
    }
}