package com.streamify.supabase.realtime

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SupabaseRealtimeClientTest {
    @Test
    fun ntpClockFilterSelectsMinimumRttSample() {
        val filter = NtpClockFilter(maxSamples = 4)
        // High-jitter 200ms RTT sample -> offset ~ +100ms
        filter.recordSample(t1LocalSentMs = 1000L, t2ServerMs = 1200L, t3ServerMs = 1200L, t4LocalRecvMs = 1200L)
        // Clean 10ms RTT sample -> offset = +50ms
        val best = filter.recordSample(t1LocalSentMs = 2000L, t2ServerMs = 2055L, t3ServerMs = 2055L, t4LocalRecvMs = 2010L)
        assertEquals(50L, best)
        assertEquals(10L, filter.bestRttMs)
        assertEquals(3050L, filter.currentServerTimeMs(3000L))
    }

    @Test
    fun ntpClockFilterSeedOffsetYieldsToRecordedNtpSample() {
        val filter = NtpClockFilter(maxSamples = 4)
        filter.seedOffsetMs(420L)
        assertEquals(420L, filter.bestOffsetMs)
        assertEquals(1420L, filter.currentServerTimeMs(1000L))

        filter.recordSample(t1LocalSentMs = 2000L, t2ServerMs = 2055L, t3ServerMs = 2055L, t4LocalRecvMs = 2010L)
        assertEquals(50L, filter.bestOffsetMs)
        // Once an NTP sample exists, seedOffsetMs does not clobber it.
        filter.seedOffsetMs(999L)
        assertEquals(50L, filter.bestOffsetMs)
    }

    @Test
    fun heartbeatWatchdogTearsDownZombieSocketAfterFourSeconds() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var connectCount = 0
        var closedReasons = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)

        val factory = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession {
                connectCount++
                return object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) = Unit
                    override suspend fun receiveTextOrNull(): String? =
                        if (connectCount == 1) incoming.receiveCatching().getOrNull() else null
                    override suspend fun close(reason: String) {
                        closedReasons.add(reason)
                        incoming.close()
                    }
                }
            }
        }

        val monitor = InMemoryNetworkMonitor(
            NetworkSnapshot(isOnline = true, transport = NetworkTransport.CELLULAR),
        )
        var fakeTime = 1_000L
        val client = SupabaseRealtimeClient(
            socketFactory = factory,
            networkMonitor = monitor,
            nowMs = { fakeTime },
            dispatcher = dispatcher,
        )

        try {
            client.start(userId = "u-1", deviceId = "dev-1", accessToken = "jwt-1")
            runCurrent()
            assertEquals(RealtimeConnectionState.CONNECTED, client.connectionState.value)

            // Advance past 20s cellular heartbeat + 10s watchdog without phx_reply
            fakeTime += 30_500L
            advanceTimeBy(30_500L)
            runCurrent()

            assertTrue(closedReasons.contains("heartbeat_watchdog_timeout"), "Expected watchdog close, got $closedReasons")
        } finally {
            client.stop()
        }
    }

    @Test
    fun inBandTokenRotationAndPostgresChangeEmitEvents() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sentFrames = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)

        val factory = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession = object : RealtimeSocketSession {
                override suspend fun sendText(text: String) {
                    sentFrames.add(text)
                }

                override suspend fun receiveTextOrNull(): String? = incoming.receiveCatching().getOrNull()
                override suspend fun close(reason: String) {
                    incoming.close()
                }
            }
        }

        val client = SupabaseRealtimeClient(
            socketFactory = factory,
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        try {
            client.start(userId = "u-1", deviceId = "dev-1", accessToken = "jwt-1")
            runCurrent()

            client.updateAccessToken("jwt-2")
            client.sendBroadcast("STATE_SYNC", buildJsonObject { put("state_seq", 3) })
            runCurrent()

            assertTrue(sentFrames.any { it.contains("access_token") && it.contains("jwt-2") })
            assertTrue(sentFrames.any { it.contains("STATE_SYNC") })

            incoming.trySend(
                """{"topic":"realtime:user:u-1","event":"postgres_changes","payload":{"data":{"table":"user_sync_state","type":"UPDATE","record":{"head_rev":"42","activity_head_rev":"9"}}},"ref":null}""",
            )
            val pgEvent = client.events.first { it is RealtimeEvent.PostgresChange } as RealtimeEvent.PostgresChange
            assertEquals("user_sync_state", pgEvent.table)
            assertEquals("UPDATE", pgEvent.eventType)
        } finally {
            client.stop()
        }
    }

    @Test
    fun monotonicRpcClockFilterRejectsHighRttOutliersAndTracksMinimumRtt() {
        var fakeMono = 10_000L
        val filter = NtpClockFilter(maxSamples = 8, monotonicMs = { fakeMono })

        // First sample accepted (RTT = 40ms, server = 100_000 at midpoint -> offset = 100_000 + 20 - 10_040 = 89_980)
        val initial = filter.recordRpcSample(t0MonotonicMs = 10_000L, serverTimeMs = 100_000L, t1MonotonicMs = 10_040L)
        assertEquals(89_980L, initial)
        assertEquals(40L, filter.bestRttMs)

        // High-jitter 650ms spike (> 400ms) is rejected once a sample exists
        val rejected = filter.recordRpcSample(t0MonotonicMs = 11_000L, serverTimeMs = 105_000L, t1MonotonicMs = 11_650L)
        assertEquals(null, rejected)
        assertEquals(40L, filter.bestRttMs)

        // Cleaner 16ms RTT sample wins over 40ms
        val better = filter.recordRpcSample(t0MonotonicMs = 12_000L, serverTimeMs = 102_000L, t1MonotonicMs = 12_016L)
        assertEquals(89_992L, better)
        assertEquals(16L, filter.bestRttMs)

        // currentServerTimeMs uses monotonic clock, ignoring arbitrary local wall-clock jumps
        fakeMono = 15_000L
        assertEquals(104_992L, filter.currentServerTimeMs(nowLocalMs = 999_999_999L))
    }

    @Test
    fun watchdogIs10sAndBackoffUsesFullJitterBounds() {
        assertEquals(10_000L, SupabaseRealtimeClient.HEARTBEAT_WATCHDOG_MS)
        assertEquals(15_000L, SupabaseRealtimeClient.HEALTHY_SESSION_MS)
        repeat(50) {
            val d0 = SupabaseRealtimeClient.computeBackoffMs(0)
            assertTrue(d0 in 500L..2_000L, "Expected attempt 0 in 500..2000, got $d0")
            val d5 = SupabaseRealtimeClient.computeBackoffMs(5)
            assertTrue(d5 in 500L..60_000L, "Expected attempt 5 in 500..60000, got $d5")
        }
    }

    @Test
    fun multiplexedPrivateTopicReceivesInBandTokenRotationAndTopicBroadcast() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sent = mutableListOf<String>()
        val incoming = Channel<String>(Channel.UNLIMITED)
        var connects = 0
        val fakeFactory = object : RealtimeSocketFactory {
            override suspend fun connect(url: String): RealtimeSocketSession {
                connects += 1
                return object : RealtimeSocketSession {
                    override suspend fun sendText(text: String) {
                        sent += text
                    }

                    override suspend fun receiveTextOrNull(): String? = incoming.receive()

                    override suspend fun close(reason: String) {
                        incoming.close()
                    }
                }
            }
        }
        val client = SupabaseRealtimeClient(
            socketFactory = fakeFactory,
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        try {
            client.start(userId = "u-1", deviceId = "dev-1", accessToken = "jwt-1")
            runCurrent()

            client.joinPrivateTopic("realtime:playlist:pl-99")
            client.updateAccessToken("jwt-2")
            runCurrent()

            assertEquals(1, connects)
            assertTrue(sent.any { it.contains("\"topic\":\"realtime:playlist:pl-99\"") && it.contains("\"event\":\"phx_join\"") && it.contains("\"private\":true") })
            assertTrue(sent.any { it.contains("\"topic\":\"realtime:user:u-1\"") && it.contains("\"event\":\"access_token\"") && it.contains("\"jwt-2\"") })
            assertTrue(sent.any { it.contains("\"topic\":\"realtime:playlist:pl-99\"") && it.contains("\"event\":\"access_token\"") && it.contains("\"jwt-2\"") })

            val topicEventDeferred = async { client.events.first { it is RealtimeEvent.TopicBroadcast } as RealtimeEvent.TopicBroadcast }
            runCurrent()
            incoming.trySend(
                """{"topic":"realtime:playlist:pl-99","event":"broadcast","payload":{"event":"head_seq","payload":{"playlist_id":"pl-99","head_seq":"7"}},"ref":null}""",
            )
            runCurrent()
            val topicEvent = topicEventDeferred.await()
            assertEquals("realtime:playlist:pl-99", topicEvent.topic)
            assertEquals("head_seq", topicEvent.event)

            client.leaveTopic("realtime:playlist:pl-99")
            runCurrent()
            assertTrue(sent.any { it.contains("\"topic\":\"realtime:playlist:pl-99\"") && it.contains("\"event\":\"phx_leave\"") })
        } finally {
            client.stop()
        }
    }
}
