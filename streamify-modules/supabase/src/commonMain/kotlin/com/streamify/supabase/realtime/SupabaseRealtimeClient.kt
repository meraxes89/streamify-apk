package com.streamify.supabase.realtime

import com.streamify.supabase.SupabaseConfig
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.TimeSource

enum class RealtimeConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

sealed interface RealtimeEvent {
    data class Connected(val userId: String, val resumed: Boolean) : RealtimeEvent
    data class Disconnected(val reason: String?) : RealtimeEvent
    data class BroadcastMessage(val event: String, val payload: JsonObject) : RealtimeEvent
    data class TopicBroadcast(val topic: String, val event: String, val payload: JsonObject) : RealtimeEvent
    data class PostgresChange(
        val table: String,
        val eventType: String,
        val record: JsonObject,
    ) : RealtimeEvent
    data class PresenceState(val state: JsonObject) : RealtimeEvent
    data class PresenceDiff(val joins: JsonObject, val leaves: JsonObject) : RealtimeEvent
}

/**
 * 8-sample Cristian/NTP min-RTT clock filter.
 * Selects the probe with the lowest round-trip delay to suppress cellular jitter,
 * and supports monotonic-clock RPC samples immune to wall-clock adjustments.
 */
class NtpClockFilter(
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES,
    private val monotonicMs: () -> Long = { DEFAULT_MONOTONIC_ORIGIN.elapsedNow().inWholeMilliseconds },
) {
    data class Sample(val rttMs: Long, val offsetMs: Long, val isMonotonic: Boolean = false)

    private data class FilterState(
        val samples: List<Sample> = emptyList(),
        val rpcSamples: List<Sample> = emptyList(),
        val bestOffsetMs: Long = 0L,
        val bestMonotonicOffsetMs: Long = 0L,
        val hasMonotonicSample: Boolean = false,
        val bestRttMs: Long = Long.MAX_VALUE,
    )

    private val state = MutableStateFlow(FilterState())

    val bestOffsetMs: Long
        get() = state.value.bestOffsetMs

    val bestMonotonicOffsetMs: Long
        get() = state.value.bestMonotonicOffsetMs

    val hasMonotonicSample: Boolean
        get() = state.value.hasMonotonicSample

    val bestRttMs: Long
        get() = state.value.bestRttMs

    fun recordSample(t1LocalSentMs: Long, t2ServerMs: Long, t3ServerMs: Long, t4LocalRecvMs: Long): Long {
        val rtt = ((t4LocalRecvMs - t1LocalSentMs) - (t3ServerMs - t2ServerMs)).coerceAtLeast(0L)
        val offset = ((t2ServerMs - t1LocalSentMs) + (t3ServerMs - t4LocalRecvMs)) / 2L
        var updatedOffset = offset
        state.update { cur ->
            val next = (cur.samples + Sample(rttMs = rtt, offsetMs = offset)).takeLast(maxSamples)
            val best = next.minByOrNull { it.rttMs }!!
            updatedOffset = best.offsetMs
            cur.copy(
                samples = next,
                bestRttMs = best.rttMs,
                bestOffsetMs = best.offsetMs,
            )
        }
        return updatedOffset
    }

    /**
     * Records a Cristian RPC sample using monotonic device uptime so wall-clock jumps
     * (e.g., Android AUTO_TIME) never perturb the active playhead.
     * Returns the updated monotonic offset, or `null` if rejected for excessive RTT.
     */
    fun recordRpcSample(
        t0MonotonicMs: Long,
        serverTimeMs: Long,
        t1MonotonicMs: Long,
        maxRttMs: Long = MAX_ACCEPTABLE_RPC_RTT_MS,
    ): Long? {
        val rtt = (t1MonotonicMs - t0MonotonicMs).coerceAtLeast(0L)
        var rejected = false
        var updatedOffset = 0L
        state.update { cur ->
            if (rtt > maxRttMs && cur.rpcSamples.isNotEmpty()) {
                rejected = true
                return@update cur
            }
            rejected = false
            val estimatedServerAtT1 = serverTimeMs + (rtt / 2L)
            val monoOffset = estimatedServerAtT1 - t1MonotonicMs
            val next = (cur.rpcSamples + Sample(rttMs = rtt, offsetMs = monoOffset, isMonotonic = true)).takeLast(maxSamples)
            val best = next.minByOrNull { it.rttMs }!!
            updatedOffset = best.offsetMs
            cur.copy(
                rpcSamples = next,
                hasMonotonicSample = true,
                bestMonotonicOffsetMs = best.offsetMs,
                bestRttMs = if (best.rttMs < cur.bestRttMs || cur.samples.isEmpty()) best.rttMs else cur.bestRttMs,
            )
        }
        return if (rejected) null else updatedOffset
    }

    fun nowMonotonicMs(): Long = monotonicMs()

    fun currentServerTimeMs(nowLocalMs: Long): Long =
        if (hasMonotonicSample) {
            monotonicMs() + bestMonotonicOffsetMs
        } else {
            nowLocalMs + bestOffsetMs
        }

    /**
     * Seeds clock offset from HTTP `Date` / RPC `server_time_ms` when no low-RTT
     * sample has been recorded yet.
     */
    fun seedOffsetMs(offsetMs: Long) {
        state.update { cur ->
            if (cur.samples.isEmpty() && cur.rpcSamples.isEmpty()) {
                cur.copy(bestOffsetMs = offsetMs)
            } else {
                cur
            }
        }
    }

    fun reset() {
        state.value = FilterState()
    }

    companion object {
        const val DEFAULT_MAX_SAMPLES = 8
        const val MAX_ACCEPTABLE_RPC_RTT_MS = 400L
        private val DEFAULT_MONOTONIC_ORIGIN = TimeSource.Monotonic.markNow()
    }
}

interface RealtimeSocketSession {
    suspend fun sendText(text: String)
    suspend fun receiveTextOrNull(): String?
    suspend fun close(reason: String = "closing")
}

interface RealtimeSocketFactory {
    suspend fun connect(url: String): RealtimeSocketSession
}

class KtorRealtimeSocketFactory(
    private val client: HttpClient = HttpClient { install(WebSockets) },
) : RealtimeSocketFactory {
    override suspend fun connect(url: String): RealtimeSocketSession {
        val session: DefaultClientWebSocketSession = client.webSocketSession(url)
        return object : RealtimeSocketSession {
            override suspend fun sendText(text: String) {
                session.send(Frame.Text(text))
            }

            override suspend fun receiveTextOrNull(): String? {
                for (frame in session.incoming) {
                    if (frame is Frame.Text) return frame.readText()
                }
                return null
            }

            override suspend fun close(reason: String) {
                runCatching { session.close() }
            }
        }
    }
}

/**
 * Hardened Phoenix Channels v2 client for Supabase Realtime.
 *
 * Features:
 * - Single multiplexed topic `realtime:user:<uid>` (Broadcast + Presence + Postgres Changes).
 * - Active dead-socket detection: 4s `phx_reply` watchdog on 20s cellular / 25s Wi-Fi heartbeats.
 * - Immediate OS network-switch / browser-visibility cutover at 0 ms backoff.
 * - Zero-drop in-band `access_token` rotation.
 */
class SupabaseRealtimeClient(
    private val supabaseUrl: String = SupabaseConfig.SUPABASE_URL,
    private val anonKey: String = SupabaseConfig.ANON_KEY,
    private val socketFactory: RealtimeSocketFactory = KtorRealtimeSocketFactory(),
    private val networkMonitor: PlatformNetworkMonitor = createPlatformNetworkMonitor(),
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val json: Json = Json { ignoreUnknownKeys = true },
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _connectionState = MutableStateFlow(RealtimeConnectionState.DISCONNECTED)
    val connectionState: StateFlow<RealtimeConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    val clockFilter = NtpClockFilter()

    private val outboundQueue = Channel<String>(capacity = 256)
    private val _extraTopics = MutableStateFlow<Set<String>>(emptySet())
    internal val extraTopics: Set<String>
        get() = _extraTopics.value

    @Volatile
    private var activeUserId: String? = null

    @Volatile
    private var activeDeviceId: String? = null

    @Volatile
    private var activeAccessToken: String? = null

    @Volatile
    private var lastInboundAtMs: Long = 0L

    @OptIn(ExperimentalAtomicApi::class)
    private val refCounter = AtomicLong(0L)

    @Volatile
    private var activeSession: RealtimeSocketSession? = null

    @Volatile
    private var pendingHeartbeatRef: String? = null

    @Volatile
    private var pendingHeartbeatSentAtMs: Long = 0L

    private var runnerJob: Job? = null
    private var networkObserverJob: Job? = null
    private var forceReconnectSignal = Channel<Unit>(capacity = Channel.CONFLATED)

    fun start(userId: String, deviceId: String, accessToken: String) {
        val sameTarget = activeUserId == userId && activeDeviceId == deviceId && runnerJob?.isActive == true
        activeUserId = userId
        activeDeviceId = deviceId
        activeAccessToken = accessToken
        if (sameTarget) {
            updateAccessToken(accessToken)
            return
        }

        stop()
        activeUserId = userId
        activeDeviceId = deviceId
        activeAccessToken = accessToken
        networkMonitor.start()

        networkObserverJob = scope.launch {
            networkMonitor.events.collect { ev ->
                when (ev) {
                    is NetworkChangeEvent.InterfaceSwitched -> {
                        if (ev.snapshot.isOnline) {
                            forceSocketCutover("network_interface_switched")
                        }
                    }
                    is NetworkChangeEvent.BecameVisible -> {
                        val staleMs = nowMs() - lastInboundAtMs
                        if (lastInboundAtMs == 0L || staleMs > STALE_VISIBILITY_MS) {
                            forceSocketCutover("tab_visibility_stale")
                        }
                    }
                }
            }
        }

        runnerJob = scope.launch {
            runConnectionLoop()
        }
    }

    fun stop() {
        runnerJob?.cancel()
        runnerJob = null
        networkObserverJob?.cancel()
        networkObserverJob = null
        networkMonitor.stop()
        val session = activeSession
        activeSession = null
        if (session != null) {
            scope.launch { session.close("client_stopped") }
        }
        activeUserId = null
        activeDeviceId = null
        activeAccessToken = null
        pendingHeartbeatRef = null
        while (outboundQueue.tryReceive().isSuccess) Unit
        clockFilter.reset()
        _connectionState.value = RealtimeConnectionState.DISCONNECTED
    }

    fun updateAccessToken(newJwt: String) {
        activeAccessToken = newJwt
        val uid = activeUserId ?: return
        if (_connectionState.value != RealtimeConnectionState.CONNECTED) return
        val topics = buildList {
            add(userTopic(uid))
            addAll(_extraTopics.value)
        }
        topics.forEach { topic ->
            val frame = buildPhoenixFrame(
                topic = topic,
                event = "access_token",
                payload = buildJsonObject { put("access_token", newJwt) },
                ref = nextRef(),
            )
            outboundQueue.trySend(frame)
        }
    }

    /**
     * Registers a private Phoenix topic (e.g., Plane G `realtime:playlist:<id>`) to be
     * multiplexed on this single WebSocket connection. Re-joins automatically on reconnect
     * and receives in-band `access_token` rotations.
     */
    fun joinPrivateTopic(topic: String) {
        val added = _extraTopics.value.contains(topic).not()
        _extraTopics.update { it + topic }
        val token = activeAccessToken ?: return
        if (!added || _connectionState.value != RealtimeConnectionState.CONNECTED) return
        outboundQueue.trySend(buildPrivateJoinFrame(topic, token, nextRef()))
    }

    /** Unregisters a multiplexed topic and sends `phx_leave` if currently connected. */
    fun leaveTopic(topic: String) {
        val wasPresent = _extraTopics.value.contains(topic)
        _extraTopics.update { it - topic }
        if (!wasPresent || _connectionState.value != RealtimeConnectionState.CONNECTED) return
        outboundQueue.trySend(
            buildPhoenixFrame(
                topic = topic,
                event = "phx_leave",
                payload = JsonObject(emptyMap()),
                ref = nextRef(),
            ),
        )
    }

    fun sendBroadcast(eventName: String, payload: JsonObject): Boolean {
        val uid = activeUserId ?: return false
        val frame = buildPhoenixFrame(
            topic = userTopic(uid),
            event = "broadcast",
            payload = buildJsonObject {
                put("type", "broadcast")
                put("event", eventName)
                put("payload", payload)
            },
            ref = nextRef(),
        )
        return outboundQueue.trySend(frame).isSuccess
    }

    fun trackPresence(state: JsonObject): Boolean {
        val uid = activeUserId ?: return false
        val frame = buildPhoenixFrame(
            topic = userTopic(uid),
            event = "presence",
            payload = buildJsonObject {
                put("type", "presence")
                put("event", "track")
                put("payload", state)
            },
            ref = nextRef(),
        )
        return outboundQueue.trySend(frame).isSuccess
    }

    internal fun heartbeatIntervalMs(): Long =
        when (networkMonitor.snapshot.value.transport) {
            NetworkTransport.CELLULAR -> CELLULAR_HEARTBEAT_MS
            else -> WIFI_HEARTBEAT_MS
        }

    private fun forceSocketCutover(reason: String) {
        val session = activeSession
        activeSession = null
        if (session != null) {
            scope.launch { session.close(reason) }
        }
        forceReconnectSignal.trySend(Unit)
    }

    private suspend fun runConnectionLoop() {
        val currentLoopJob = coroutineContext[Job]
        var attempt = 0
        var hasConnectedBefore = false
        while (scope.isActive && activeUserId != null && runnerJob === currentLoopJob) {
            val uid = activeUserId ?: break
            val devId = activeDeviceId ?: "unknown"
            val token = activeAccessToken ?: break

            _connectionState.value = if (hasConnectedBefore) {
                RealtimeConnectionState.RECONNECTING
            } else {
                RealtimeConnectionState.CONNECTING
            }

            var session: RealtimeSocketSession? = null
            try {
                val url = buildRealtimeWsUrl(supabaseUrl, anonKey)
                session = socketFactory.connect(url)
                activeSession = session
                lastInboundAtMs = nowMs()

                session.sendText(buildJoinFrame(uid, devId, token, nextRef()))
                _extraTopics.value.forEach { topic ->
                    session.sendText(buildPrivateJoinFrame(topic, token, nextRef()))
                }
                val connectedAtMs = nowMs()

                coroutineScope {
                    val writerJob = launch {
                        while (isActive) {
                            val msg = outboundQueue.receive()
                            session.sendText(msg)
                        }
                    }

                    val heartbeatJob = launch {
                        while (isActive) {
                            delay(heartbeatIntervalMs())
                            val hbRef = nextRef()
                            pendingHeartbeatRef = hbRef
                            pendingHeartbeatSentAtMs = nowMs()
                            session.sendText(
                                buildPhoenixFrame(
                                    topic = "phoenix",
                                    event = "heartbeat",
                                    payload = JsonObject(emptyMap()),
                                    ref = hbRef,
                                ),
                            )
                            // 10s phx_reply watchdog to kill half-open CGNAT sockets without spurious mobile drops.
                            delay(HEARTBEAT_WATCHDOG_MS)
                            if (pendingHeartbeatRef == hbRef) {
                                session.close("heartbeat_watchdog_timeout")
                                break
                            }
                        }
                    }

                    _connectionState.value = RealtimeConnectionState.CONNECTED
                    _events.tryEmit(RealtimeEvent.Connected(userId = uid, resumed = hasConnectedBefore))
                    hasConnectedBefore = true

                    while (isActive) {
                        val text = session.receiveTextOrNull() ?: break
                        lastInboundAtMs = nowMs()
                        handleInboundText(text)
                    }
                    if (nowMs() - connectedAtMs >= HEALTHY_SESSION_MS) {
                        attempt = 0
                    }
                    writerJob.cancel()
                    heartbeatJob.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Handled by backoff / OS network cutover below.
            } finally {
                if (runnerJob === currentLoopJob || runnerJob == null) {
                    activeSession = null
                    pendingHeartbeatRef = null
                    if (_connectionState.value != RealtimeConnectionState.DISCONNECTED) {
                        _events.tryEmit(RealtimeEvent.Disconnected(reason = "socket_closed"))
                    }
                }
                session?.close("loop_cleanup")
            }

            if (!scope.isActive || activeUserId == null || runnerJob !== currentLoopJob) break
            val backoff = computeBackoffMs(attempt++)
            withTimeoutOrNull(backoff) {
                forceReconnectSignal.receive()
            }
            // Drain any extra queued cutover signals before immediate retry.
            while (forceReconnectSignal.tryReceive().isSuccess) Unit
        }
    }

    internal fun handleInboundText(raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val event = obj["event"]?.jsonPrimitive?.contentOrNull ?: return
        val ref = obj["ref"]?.jsonPrimitive?.contentOrNull
        val payload = obj["payload"]?.jsonObject ?: JsonObject(emptyMap())

        if (event == "phx_reply" && ref != null && ref == pendingHeartbeatRef) {
            pendingHeartbeatRef = null
            return
        }

        when (event) {
            "broadcast" -> {
                val topic = obj["topic"]?.jsonPrimitive?.contentOrNull
                val bEvent = payload["event"]?.jsonPrimitive?.contentOrNull ?: return
                val bPayload = payload["payload"]?.jsonObject ?: JsonObject(emptyMap())
                if (topic != null && activeUserId != null && topic != userTopic(activeUserId!!)) {
                    _events.tryEmit(RealtimeEvent.TopicBroadcast(topic = topic, event = bEvent, payload = bPayload))
                    return
                }
                if (topic != null && activeUserId == null && topic.startsWith("realtime:playlist:")) {
                    _events.tryEmit(RealtimeEvent.TopicBroadcast(topic = topic, event = bEvent, payload = bPayload))
                    return
                }
                if (bEvent == NTP_ECHO_EVENT) {
                    val t1 = bPayload["t1"]?.jsonPrimitive?.longOrNull
                    val t2 = bPayload["t2"]?.jsonPrimitive?.longOrNull
                    val t3 = bPayload["t3"]?.jsonPrimitive?.longOrNull
                    if (t1 != null && t2 != null && t3 != null) {
                        clockFilter.recordSample(t1, t2, t3, nowMs())
                    }
                    return
                }
                _events.tryEmit(RealtimeEvent.BroadcastMessage(event = bEvent, payload = bPayload))
            }
            "postgres_changes" -> {
                val data = payload["data"]?.jsonObject ?: return
                val table = data["table"]?.jsonPrimitive?.contentOrNull ?: return
                val type = data["type"]?.jsonPrimitive?.contentOrNull ?: return
                val record = data["record"]?.jsonObject ?: JsonObject(emptyMap())
                _events.tryEmit(RealtimeEvent.PostgresChange(table = table, eventType = type, record = record))
            }
            "presence_state" -> _events.tryEmit(RealtimeEvent.PresenceState(payload))
            "presence_diff" -> {
                val joins = payload["joins"]?.jsonObject ?: JsonObject(emptyMap())
                val leaves = payload["leaves"]?.jsonObject ?: JsonObject(emptyMap())
                _events.tryEmit(RealtimeEvent.PresenceDiff(joins = joins, leaves = leaves))
            }
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun nextRef(): String = refCounter.incrementAndFetch().toString()

    internal fun buildJoinFrame(userId: String, deviceId: String, jwt: String, ref: String): String {
        val pgChanges = buildJsonArray {
            add(
                buildJsonObject {
                    put("event", "*")
                    put("schema", "public")
                    put("table", "user_sync_state")
                    put("filter", "user_id=eq.$userId")
                },
            )
            add(
                buildJsonObject {
                    put("event", "*")
                    put("schema", "public")
                    put("table", "user_playback_handoff")
                    put("filter", "user_id=eq.$userId")
                },
            )
        }
        val payload = buildJsonObject {
            put(
                "config",
                buildJsonObject {
                    put("broadcast", buildJsonObject { put("ack", false); put("self", false) })
                    put("presence", buildJsonObject { put("key", deviceId) })
                    put("postgres_changes", pgChanges)
                },
            )
            put("access_token", jwt)
        }
        return buildPhoenixFrame(topic = userTopic(userId), event = "phx_join", payload = payload, ref = ref)
    }

    internal fun buildPrivateJoinFrame(topic: String, jwt: String, ref: String): String {
        val payload = buildJsonObject {
            put(
                "config",
                buildJsonObject {
                    put("broadcast", buildJsonObject { put("self", false) })
                    put("private", true)
                },
            )
            put("access_token", jwt)
        }
        return buildPhoenixFrame(topic = topic, event = "phx_join", payload = payload, ref = ref)
    }

    internal fun buildPhoenixFrame(
        topic: String,
        event: String,
        payload: JsonElement,
        ref: String,
    ): String = json.encodeToString(
        buildJsonObject {
            put("topic", JsonPrimitive(topic))
            put("event", JsonPrimitive(event))
            put("payload", payload)
            put("ref", JsonPrimitive(ref))
        },
    )

    companion object {
        const val CELLULAR_HEARTBEAT_MS = 20_000L
        const val WIFI_HEARTBEAT_MS = 25_000L
        const val HEARTBEAT_WATCHDOG_MS = 10_000L
        const val HEALTHY_SESSION_MS = 15_000L
        const val STALE_VISIBILITY_MS = 30_000L
        const val NTP_ECHO_EVENT = "__ntp_echo"

        fun userTopic(userId: String): String = "realtime:user:$userId"

        fun buildRealtimeWsUrl(supabaseUrl: String, anonKey: String): String {
            val wsBase = supabaseUrl
                .trimEnd('/')
                .replace("https://", "wss://")
                .replace("http://", "ws://")
            return "$wsBase/realtime/v1/websocket?apikey=$anonKey&vsn=1.0.0"
        }

        internal fun computeBackoffMs(attempt: Int): Long {
            val shift = attempt.coerceIn(0, 5)
            val ceilingMs = (2_000L shl shift).coerceAtMost(60_000L)
            return Random.nextLong(500L, ceilingMs + 1L)
        }
    }
}
