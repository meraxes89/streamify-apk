package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.UpgradeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single-flight registry for Saavn upgrade attempts (#557): at most one in-flight
 * attempt per videoId, launched on a detached application scope so a caller joining
 * with a blocking budget can time out (or be interrupted on skip) without cancelling
 * the attempt's database writes. Entries clear themselves on every settlement —
 * success, failure or cancellation — so a later call always starts fresh. A settled
 * entry is treated as absent and replaced synchronously (#565), so "starts fresh"
 * holds even while the cleanup coroutine is still queued behind IO work; the
 * cleanup's identity guard keeps it from evicting the replacement. Concurrent
 * joiners share the leader's result, including the gate inputs its block captured
 * (online state, preferences, row snapshot) — leader-wins is deliberate.
 */
internal class SingleFlightUpgrades {
    private val mutex = Mutex()
    private val inFlight = mutableMapOf<String, Deferred<UpgradeResult>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun execute(
        videoId: String,
        block: suspend () -> UpgradeResult,
    ): Deferred<UpgradeResult> =
        mutex.withLock {
            // Settled entries are absent for every later call (#565): replacing here,
            // under the mutex, makes a post-settlement call start fresh immediately
            // instead of rejoining the completed deferred with stale gate state.
            inFlight[videoId]?.takeIf { !it.isCompleted }?.let { return@withLock it }
            val deferred =
                scope.async {
                    try {
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The attempt classifies and stamps its own failures before
                        // returning; anything reaching here is an unclassified resolve
                        // failure, handed to joiners as a transient keep.
                        UpgradeResult.KeptYouTube(SaavnAttemptOutcome.TRANSIENT_ERROR)
                    }
                }
            inFlight[videoId] = deferred
            deferred.invokeOnCompletion {
                scope.launch {
                    mutex.withLock {
                        if (inFlight[videoId] === deferred) {
                            inFlight.remove(videoId)
                        }
                    }
                }
            }
            deferred
        }
}
