package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnAttemptOutcome
import com.maxrave.domain.repository.UpgradeResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class SingleFlightUpgradesTest {

    @Test
    fun concurrentCallsForSameVideoShareOneExecution() =
        runBlocking {
            val calls = AtomicInteger(0)
            val singleFlight = SingleFlightUpgrades()
            val block: suspend () -> UpgradeResult = {
                calls.incrementAndGet()
                delay(100)
                UpgradeResult.KeptYouTube(SaavnAttemptOutcome.NO_MATCH)
            }

            val results =
                listOf(
                    async { singleFlight.execute("video-a", block).await() },
                    async { singleFlight.execute("video-a", block).await() },
                    async { singleFlight.execute("video-a", block).await() },
                ).awaitAll()

            assertEquals(1, calls.get())
            assertEquals(1, results.toSet().size)
        }

    @Test
    fun differentVideosRunIndependentlyAndEntryClearsAfterCompletion() =
        runBlocking {
            val calls = AtomicInteger(0)
            val singleFlight = SingleFlightUpgrades()
            val block: suspend () -> UpgradeResult = {
                calls.incrementAndGet()
                UpgradeResult.SaavnWon("https://saavncdn.example/audio", 320)
            }

            singleFlight.execute("video-a", block).await()
            singleFlight.execute("video-b", block).await()
            assertEquals(2, calls.get())

            // #565: no sleep — a settled entry is replaced synchronously, so the
            // very next call starts fresh without waiting for the async cleanup.
            singleFlight.execute("video-a", block).await()
            assertEquals(3, calls.get())
        }

    @Test
    fun callAfterSettlementStartsFreshWithNewResult() =
        runBlocking {
            val calls = AtomicInteger(0)
            val singleFlight = SingleFlightUpgrades()
            val block: suspend () -> UpgradeResult = {
                val n = calls.incrementAndGet()
                UpgradeResult.SaavnWon("https://saavncdn.example/audio-$n", 320)
            }

            val results =
                listOf(
                    singleFlight.execute("video-a", block).await(),
                    singleFlight.execute("video-a", block).await(),
                    singleFlight.execute("video-a", block).await(),
                )

            // Every sequential call ran the block again and got its own result —
            // none of them rejoined a completed deferred with a stale outcome.
            assertEquals(3, calls.get())
            assertEquals(3, results.toSet().size)
        }
}