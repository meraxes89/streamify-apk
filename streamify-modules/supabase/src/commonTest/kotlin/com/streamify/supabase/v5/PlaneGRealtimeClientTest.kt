package com.streamify.supabase.v5

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
}
