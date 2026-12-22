package com.maxrave.kotlinytmusicscraper.extractor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class VisitorDataSessionTest {
    @Test
    fun coalescesConcurrentColdCallsOntoSingleFetch() =
        runTest {
            var fetchCount = 0
            val gate = CompletableDeferred<Unit>()
            val session =
                DefaultVisitorDataSession(
                    initialVisitorData = { null },
                    fetcher = {
                        fetchCount++
                        gate.await()
                        "Cgt_test_visitor_data"
                    },
                )

            val calls =
                List(4) {
                    async { session.ensureVisitorData() }
                }
            testScheduler.runCurrent()
            gate.complete(Unit)
            val results = calls.awaitAll()

            assertEquals(1, fetchCount)
            assertEquals(List(4) { "Cgt_test_visitor_data" }, results)
        }

    @Test
    fun invalidateClearsOnlyMatchingStaleValue() =
        runTest {
            var fetchCount = 0
            val session =
                DefaultVisitorDataSession(
                    initialVisitorData = { "v1" },
                    fetcher = {
                        fetchCount++
                        "v2"
                    },
                )

            session.invalidate("other")
            assertEquals("v1", session.ensureVisitorData())
            assertEquals(0, fetchCount)

            session.invalidate("v1")
            assertEquals("v2", session.ensureVisitorData())
            assertEquals(1, fetchCount)
        }

    @Test
    fun degradesToEmptyAndRetriesAfterTransientError() =
        runTest {
            var attempts = 0
            val session =
                DefaultVisitorDataSession(
                    initialVisitorData = { "" },
                    fetcher = {
                        attempts++
                        if (attempts == 1) error("network down")
                        "recovered_visitor_data"
                    },
                )

            assertEquals("", session.ensureVisitorData())
            assertEquals("recovered_visitor_data", session.ensureVisitorData())
            assertEquals(2, attempts)
        }

    @Test
    fun invokesOnVisitorDataUpdatedWithTrimmedFetchedValue() =
        runTest {
            val updates = mutableListOf<String>()
            val session =
                DefaultVisitorDataSession(
                    initialVisitorData = { null },
                    fetcher = { "  Cgt_synced_visitor  " },
                    onVisitorDataUpdated = { updates += it },
                )

            assertEquals("Cgt_synced_visitor", session.ensureVisitorData())
            assertEquals("Cgt_synced_visitor", session.ensureVisitorData())
            assertEquals(listOf("Cgt_synced_visitor"), updates)
        }
}
