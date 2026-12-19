package com.streamify.continuity

import com.streamify.continuity.arbiter.PlaybackCommandArbitrator
import com.streamify.continuity.protocol.ConnectCommand
import com.streamify.continuity.protocol.ConnectCommandType
import com.streamify.continuity.protocol.ConnectEventNames
import com.streamify.continuity.protocol.ConnectQueueFullResponse
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.protocol.ConnectStateSync
import com.streamify.continuity.queue.FractionalQueueEngine
import com.streamify.continuity.queue.QueueWindowProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectSessionSimulationTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun discreteRingDeduplicatesAndConflatedScrubRejectsStaleSeq() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val arbiter = PlaybackCommandArbitrator(ringCapacity = 128, scrubThrottleMs = 40L)

        // Discrete 128-slot dedup
        val cmd1 = ConnectCommand(
            cmdId = "c-1",
            controllerDeviceId = "ctrl",
            targetDeviceId = "spk",
            expectedEpoch = 1L,
            cmdSeq = 1L,
            type = ConnectCommandType.SKIP_NEXT,
        )
        assertTrue(arbiter.shouldAcceptInbound(cmd1, currentEpoch = 1L))
        assertFalse(arbiter.shouldAcceptInbound(cmd1, currentEpoch = 1L))

        // Out-of-order SET_VOLUME rejected
        val volNew = cmd1.copy(cmdId = "v-2", type = ConnectCommandType.SET_VOLUME, cmdSeq = 10L, volumePct = 80)
        val volOld = cmd1.copy(cmdId = "v-1", type = ConnectCommandType.SET_VOLUME, cmdSeq = 9L, volumePct = 30)
        assertTrue(arbiter.shouldAcceptInbound(volNew, currentEpoch = 1L))
        assertFalse(arbiter.shouldAcceptInbound(volOld, currentEpoch = 1L))

        // 40 ms trailing-edge conflation collapses 5 rapid scrubs into 1 emission
        val emitted = mutableListOf<ConnectCommand>()
        for (i in 1..5) {
            arbiter.dispatchOutbound(
                this,
                cmd1.copy(cmdId = "s-$i", type = ConnectCommandType.SEEK, cmdSeq = i.toLong(), positionMs = i * 1_000L),
            ) { emitted.add(it) }
        }
        assertEquals(0, emitted.size)
        advanceTimeBy(45L)
        runCurrent()
        assertEquals(1, emitted.size)
        assertEquals(5_000L, emitted.single().positionMs)
    }

    @Test
    fun fractionalQueueOrdersAndHashesDeterministically() {
        val q = FractionalQueueEngine()
        val k1 = FractionalQueueEngine.keyBetween(null, null)
        val k3 = FractionalQueueEngine.keyBetween(k1, null)
        val k2 = FractionalQueueEngine.keyBetween(k1, k3)
        assertTrue(k1 < k2 && k2 < k3)

        val i1 = ConnectQueueWindowItem("id-1", k1, "vid-1", "One")
        val i3 = ConnectQueueWindowItem("id-3", k3, "vid-3", "Three")
        val i2 = ConnectQueueWindowItem("id-2", k2, "vid-2", "Two")
        q.insert(i1)
        q.insert(i3)
        q.insert(i2)

        assertEquals(listOf("vid-1", "vid-2", "vid-3"), q.orderedItems().map { it.trackId })
        assertNotNull(q.deltasSince(0L))
        assertEquals(3, q.deltasSince(0L)!!.size)

        // Payload diet check: STATE_SYNC with 4 window tracks stays well under 1.5 KB
        val syncPayload = ConnectStateSync(
            activeDeviceId = "dev-a",
            handoffEpoch = 4L,
            stateSeq = 12L,
            isPlaying = true,
            anchorPosMs = 45_000L,
            anchorServerMs = 1_765_000_000_000L,
            durationMs = 210_000L,
            currentQueueItemId = "id-1",
            sourceContext = "playlist",
            sourceId = "pl-123",
            queueVersion = q.version,
            queueHash = q.queueHash(),
            windowTracks = q.windowAround("id-1", QueueWindowProfile.SYNC_PREVIEW),
        )
        val bytes = json.encodeToString(syncPayload).encodeToByteArray().size
        assertTrue(bytes < 1536, "STATE_SYNC payload too large: $bytes bytes")
    }

    @Test
    fun twoPhaseHandoffConflictAndPartitionSelfFencing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000_000L
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()

        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Conflict(winnerDeviceId = "dev-c", winnerEpoch = expectedEpoch + 1L)
        }

        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { nowMs },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-b")
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 5L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 10_000L,
                        anchorServerMs = nowMs,
                        durationMs = 180_000L,
                    ),
                ),
            ).jsonObject,
        )

        // Dead-reckoning advances playhead smoothly
        nowMs += 5_000L
        assertEquals(15_000L, coord.state.value.computePlayheadMs(nowMs))

        val effects = mutableListOf<ContinuityEffect>()
        val collectJob = launch { coord.effects.take(2).toList(effects) }
        runCurrent()

        coord.requestHandoffToSelf()
        runCurrent()

        // Conflict aborts muted pre-buffer and snaps to winner dev-c @ epoch 6
        assertTrue(effects.any { it is ContinuityEffect.StartMutedPreBuffer })
        assertTrue(effects.any { it is ContinuityEffect.AbortMutedPreBuffer })
        assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
        assertEquals("dev-c", coord.state.value.activeDeviceId)
        assertEquals(6L, coord.state.value.handoffEpoch)
        collectJob.cancel()

        // Partition self-fencing: active speaker yields when authoritative row has higher epoch
        coord.becomeActiveSpeaker(epoch = 6L, track = null, isPlaying = true, positionMs = 0L)
        assertEquals(ConnectRole.ACTIVE_SPEAKER, coord.state.value.role)
        coord.onAuthoritativeHandoffRow(ownerDeviceId = "dev-d", remoteEpoch = 7L)
        assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
        assertEquals(7L, coord.state.value.handoffEpoch)

        // Quarantine air-gap detaches cleanly
        coord.setQuarantined(true, "VAULT_PRIVATE")
        assertEquals(ConnectRole.QUARANTINED, coord.state.value.role)
    }

    @Test
    fun handoffToSelfPassesCurrentTrackMetadataToClaimEpoch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var capturedTitle: String? = null
        var capturedArtist: String? = null
        var capturedArt: String? = null
        var capturedDuration: Long? = null

        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome {
                capturedTitle = trackTitle
                capturedArtist = artistName
                capturedArt = artworkUrl
                capturedDuration = durationMs
                return HandoffClaimOutcome.Won(expectedEpoch + 1L)
            }
        }

        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-2")
        val track = ConnectQueueWindowItem(
            queueItemId = "q1",
            sortKey = "V",
            trackId = "vid-123",
            title = "Midnight City",
            artist = "M83",
            artworkUrl = "https://img.example/m83.jpg",
            durationMs = 243_000L,
        )
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-1",
                        handoffEpoch = 2L,
                        stateSeq = 4L,
                        isPlaying = true,
                        anchorPosMs = 12_000L,
                        anchorServerMs = 10_000L,
                        durationMs = 243_000L,
                        currentQueueItemId = "q1",
                        windowTracks = listOf(track),
                    ),
                ),
            ).jsonObject,
        )

        coord.requestHandoffToSelf()
        runCurrent()

        assertEquals("Midnight City", capturedTitle)
        assertEquals("M83", capturedArtist)
        assertEquals("https://img.example/m83.jpg", capturedArt)
        assertEquals(243_000L, capturedDuration)
        assertEquals(ConnectRole.ACTIVE_SPEAKER, coord.state.value.role)
        assertEquals(3L, coord.state.value.handoffEpoch)
    }

    @Test
    fun activeSpeakerAppliesAuthoritativeQueueCommandsAndBroadcastsStateSync() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }

        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 5_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-speaker")
        val initial = ConnectQueueWindowItem(queueItemId = "q1", sortKey = "V", trackId = "t1", title = "One")
        coord.becomeActiveSpeaker(epoch = 1L, track = initial, isPlaying = true, positionMs = 0L)
        broadcasts.clear()

        val added = ConnectQueueWindowItem(queueItemId = "q2", sortKey = "h", trackId = "t2", title = "Two")
        val insertCmd = ConnectCommand(
            cmdId = "cmd-q-insert",
            controllerDeviceId = "dev-ctrl",
            targetDeviceId = "dev-speaker",
            expectedEpoch = 1L,
            cmdSeq = 1L,
            type = ConnectCommandType.QUEUE_INSERT,
            items = listOf(added),
        )
        coord.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(json.encodeToString(insertCmd)).jsonObject,
        )

        assertEquals(listOf("t1", "t2"), coord.state.value.windowTracks.map { it.trackId })
        val syncPayload = broadcasts.lastOrNull { it.first == ConnectEventNames.STATE_SYNC }?.second
        val decoded = json.decodeFromJsonElement<ConnectStateSync>(syncPayload!!)
        assertEquals("cmd-q-insert", decoded.lastCmdId)
        assertEquals(2, decoded.windowTracks.size)
    }

    @Test
    fun coldBootHydrationObeysEpochSeqFencingAndLateJoinRebroadcast() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }

        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 50_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-2")

        // 1. Cold-boot hydration sets CONTROLLER with stateSeq = 0
        coord.hydrateFromRemoteSnapshot(
            activeDeviceId = "dev-1",
            handoffEpoch = 4L,
            trackId = "vid-1",
            trackTitle = "Intro",
            artistName = "The xx",
            artworkUrl = null,
            positionMs = 15_000L,
            durationMs = 120_000L,
            isPlaying = true,
            capturedServerMs = 50_000L,
        )
        assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
        assertEquals(4L, coord.state.value.handoffEpoch)
        assertEquals(0L, coord.state.value.stateSeq)
        assertEquals("Intro", coord.state.value.windowTracks.firstOrNull()?.title)

        // 2. Live WebSocket STATE_SYNC (seq = 1) overrides DB checkpoint on same epoch
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-1",
                        handoffEpoch = 4L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 30_000L,
                        anchorServerMs = 50_000L,
                        durationMs = 120_000L,
                        currentQueueItemId = "q-live",
                        windowTracks = listOf(ConnectQueueWindowItem("q-live", "V", "vid-2", title = "Live Track")),
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(1L, coord.state.value.stateSeq)
        assertEquals("Live Track", coord.state.value.windowTracks.firstOrNull()?.title)

        // 3. Late-arriving DB snapshot for same epoch is dropped because stateSeq > 0
        coord.hydrateFromRemoteSnapshot(
            activeDeviceId = "dev-1",
            handoffEpoch = 4L,
            trackId = "vid-stale",
            trackTitle = "Stale DB Track",
            artistName = null,
            artworkUrl = null,
            positionMs = 5_000L,
            durationMs = 120_000L,
            isPlaying = false,
            capturedServerMs = 49_000L,
        )
        assertEquals("Live Track", coord.state.value.windowTracks.firstOrNull()?.title)
        assertEquals(1L, coord.state.value.stateSeq)

        // 4. ACTIVE_SPEAKER re-broadcasts STATE_SYNC when a remote device joins Presence
        coord.becomeActiveSpeaker(
            epoch = 5L,
            track = ConnectQueueWindowItem("q-own", "V", "vid-own", title = "Own"),
            isPlaying = true,
            positionMs = 2_000L,
        )
        broadcasts.clear()
        coord.onRemoteDeviceJoined(setOf("dev-2"))
        assertEquals(0, broadcasts.size)
        coord.onRemoteDeviceJoined(setOf("dev-3"))
        assertEquals(1, broadcasts.count { it.first == ConnectEventNames.STATE_SYNC })
    }

    @Test
    fun requestTransferToDeviceTriggersHandoffOnTargetDevice() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcastsToC = mutableListOf<Pair<String, JsonObject>>()
        val transportA = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcastsToC.add(eventName to payload)
                return true
            }

            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coordA = ConnectSessionCoordinator(transportA, { 1_000L }, dispatcher = dispatcher)
        val coordC = ConnectSessionCoordinator(transportA, { 1_000L }, dispatcher = dispatcher)
        coordA.initialize("dev-a")
        coordC.initialize("dev-c")

        val syncPayload = json.parseToJsonElement(
            json.encodeToString(
                ConnectStateSync(
                    activeDeviceId = "dev-b",
                    handoffEpoch = 4L,
                    stateSeq = 1L,
                    isPlaying = true,
                    anchorPosMs = 20_000L,
                    anchorServerMs = 1_000L,
                    durationMs = 180_000L,
                    currentQueueItemId = "q1",
                    windowTracks = listOf(ConnectQueueWindowItem("q1", "V", "vid-1", title = "Track 1")),
                ),
            ),
        ).jsonObject
        coordA.onBroadcastReceived(ConnectEventNames.STATE_SYNC, syncPayload)
        coordC.onBroadcastReceived(ConnectEventNames.STATE_SYNC, syncPayload)

        // Device A transfers playback from Device B to Device C
        coordA.requestTransferToDevice("dev-c")
        val transferCmd = broadcastsToC.lastOrNull { it.first == ConnectEventNames.CMD }?.second
        coordC.onBroadcastReceived(ConnectEventNames.CMD, transferCmd!!)
        runCurrent()

        assertEquals(ConnectRole.ACTIVE_SPEAKER, coordC.state.value.role)
        assertEquals("dev-c", coordC.state.value.activeDeviceId)
        assertEquals(5L, coordC.state.value.handoffEpoch)
    }

    @Test
    fun doubleTapHandoffIsIdempotentAndQuarantineMidClaimIsNotBypassed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var claimCalls = 0
        val claimGate = kotlinx.coroutines.CompletableDeferred<HandoffClaimOutcome>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome {
                claimCalls++
                return claimGate.await()
            }
        }
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        coord.initialize("dev-2")

        // Double-tap handoff while HANDOFF_PENDING -> only 1 claimEpoch RPC is launched
        coord.requestHandoffToSelf()
        coord.requestHandoffToSelf()
        runCurrent()
        assertEquals(1, claimCalls)
        assertEquals(ConnectRole.HANDOFF_PENDING, coord.state.value.role)

        // Quarantine activates mid-claim -> winning claimEpoch does not break out of QUARANTINED
        coord.setQuarantined(true, "VAULT_PRIVATE")
        claimGate.complete(HandoffClaimOutcome.Won(2L))
        runCurrent()
        assertEquals(ConnectRole.QUARANTINED, coord.state.value.role)
    }

    @Test
    fun handoffClaimCancelsOptimisticRollbackJob() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        coord.initialize("dev-ctrl")
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-a",
                        handoffEpoch = 1L,
                        stateSeq = 1L,
                        isPlaying = false,
                        anchorPosMs = 0L,
                        anchorServerMs = 1_000L,
                    ),
                ),
            ).jsonObject,
        )
        coord.sendCommand(ConnectCommandType.PLAY)
        assertEquals(true, coord.state.value.isPlaying)

        // Another device wins epoch 2 before PLAY ack arrives
        coord.onAuthoritativeHandoffRow(ownerDeviceId = "dev-b", remoteEpoch = 2L)
        assertEquals(2L, coord.state.value.handoffEpoch)
        assertEquals("dev-b", coord.state.value.activeDeviceId)

        // 1,500ms later, rollbackJob must NOT revert epoch 2 back to epoch 1
        advanceTimeBy(ConnectSessionCoordinator.HANDOFF_ROLLBACK_MS + 100L)
        runCurrent()
        assertEquals(2L, coord.state.value.handoffEpoch)
        assertEquals("dev-b", coord.state.value.activeDeviceId)
    }

    @Test
    fun startSoloPlaybackClaimsPostgresEpochAndYieldsOnConflict() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var outcomeToReturn: HandoffClaimOutcome = HandoffClaimOutcome.Conflict(
            winnerDeviceId = "dev-other",
            winnerEpoch = 9L,
        )
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = outcomeToReturn
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 5_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-a")
        val track = ConnectQueueWindowItem("q1", "V", "vid-1", "Track 1", "Artist 1", durationMs = 180_000L)

        // Optimistic CLAIMING_EPOCH while RPC is in flight
        coord.startSoloPlayback(track = track, isPlaying = true, positionMs = 0L)
        assertEquals(ConnectRole.CLAIMING_EPOCH, coord.state.value.role)

        // Conflict with another device -> yields local audio and becomes CONTROLLER at epoch 9
        runCurrent()
        assertEquals(ConnectRole.CONTROLLER, coord.state.value.role)
        assertEquals(9L, coord.state.value.handoffEpoch)
        assertEquals("dev-other", coord.state.value.activeDeviceId)

        // Reset and verify Won promotes to ACTIVE_SPEAKER with server-minted epoch (e.g. 42)
        coord.initialize("dev-a")
        outcomeToReturn = HandoffClaimOutcome.Won(42L)
        coord.startSoloPlayback(track = track, isPlaying = true, positionMs = 1_000L)
        runCurrent()
        assertEquals(ConnectRole.ACTIVE_SPEAKER, coord.state.value.role)
        assertEquals(42L, coord.state.value.handoffEpoch)
    }

    @Test
    fun dormantHandoffHydratesAndResumesNextEpoch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var capturedExpectedEpoch = -1L
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome {
                capturedExpectedEpoch = expectedEpoch
                return HandoffClaimOutcome.Won(expectedEpoch + 1L)
            }
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 10_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-b")
        coord.hydrateDormantSnapshot(
            lastDeviceId = "dev-a",
            handoffEpoch = 7L,
            trackId = "vid-99",
            trackTitle = "Saved Track",
            artistName = "Artist",
            artworkUrl = null,
            positionMs = 45_000L,
            durationMs = 200_000L,
            capturedServerMs = 9_500L,
        )
        assertEquals(ConnectRole.DORMANT, coord.state.value.role)
        assertEquals(7L, coord.state.value.handoffEpoch)
        assertEquals(false, coord.state.value.isPlaying)

        coord.requestHandoffToSelf()
        runCurrent()
        assertEquals(7L, capturedExpectedEpoch)
        assertEquals(ConnectRole.ACTIVE_SPEAKER, coord.state.value.role)
        assertEquals(8L, coord.state.value.handoffEpoch)
    }

    @Test
    fun overlappingPendingMutationsComposeWithoutSeekbarSnapBack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val sentCmds = mutableListOf<ConnectCommand>()
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                if (eventName == ConnectEventNames.CMD) {
                    sentCmds.add(json.decodeFromJsonElement<ConnectCommand>(payload))
                }
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { nowMs },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-ctrl")

        // Receive initial playing state at 20_000ms
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 20_000L,
                        anchorServerMs = 10_000L,
                        durationMs = 180_000L,
                    ),
                ),
            ).jsonObject,
        )

        // User taps PAUSE, then 100ms later taps SEEK(90_000)
        coord.sendCommand(ConnectCommandType.PAUSE)
        nowMs += 100L
        coord.sendCommand(ConnectCommandType.SEEK, positionMs = 90_000L)
        advanceTimeBy(50L)
        runCurrent()

        assertEquals(false, coord.state.value.isPlaying)
        assertEquals(90_000L, coord.state.value.anchorPosMs)

        // Speaker ACKs PAUSE (seq=2) before SEEK finishes -> overlay must keep SEEK(90_000)!
        val pauseCmdId = sentCmds.first { it.type == ConnectCommandType.PAUSE }.cmdId
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 2L,
                        isPlaying = false,
                        anchorPosMs = 20_000L,
                        anchorServerMs = nowMs,
                        durationMs = 180_000L,
                        lastCmdId = pauseCmdId,
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(false, coord.state.value.isPlaying)
        assertEquals(90_000L, coord.state.value.anchorPosMs)
    }

    @Test
    fun bufferingFreezesDeadReckoningAndQueueHashMismatchTriggersFullRequest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(
            transport = transport,
            nowServerMs = { 5_000L },
            dispatcher = dispatcher,
        )
        coord.initialize("dev-ctrl")

        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 2L,
                        stateSeq = 3L,
                        isPlaying = true,
                        isBuffering = true,
                        anchorPosMs = 30_000L,
                        anchorServerMs = 5_000L,
                        durationMs = 180_000L,
                        queueHash = "deadbeef",
                    ),
                ),
            ).jsonObject,
        )

        // Velocity frozen at 30_000ms even 10s later while buffering
        assertEquals(30_000L, coord.state.value.computePlayheadMs(15_000L))
        // QUEUE_FULL_REQUEST was emitted because local queueHash != "deadbeef"
        assertTrue(broadcasts.any { it.first == ConnectEventNames.QUEUE_FULL_REQUEST })
    }

    @Test
    fun quarantineExitRestoresConfirmedRemoteStateAndResolvesQueueDeleteTrackId() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }

        // Controller quarantine enter + exit must not snap back to QUARANTINED on next sendCommand
        val ctrl = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        ctrl.initialize("dev-ctrl")
        ctrl.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 4L,
                        stateSeq = 1L,
                        isPlaying = false,
                        anchorPosMs = 0L,
                        anchorServerMs = 1_000L,
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(ConnectRole.CONTROLLER, ctrl.state.value.role)
        ctrl.setQuarantined(true, "VAULT_PRIVATE")
        assertEquals(ConnectRole.QUARANTINED, ctrl.state.value.role)
        ctrl.setQuarantined(false)
        assertEquals(ConnectRole.CONTROLLER, ctrl.state.value.role)
        assertEquals(null, ctrl.state.value.quarantineReason)

        ctrl.sendCommand(ConnectCommandType.PLAY)
        runCurrent()
        assertEquals(ConnectRole.CONTROLLER, ctrl.state.value.role)
        assertEquals(true, ctrl.state.value.isPlaying)

        // Active speaker resolves trackId for QUEUE_DELETE when controller omits trackId
        val spk = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        spk.initialize("dev-spk")
        val item = ConnectQueueWindowItem("q-del", "V", "vid-del", title = "Delete Me")
        spk.becomeActiveSpeaker(epoch = 2L, track = item, isPlaying = true, positionMs = 0L)
        val emittedEffects = mutableListOf<ContinuityEffect>()
        val collectJob = backgroundScope.launch {
            spk.effects.collect { emittedEffects.add(it) }
        }
        runCurrent()

        spk.onBroadcastReceived(
            ConnectEventNames.CMD,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectCommand(
                        cmdId = "c-del",
                        controllerDeviceId = "dev-ctrl",
                        targetDeviceId = "dev-spk",
                        expectedEpoch = 2L,
                        cmdSeq = 1L,
                        type = ConnectCommandType.QUEUE_DELETE,
                        queueItemId = "q-del",
                    ),
                ),
            ).jsonObject,
        )
        runCurrent()
        val applied = emittedEffects.filterIsInstance<ContinuityEffect.ApplyInboundCommand>().single()
        assertEquals("vid-del", applied.command.trackId)
        collectJob.cancel()
    }

    @Test
    fun c1FullUiWindowSurvivesSameVersionHeartbeatsAndRefreshesAtLookaheadWatermark() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        coord.initialize("dev-ctrl")

        // Build 55 ordered tracks
        val items = mutableListOf<ConnectQueueWindowItem>()
        var prevKey: String? = null
        for (i in 0 until 55) {
            val k = FractionalQueueEngine.keyBetween(prevKey, null)
            prevKey = k
            items.add(ConnectQueueWindowItem("q-$i", k, "vid-$i", title = "Track $i"))
        }
        val queueHash = FractionalQueueEngine.computeQueueHash(items)

        // Initial STATE_SYNC at queueVersion = 7, cursor = q-5 (so FULL_UI -5/+50 holds all 55 tracks)
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 3L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 1_000L,
                        anchorServerMs = nowMs,
                        currentQueueItemId = "q-5",
                        queueVersion = 7L,
                        queueHash = queueHash,
                        windowTracks = items.subList(4, 8),
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(QueueWindowHydration.PREVIEW_ONLY, coord.state.value.windowHydration)
        assertEquals(4, coord.state.value.windowTracks.size)

        // Hydrate full 55-track QUEUE_FULL_RESPONSE(version = 7)
        coord.onBroadcastReceived(
            ConnectEventNames.QUEUE_FULL_RESPONSE,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectQueueFullResponse(
                        targetDeviceId = "dev-ctrl",
                        handoffEpoch = 3L,
                        queueVersion = 7L,
                        queueHash = queueHash,
                        items = items,
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(QueueWindowHydration.FULL, coord.state.value.windowHydration)
        assertEquals(55, coord.state.value.windowTracks.size)

        // Stale QUEUE_FULL_RESPONSE(version = 6) must be ignored
        coord.onBroadcastReceived(
            ConnectEventNames.QUEUE_FULL_RESPONSE,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectQueueFullResponse(
                        targetDeviceId = "dev-ctrl",
                        handoffEpoch = 3L,
                        queueVersion = 6L,
                        queueHash = "stale",
                        items = items.take(2),
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(55, coord.state.value.windowTracks.size)

        // Three 10s STATE_SYNC heartbeats with 4-track preview must NOT shrink windowTracks
        broadcasts.clear()
        for (hb in 2L..4L) {
            nowMs += 10_000L
            coord.onBroadcastReceived(
                ConnectEventNames.STATE_SYNC,
                json.parseToJsonElement(
                    json.encodeToString(
                        ConnectStateSync(
                            activeDeviceId = "dev-spk",
                            handoffEpoch = 3L,
                            stateSeq = hb,
                            isPlaying = true,
                            anchorPosMs = hb * 10_000L,
                            anchorServerMs = nowMs,
                            currentQueueItemId = "q-5",
                            queueVersion = 7L,
                            queueHash = queueHash,
                            windowTracks = items.subList(4, 8),
                        ),
                    ),
                ).jsonObject,
            )
            assertEquals(55, coord.state.value.windowTracks.size)
            assertEquals(QueueWindowHydration.FULL, coord.state.value.windowHydration)
        }
        assertEquals(0, broadcasts.count { it.first == ConnectEventNames.QUEUE_FULL_REQUEST })

        // Slide cursor to index 46 (remaining lookahead = 54 - 46 = 8 < 10) -> triggers 1 QUEUE_FULL_REQUEST
        nowMs += 10_000L
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 3L,
                        stateSeq = 5L,
                        isPlaying = true,
                        anchorPosMs = 50_000L,
                        anchorServerMs = nowMs,
                        currentQueueItemId = "q-46",
                        queueVersion = 7L,
                        queueHash = queueHash,
                        windowTracks = items.subList(45, 49),
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(55, coord.state.value.windowTracks.size)
        assertEquals(1, broadcasts.count { it.first == ConnectEventNames.QUEUE_FULL_REQUEST })
    }

    @Test
    fun c7DuplicateTrackPublishesDistinctQueueItemOccurrence() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { 1_000L }, dispatcher = dispatcher)
        coord.initialize("dev-spk")

        val q1 = ConnectQueueWindowItem("q_1", "A", "song-x", title = "Song X")
        val q2 = ConnectQueueWindowItem("q_2", "B", "song-x", title = "Song X")
        coord.becomeActiveSpeaker(epoch = 2L, track = q1, isPlaying = true, positionMs = 0L)
        broadcasts.clear()

        // Advance to q_2 (same trackId "song-x", distinct queueItemId "q_2")
        coord.publishLocalPlayerState(
            isPlaying = true,
            isBuffering = false,
            positionMs = 0L,
            durationMs = 180_000L,
            volumePct = 100,
            currentQueueItemId = "q_2",
            currentTrack = q2,
        )

        assertEquals("q_2", coord.state.value.currentQueueItemId)
        val syncPayload = broadcasts.lastOrNull { it.first == ConnectEventNames.STATE_SYNC }?.second
        val decoded = json.decodeFromJsonElement<ConnectStateSync>(syncPayload!!)
        assertEquals("q_2", decoded.currentQueueItemId)
        assertEquals(2, coord.state.value.windowTracks.size)
    }

    @Test
    fun c2ReconciliationHeartbeatBroadcastsHardwareTruthNotDeadReckonedMath() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 32_000L
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        coord.initialize("dev-spk")
        val track = ConnectQueueWindowItem("q1", "V", "vid-1", title = "Song", durationMs = 180_000L)
        coord.becomeActiveSpeaker(epoch = 2L, track = track, isPlaying = true, positionMs = 32_000L)
        broadcasts.clear()

        // Advance clock by 10s so dead-reckoning projects 42_000 ms, while hardware stalled at 35_000 ms
        nowMs += 10_000L
        assertEquals(42_000L, coord.state.value.computePlayheadMs(nowMs))

        val hardwareSnapshot = HardwarePlaybackSnapshot(
            queueItemId = "q1",
            trackId = "vid-1",
            queueVersion = coord.state.value.queueVersion,
            positionMs = 35_000L,
            bufferedPositionMs = 36_000L,
            durationMs = 180_000L,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            sampledAtMonoMs = nowMs,
        )
        coord.emitReconciliationHeartbeat(hardwareSnapshot)

        val syncPayload = broadcasts.lastOrNull { it.first == ConnectEventNames.STATE_SYNC }?.second
        val decoded = json.decodeFromJsonElement<ConnectStateSync>(syncPayload!!)
        assertEquals(35_000L, decoded.anchorPosMs)
        assertEquals(35_000L, coord.state.value.anchorPosMs)
    }

    @Test
    fun c3BufferingFreezesPlayheadUntilReadyResumes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean = true
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        coord.initialize("dev-ctrl")

        // Playing at 10_000 ms -> enters buffering for 4_000 ms
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 1L,
                        isPlaying = true,
                        isBuffering = true,
                        anchorPosMs = 10_000L,
                        anchorServerMs = nowMs,
                        durationMs = 180_000L,
                    ),
                ),
            ).jsonObject,
        )
        nowMs += 4_000L
        assertEquals(10_000L, coord.state.value.computePlayheadMs(nowMs))

        // Resumes STATE_READY at 10_000 ms -> playhead immediately advances again
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 2L,
                        isPlaying = true,
                        isBuffering = false,
                        anchorPosMs = 10_000L,
                        anchorServerMs = nowMs,
                        durationMs = 180_000L,
                    ),
                ),
            ).jsonObject,
        )
        nowMs += 2_000L
        assertEquals(12_000L, coord.state.value.computePlayheadMs(nowMs))
    }

    @Test
    fun smallFullyHydratedQueueDoesNotSpamQueueFullRequest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val transport = object : ConnectTransportPort {
            override fun broadcast(eventName: String, payload: JsonObject): Boolean {
                broadcasts.add(eventName to payload)
                return true
            }
            override suspend fun claimEpoch(
                expectedEpoch: Long,
                deviceId: String,
                trackId: String?,
                positionMs: Long,
                durationMs: Long?,
                sourceContext: String,
                sourceId: String?,
                trackTitle: String?,
                artistName: String?,
                artworkUrl: String?,
            ): HandoffClaimOutcome = HandoffClaimOutcome.Won(expectedEpoch + 1L)
        }
        val coord = ConnectSessionCoordinator(transport, { nowMs }, dispatcher = dispatcher)
        coord.initialize("dev-ctrl")

        val items = (0 until 5).map { i ->
            ConnectQueueWindowItem("q-$i", ('A' + i).toString(), "vid-$i", title = "Track $i")
        }
        val hash = FractionalQueueEngine.computeQueueHash(items)

        // Hydrate full 5-track queue (<= LOOKAHEAD_WATERMARK)
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 1L,
                        isPlaying = true,
                        anchorPosMs = 0L,
                        anchorServerMs = nowMs,
                        currentQueueItemId = "q-0",
                        queueVersion = 3L,
                        queueHash = hash,
                        windowTracks = items,
                    ),
                ),
            ).jsonObject,
        )
        coord.onBroadcastReceived(
            ConnectEventNames.QUEUE_FULL_RESPONSE,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectQueueFullResponse(
                        targetDeviceId = "dev-ctrl",
                        handoffEpoch = 1L,
                        queueVersion = 3L,
                        queueHash = hash,
                        items = items,
                    ),
                ),
            ).jsonObject,
        )
        broadcasts.clear()

        // Subsequent heartbeats with matching hash must emit ZERO QUEUE_FULL_REQUESTs
        nowMs += 10_000L
        coord.onBroadcastReceived(
            ConnectEventNames.STATE_SYNC,
            json.parseToJsonElement(
                json.encodeToString(
                    ConnectStateSync(
                        activeDeviceId = "dev-spk",
                        handoffEpoch = 1L,
                        stateSeq = 2L,
                        isPlaying = true,
                        anchorPosMs = 10_000L,
                        anchorServerMs = nowMs,
                        currentQueueItemId = "q-3",
                        queueVersion = 3L,
                        queueHash = hash,
                        windowTracks = items.subList(2, 5),
                    ),
                ),
            ).jsonObject,
        )
        assertEquals(0, broadcasts.count { it.first == ConnectEventNames.QUEUE_FULL_REQUEST })
    }
}
