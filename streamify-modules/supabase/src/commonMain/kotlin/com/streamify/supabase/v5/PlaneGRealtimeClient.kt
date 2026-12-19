package com.streamify.supabase.v5

import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.SupabaseConfig
import com.streamify.supabase.realtime.RealtimeEvent
import com.streamify.supabase.realtime.SupabaseRealtimeClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class PlaneGRealtimeDoorbellEvent(
    val playlistId: String,
    val headSeq: Long,
)

object PhoenixFrameCodec {
    private val json = SupabaseRpcExecutor.DefaultJson

    fun buildWebSocketUrl(
        supabaseUrl: String = SupabaseConfig.SUPABASE_URL,
        anonKey: String = SupabaseConfig.ANON_KEY,
    ): String {
        val base =
            supabaseUrl
                .trimEnd('/')
                .replaceFirst("https://", "wss://")
                .replaceFirst("http://", "ws://")
        return "$base/realtime/v1/websocket?apikey=$anonKey&vsn=1.0.0"
    }

    fun encodePhxJoin(
        playlistId: String,
        accessToken: String,
        ref: String,
    ): String {
        val frame =
            buildJsonObject {
                put("topic", "realtime:playlist:$playlistId")
                put("event", "phx_join")
                put(
                    "payload",
                    buildJsonObject {
                        put(
                            "config",
                            buildJsonObject {
                                put("broadcast", buildJsonObject { put("self", false) })
                                put("private", true)
                            },
                        )
                        put("access_token", accessToken)
                    },
                )
                put("ref", ref)
            }
        return json.encodeToString(JsonObject.serializer(), frame)
    }

    fun encodeHeartbeat(ref: String): String {
        val frame =
            buildJsonObject {
                put("topic", "phoenix")
                put("event", "heartbeat")
                put("payload", buildJsonObject {})
                put("ref", ref)
            }
        return json.encodeToString(JsonObject.serializer(), frame)
    }

    fun parseHeadSeqBroadcast(rawText: String): PlaneGRealtimeDoorbellEvent? {
        val root =
            runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull()
                ?: return null
        val event = root["event"]?.jsonPrimitive?.contentOrNull ?: return null
        if (event != "broadcast") return null

        val outerPayload = root["payload"]?.jsonObject ?: return null
        val broadcastEvent = outerPayload["event"]?.jsonPrimitive?.contentOrNull ?: return null
        if (broadcastEvent != "head_seq") return null

        val inner = outerPayload["payload"]?.jsonObject ?: return null
        val playlistId = inner["playlist_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val headSeq = inner["head_seq"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return null
        return PlaneGRealtimeDoorbellEvent(playlistId = playlistId, headSeq = headSeq)
    }
}

/**
 * Content-free Phoenix v1 WebSocket client for Supabase Realtime private playlist channels.
 * Never carries track metadata or member lists; only emits {playlistId, headSeq} doorbell pings.
 */
class PlaneGRealtimeClient(
    private val supabaseUrl: String = SupabaseConfig.SUPABASE_URL,
    private val anonKey: String = SupabaseConfig.ANON_KEY,
    private val tokenProvider: () -> String? = { SupabaseClient.accessToken.value },
    private val realtimeClient: SupabaseRealtimeClient? = null,
) {
    private var wsClientInitialized = false
    private val wsClient: HttpClient by lazy {
        wsClientInitialized = true
        HttpClient {
            install(WebSockets)
        }
    }

    @kotlin.concurrent.Volatile
    private var activeSession: DefaultClientWebSocketSession? = null

    private val activeMultiplexedTopics = MutableStateFlow<Set<String>>(emptySet())
    private val disconnectGeneration = MutableStateFlow(0L)

    suspend fun disconnect() {
        disconnectGeneration.value += 1L
        realtimeClient?.let { shared ->
            val topics = activeMultiplexedTopics.value
            activeMultiplexedTopics.value = emptySet()
            topics.forEach { shared.leaveTopic(it) }
        }
        val session = activeSession
        activeSession = null
        if (session != null) {
            runCatching { session.close() }
        }
    }

    fun close() {
        disconnectGeneration.value += 1L
        realtimeClient?.let { shared ->
            val topics = activeMultiplexedTopics.value
            activeMultiplexedTopics.value = emptySet()
            topics.forEach { shared.leaveTopic(it) }
        }
        activeSession = null
        if (wsClientInitialized) {
            runCatching { wsClient.close() }
        }
    }

    fun observeHeadSeqPings(playlistIds: Set<String>): Flow<PlaneGRealtimeDoorbellEvent> {
        if (playlistIds.isEmpty()) return emptyFlow()
        val shared = realtimeClient
        if (shared != null) {
            val topics = playlistIds.map { "realtime:playlist:$it" }.toSet()
            return flow {
                activeMultiplexedTopics.value = activeMultiplexedTopics.value + topics
                topics.forEach { shared.joinPrivateTopic(it) }
                shared.events.collect { event ->
                    when (event) {
                        is RealtimeEvent.TopicBroadcast -> {
                            if (event.topic in topics && event.event == "head_seq") {
                                val pid = event.payload["playlist_id"]?.jsonPrimitive?.contentOrNull
                                    ?.takeIf { it.isNotBlank() } ?: return@collect
                                val headSeq = event.payload["head_seq"]?.jsonPrimitive?.contentOrNull
                                    ?.toLongOrNull() ?: return@collect
                                emit(PlaneGRealtimeDoorbellEvent(playlistId = pid, headSeq = headSeq))
                            }
                        }
                        is RealtimeEvent.Connected -> {
                            if (event.resumed) {
                                // Nudge subscribers to delta-pull after reconnect so no edit is missed.
                                playlistIds.forEach { pid ->
                                    emit(PlaneGRealtimeDoorbellEvent(playlistId = pid, headSeq = -1L))
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }.onCompletion {
                activeMultiplexedTopics.value = activeMultiplexedTopics.value - topics
                topics.forEach { shared.leaveTopic(it) }
            }
        }
        val wsUrl = PhoenixFrameCodec.buildWebSocketUrl(supabaseUrl, anonKey)
        return flow {
            val startGen = disconnectGeneration.value
            var backoffMs = 2_000L
            var nextRef = 1L
            while (currentCoroutineContext().isActive && disconnectGeneration.value == startGen) {
                val token = tokenProvider()?.takeIf { it.isNotBlank() && it != anonKey }
                if (token == null) {
                    delay(5_000L)
                    continue
                }
                try {
                    wsClient.webSocket(urlString = wsUrl) {
                        activeSession = this
                        backoffMs = 2_000L
                        playlistIds.forEach { playlistId ->
                            val ref = (nextRef++).toString()
                            send(Frame.Text(PhoenixFrameCodec.encodePhxJoin(playlistId, token, ref)))
                        }
                        coroutineScope {
                            val heartbeatJob =
                                launch {
                                    while (isActive) {
                                        delay(25_000L)
                                        val ref = (nextRef++).toString()
                                        send(Frame.Text(PhoenixFrameCodec.encodeHeartbeat(ref)))
                                    }
                                }
                            try {
                                for (frame in incoming) {
                                    if (frame is Frame.Text) {
                                        val ping = PhoenixFrameCodec.parseHeadSeqBroadcast(frame.readText())
                                        if (ping != null) {
                                            emit(ping)
                                        }
                                    }
                                }
                            } finally {
                                if (activeSession === this@webSocket) {
                                    activeSession = null
                                }
                                heartbeatJob.cancel()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort doorbell: fall back to polling during backoff
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }
}
