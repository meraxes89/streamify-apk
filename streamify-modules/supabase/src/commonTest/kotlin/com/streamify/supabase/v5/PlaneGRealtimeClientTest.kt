package com.streamify.supabase.v5

import com.streamify.supabase.realtime.InMemoryNetworkMonitor
import com.streamify.supabase.realtime.RealtimeSocketFactory
import com.streamify.supabase.realtime.RealtimeSocketSession
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PlaneGRealtimeClientTest {
    @Test
    fun buildWebSocketUrlConvertsHttpsAndAppendsVsn() {
        val url =
            PhoenixFrameCodec.buildWebSocketUrl(
                supabaseUrl = "https://example.supabase.co/",
                anonKey = "anon-key-123",
            )
        assertEquals("wss://example.supabase.co/realtime/v1/websocket?apikey=anon-key-123&vsn=1.0.0", url)
    }

    @Test
    fun encodePhxJoinSetsPrivateBroadcastAndAccessToken() {
        val frame =
            PhoenixFrameCodec.encodePhxJoin(
                playlistId = "pl-123",
                accessToken = "jwt-abc",
                ref = "7",
            )
        assertTrue(frame.contains("\"topic\":\"realtime:playlist:pl-123\""))
        assertTrue(frame.contains("\"event\":\"phx_join\""))
        assertTrue(frame.contains("\"private\":true"))
        assertTrue(frame.contains("\"access_token\":\"jwt-abc\""))
    }

    @Test
    fun parseHeadSeqBroadcastExtractsPlaylistIdAndHeadSeq() {
        val broadcastJson =
            """
            {
              "topic": "realtime:playlist:pl-123",
              "event": "broadcast",
              "payload": {
                "event": "head_seq",
                "type": "broadcast",
                "payload": {
                  "playlist_id": "pl-123",
                  "head_seq": "42"
                }
              },
              "ref": null
            }
            """.trimIndent()
        val parsed = PhoenixFrameCodec.parseHeadSeqBroadcast(broadcastJson)
        assertEquals(PlaneGRealtimeDoorbellEvent(playlistId = "pl-123", headSeq = 42L), parsed)
    }

    @Test
    fun parseHeadSeqBroadcastIgnoresNonBroadcastAndMalformedFrames() {
        assertNull(PhoenixFrameCodec.parseHeadSeqBroadcast("""{"event":"phx_reply","payload":{"status":"ok"}}"""))
        assertNull(PhoenixFrameCodec.parseHeadSeqBroadcast("not-json"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun multiplexedClientReusesSharedRealtimeSocketForHeadSeqPings() = runTest(timeout = 10.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val incoming = Channel<String>(Channel.UNLIMITED)
        var connectCount = 0
        val shared = SupabaseRealtimeClient(
            socketFactory = object : RealtimeSocketFactory {
                override suspend fun connect(url: String): RealtimeSocketSession {
                    connectCount += 1
                    return object : RealtimeSocketSession {
                        override suspend fun sendText(text: String) = Unit
                        override suspend fun receiveTextOrNull(): String? = incoming.receive()
                        override suspend fun close(reason: String) { incoming.close() }
                    }
                }
            },
            networkMonitor = InMemoryNetworkMonitor(),
            dispatcher = dispatcher,
        )
        val planeG = PlaneGRealtimeClient(realtimeClient = shared)
        try {
            shared.start(userId = "u-1", deviceId = "dev-1", accessToken = "jwt-1")
            runCurrent()

            val pingDeferred = async { planeG.observeHeadSeqPings(setOf("pl-123")).first() }
            runCurrent()
            incoming.trySend(
                """{"topic":"realtime:playlist:pl-123","event":"broadcast","payload":{"event":"head_seq","payload":{"playlist_id":"pl-123","head_seq":"42"}},"ref":null}""",
            )
            runCurrent()
            val ping = pingDeferred.await()
            assertEquals(PlaneGRealtimeDoorbellEvent(playlistId = "pl-123", headSeq = 42L), ping)
            assertEquals(1, connectCount)
        } finally {
            planeG.disconnect()
            shared.stop()
        }
    }
}
