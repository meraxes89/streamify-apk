package com.streamify.playback.contract

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S12 Phase 1A broker engine pins (issue #648): two-phase
 * [StreamPlanEvent] emission, [ResolutionOrigin] stamp routing, and
 * same-key 403 URL refresh — all driven by fakes, no repository types.
 */
class StreamResolutionBrokerTest {
    private fun youTubeLease(mediaId: String = "track-1"): StreamLease =
        StreamLease(
            epoch = EpochId.INITIAL,
            mediaId = mediaId,
            contentKey = ContentKeys.youTube(mediaId, itag = 251),
            uri = "https://example.com/yt.webm",
            format = AudioFormatDescriptor(mimeType = "audio/webm", bitrateBps = 160_000),
        )

    private fun saavnLease(mediaId: String = "track-1"): StreamLease =
        StreamLease(
            epoch = EpochId.INITIAL,
            mediaId = mediaId,
            contentKey = ContentKeys.saavn(mediaId, bitrateBps = 320_000),
            uri = "https://example.com/saavn.mp4",
            format = AudioFormatDescriptor(mimeType = "audio/mp4", bitrateBps = 320_000),
        )

    /** Scriptable source: fixed outcomes per port, recording every call. */
    private class FakeSource : StreamResolutionSource {
        var initialOutcome: StreamCandidateOutcome = StreamCandidateOutcome.Missed("unscripted", isTransient = false)
        var upgradeOutcome: StreamCandidateOutcome? = null
        var refreshOutcome: String? = null
        var refreshError: Exception? = null
        var initialDelayMs: Long = 0L
        var upgradeDelayMs: Long = 0L
        var initialOrigin: ResolutionOrigin? = null
            private set
        var upgradeOrigin: ResolutionOrigin? = null
            private set
        var refreshCalls: List<Pair<ContentKey, String>> = emptyList()
            private set

        override suspend fun initialLease(
            mediaId: String,
            origin: ResolutionOrigin,
        ): StreamCandidateOutcome {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            initialOrigin = origin
            return initialOutcome
        }

        override suspend fun upgradeCandidate(
            mediaId: String,
            origin: ResolutionOrigin,
        ): StreamCandidateOutcome {
            if (upgradeDelayMs > 0L) delay(upgradeDelayMs)
            upgradeOrigin = origin
            return upgradeOutcome
                ?: StreamCandidateOutcome.Missed("no candidate", isTransient = false)
        }

        override suspend fun refreshExpiredUrl(
            contentKey: ContentKey,
            failedUri: String,
        ): String? {
            refreshCalls += contentKey to failedUri
            refreshError?.let { throw it }
            return refreshOutcome
        }
    }

    private class RecordingMissPolicy : ResolutionMissPolicy {
        val misses = mutableListOf<Triple<String, ResolutionOrigin, Boolean>>()

        override fun onResolutionMiss(
            mediaId: String,
            origin: ResolutionOrigin,
            isTransient: Boolean,
        ) {
            misses += Triple(mediaId, origin, isTransient)
        }
    }

    @Test
    fun warmHitThenAsyncUpgradeEmitsTwoPhaseEvents() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease())
            source.upgradeOutcome = StreamCandidateOutcome.Won(saavnLease())
            val policy = RecordingMissPolicy()
            val broker = DefaultStreamResolutionBroker(source, missPolicy = policy)
            val epoch = EpochId(12L)

            val events = broker.resolve("track-1", epoch, ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(2, events.size)
            val initial = assertIs<StreamPlanEvent.InitialLease>(events[0])
            assertEquals(ContentKeys.youTube("track-1", 251), initial.lease.contentKey)
            assertEquals(epoch, initial.epoch)
            assertEquals("track-1", initial.mediaId)
            val upgrade = assertIs<StreamPlanEvent.UpgradeCandidateLease>(events[1])
            assertEquals(ContentKeys.saavn("track-1", 320_000), upgrade.lease.contentKey)
            assertEquals(epoch, upgrade.epoch)
            assertEquals("track-1", upgrade.mediaId)
            assertEquals(emptyList(), policy.misses)
        }

    @Test
    fun coldBoundedGraceWinnerEmitsInitialLeaseWithoutUpgrade() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease())
            source.upgradeOutcome = StreamCandidateOutcome.Missed("race settled without a win", isTransient = false)
            val broker = DefaultStreamResolutionBroker(source)

            val events = broker.resolve("track-1", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(1, events.size)
            assertIs<StreamPlanEvent.InitialLease>(events[0])
        }

    @Test
    fun terminalMissEmitsResolutionFailedAndStampsPolicyOnce() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Missed("catalogue miss", isTransient = false)
            val policy = RecordingMissPolicy()
            val broker = DefaultStreamResolutionBroker(source, missPolicy = policy)

            val events = broker.resolve("track-1", EpochId(1L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(1, events.size)
            val failed = assertIs<StreamPlanEvent.ResolutionFailed>(events[0])
            assertEquals("catalogue miss", failed.reason)
            assertEquals(false, failed.isTransient)
            assertEquals(listOf(Triple("track-1", ResolutionOrigin.FOREGROUND_PLAY, false)), policy.misses)
        }

    @Test
    fun initialBudgetExpiryIsATransientFailure() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Missed("unreachable", isTransient = false)
            // The source races past the broker's 100ms virtual budget.
            source.initialDelayMs = 60_000L
            val policy = RecordingMissPolicy()
            val broker = DefaultStreamResolutionBroker(source, initialBudgetMs = 100L, missPolicy = policy)

            val events = broker.resolve("track-1", EpochId(2L), ResolutionOrigin.NEXT_PREFETCH).toList()

            assertEquals(1, events.size)
            val failed = assertIs<StreamPlanEvent.ResolutionFailed>(events[0])
            assertTrue(failed.isTransient)
            assertEquals(listOf(Triple("track-1", ResolutionOrigin.NEXT_PREFETCH, true)), policy.misses)
        }

    @Test
    fun upgradeFailureAfterInitialLeaseIsNotAResolutionFailure() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease())
            source.upgradeOutcome = StreamCandidateOutcome.Missed("transient network error", isTransient = true)
            val policy = RecordingMissPolicy()
            val broker = DefaultStreamResolutionBroker(source, missPolicy = policy)

            val events = broker.resolve("track-1", EpochId(1L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(1, events.size)
            assertIs<StreamPlanEvent.InitialLease>(events[0])
            // The stream keeps playing: a failed upgrade never stamps a miss.
            assertEquals(emptyList(), policy.misses)
        }

    @Test
    fun sameKeyOrLowerBitrateCandidateIsNotAnUpgrade() =
        runTest {
            val initial = youTubeLease()
            val sameKey =
                initial.copy(
                    uri = "https://example.com/yt-refreshed.webm",
                    expiresAtMs = 1L,
                )
            val lowerBitrate =
                saavnLease().copy(format = AudioFormatDescriptor(mimeType = "audio/mp4", bitrateBps = 96_000))
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(initial)
            val broker = DefaultStreamResolutionBroker(source)

            source.upgradeOutcome = StreamCandidateOutcome.Won(sameKey)
            val sameKeyEvents = broker.resolve("track-1", EpochId(1L), ResolutionOrigin.FOREGROUND_PLAY).toList()
            assertEquals(1, sameKeyEvents.size)

            source.upgradeOutcome = StreamCandidateOutcome.Won(lowerBitrate)
            val lowerEvents = broker.resolve("track-1", EpochId(1L), ResolutionOrigin.FOREGROUND_PLAY).toList()
            assertEquals(1, lowerEvents.size)
        }

    @Test
    fun everyOriginIsRoutedThroughTheMissPolicyVerbatim() =
        runTest {
            for (origin in ResolutionOrigin.entries) {
                val source = FakeSource()
                source.initialOutcome = StreamCandidateOutcome.Missed("miss", isTransient = false)
                val policy = RecordingMissPolicy()
                val broker = DefaultStreamResolutionBroker(source, missPolicy = policy)

                broker.resolve("track-9", EpochId(1L), origin).toList()

                assertEquals(
                    listOf(Triple("track-9", origin, false)),
                    policy.misses,
                    "origin=$origin",
                )
            }
        }

    @Test
    fun upgradeCandidateReceivesTheResolveOrigin() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease())
            source.upgradeOutcome = StreamCandidateOutcome.Won(saavnLease())
            val broker = DefaultStreamResolutionBroker(source)

            broker.resolve("track-1", EpochId(1L), ResolutionOrigin.LIBRARY_SCAN).toList()

            assertEquals(ResolutionOrigin.LIBRARY_SCAN, source.initialOrigin)
            assertEquals(ResolutionOrigin.LIBRARY_SCAN, source.upgradeOrigin)
        }

    @Test
    fun refreshExpiredUrlPassesSameKeyAndFailedUriVerbatim() =
        runTest {
            val key = ContentKeys.saavn("track-1", bitrateBps = 320_000)
            val failed = "https://failed.example.com/expired.mp4"
            val source = FakeSource()
            source.refreshOutcome = "https://fresh.example.com/rewound.mp4"
            val broker = DefaultStreamResolutionBroker(source)

            val result = broker.refreshExpiredUrl(key, failed)

            assertEquals("https://fresh.example.com/rewound.mp4", result.getOrNull())
            // The exact same key and failed URI reach the source — a refresh
            // can never consult another provider.
            assertEquals(listOf(key to failed), source.refreshCalls)
            // And the refresh never re-races: no lease asks were made.
            assertNull(source.initialOrigin)
            assertNull(source.upgradeOrigin)
        }

    @Test
    fun refreshExpiredUrlFailsWhenNoSameKeyRefreshExists() =
        runTest {
            val key = ContentKeys.youTube("track-1", itag = 251)
            val source = FakeSource()
            val broker = DefaultStreamResolutionBroker(source)

            source.refreshOutcome = null
            assertTrue(broker.refreshExpiredUrl(key, "https://failed").isFailure)

            source.refreshOutcome = "  "
            assertTrue(broker.refreshExpiredUrl(key, "https://failed").isFailure)

            source.refreshError = IllegalStateException("resolver offline")
            assertTrue(broker.refreshExpiredUrl(key, "https://failed").isFailure)
        }

    @Test
    fun unknownBitrateUpgradeOverKnownInitialIsNotAnUpgrade() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease()) // known 160k
            // The JioSaavn impl reports an unknown bitrate: it must never
            // "upgrade" blind over the known initial rendition.
            source.upgradeOutcome =
                StreamCandidateOutcome.Won(
                    saavnLease().copy(format = AudioFormatDescriptor(mimeType = "audio/mp4", bitrateBps = null)),
                )
            val broker = DefaultStreamResolutionBroker(source)

            val events = broker.resolve("track-1", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(1, events.size)
            assertIs<StreamPlanEvent.InitialLease>(events[0])
        }

    @Test
    fun expiredInitialLeaseIsTransientMissNotStampedOver() =
        runTest {
            val source = FakeSource()
            source.initialOutcome =
                StreamCandidateOutcome.Won(youTubeLease().copy(expiresAtMs = 100L))
            val broker = DefaultStreamResolutionBroker(source, nowMs = { 1_000L })

            val events = broker.resolve("track-1", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            val failed = assertIs<StreamPlanEvent.ResolutionFailed>(events.single())
            assertTrue(failed.isTransient)
        }

    @Test
    fun foreignLeaseIsNeverRelabelledAsRequestedTrack() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease(mediaId = "track-2"))
            val broker = DefaultStreamResolutionBroker(source)

            val events = broker.resolve("track-1", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            val failed = assertIs<StreamPlanEvent.ResolutionFailed>(events.single())
            assertEquals("track-1", failed.mediaId)
        }

    @Test
    fun blankMediaIdFailsTerminallyWithoutConsultingSource() =
        runTest {
            val source = FakeSource()
            val broker = DefaultStreamResolutionBroker(source)

            val events = broker.resolve("", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            val failed = assertIs<StreamPlanEvent.ResolutionFailed>(events.single())
            assertTrue(!failed.isTransient)
            assertNull(source.initialOrigin)
        }

    @Test
    fun refreshReturningTheFailedUriVerbatimIsAFailure() =
        runTest {
            val key = ContentKeys.saavn("track-1", bitrateBps = 320_000)
            val failed = "https://failed.example.com/expired.mp4"
            val source = FakeSource()
            source.refreshOutcome = failed // resolver hands back the identical dead URL
            val broker = DefaultStreamResolutionBroker(source)

            assertTrue(broker.refreshExpiredUrl(key, failed).isFailure)
        }

    @Test
    fun upgradeSlowerThanBudgetEmitsOnlyTheInitialLease() =
        runTest {
            val source = FakeSource()
            source.initialOutcome = StreamCandidateOutcome.Won(youTubeLease())
            source.upgradeOutcome = StreamCandidateOutcome.Won(saavnLease())
            source.upgradeDelayMs = 3_000L // beyond the 2_500ms default budget
            val broker = DefaultStreamResolutionBroker(source)

            val events = broker.resolve("track-1", EpochId(3L), ResolutionOrigin.FOREGROUND_PLAY).toList()

            assertEquals(1, events.size)
            assertIs<StreamPlanEvent.InitialLease>(events[0])
        }

    @Test
    fun epochNextSaturatesAtMaxInsteadOfThrowing() {
        assertEquals(EpochId(Long.MAX_VALUE), EpochId(Long.MAX_VALUE).next())
        assertEquals(EpochId(1L), EpochId.INITIAL.next())
    }

    @Test
    fun budgetsMustBePositive() {
        val source = FakeSource()
        assertTrue(
            runCatching { DefaultStreamResolutionBroker(source, initialBudgetMs = 0L) }.isFailure,
        )
        assertTrue(
            runCatching { DefaultStreamResolutionBroker(source, upgradeBudgetMs = -1L) }.isFailure,
        )
        assertTrue(
            runCatching { DefaultStreamResolutionBroker(source, refreshBudgetMs = 0L) }.isFailure,
        )
    }
}
