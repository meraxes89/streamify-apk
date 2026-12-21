package com.maxrave.media3.video

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Fails immediately (`C.TIME_UNSET`) on terminal client-bound HTTP errors (`403`, `404`, `410`,
 * `416`) so `VideoCompanionEngine` rotates InnerTube clients in milliseconds instead of burning
 * ExoPlayer's default exponential retry backoff inside the switch watchdog budget.
 */
@UnstableApi
class CompanionVideoLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val httpError = loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException
        if (httpError != null && isTerminalClientRejection(httpError.responseCode)) {
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = MAX_TRANSIENT_RETRIES

    companion object {
        const val MAX_TRANSIENT_RETRIES = 1

        fun isTerminalClientRejection(responseCode: Int): Boolean =
            responseCode == 403 || responseCode == 404 || responseCode == 410 || responseCode == 416
    }
}