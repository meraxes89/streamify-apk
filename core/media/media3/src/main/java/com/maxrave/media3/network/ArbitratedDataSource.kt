package com.maxrave.media3.network

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.domain.data.model.network.TrafficClass
import java.io.IOException

/**
 * Media3 [DataSource] wrapper that enforces byte-level pacing for non-exempt
 * background traffic ([TrafficClass.P3_PRECACHE], [TrafficClass.P4_BACKGROUND]).
 *
 * Exempt classes ([TrafficClass.P0_ACTIVE_MEDIA], [TrafficClass.P0_SAAVN_SEARCH],
 * [TrafficClass.P1_TRANSITION_MEDIA]) execute as a zero-overhead passthrough —
 * only recording byte telemetry.
 */
@UnstableApi
class ArbitratedDataSource(
    private val delegate: DataSource,
    private val trafficClass: TrafficClass,
    private val arbitrator: NetworkArbitrator,
    private val pauseSleepMs: Long = DEFAULT_PAUSE_SLEEP_MS,
    private val maxPauseWaitMs: Long = DEFAULT_MAX_PAUSE_WAIT_MS,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long = delegate.open(dataSpec)

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length <= 0) return 0
        if (trafficClass.isExemptFromThrottling) {
            val read = delegate.read(buffer, offset, length)
            if (read > 0) arbitrator.recordBytes(trafficClass, read.toLong())
            return read
        }

        var waitedMs = 0L
        var allowance = arbitrator.pacedByteAllowance(trafficClass, length)
        while (allowance <= 0 && waitedMs < maxPauseWaitMs) {
            try {
                Thread.sleep(pauseSleepMs)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Arbitrated read interrupted while paused", interrupted)
            }
            waitedMs += pauseSleepMs
            allowance = arbitrator.pacedByteAllowance(trafficClass, length)
        }
        val cappedLength = if (allowance > 0) allowance.coerceAtMost(length) else return C.RESULT_END_OF_INPUT
        val read = delegate.read(buffer, offset, cappedLength)
        if (read > 0) arbitrator.recordBytes(trafficClass, read.toLong())
        return read
    }

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        delegate.close()
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val trafficClass: TrafficClass,
        private val arbitrator: NetworkArbitrator,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ArbitratedDataSource(
                delegate = upstream.createDataSource(),
                trafficClass = trafficClass,
                arbitrator = arbitrator,
            )
    }

    companion object {
        const val DEFAULT_PAUSE_SLEEP_MS = 40L
        const val DEFAULT_MAX_PAUSE_WAIT_MS = 10_000L
    }
}
