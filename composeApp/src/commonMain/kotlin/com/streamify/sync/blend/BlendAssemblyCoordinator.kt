package com.streamify.sync.blend

import com.streamify.blend.contract.BlendAssemblyInput
import com.streamify.blend.contract.BlendAssemblyResult
import com.streamify.blend.contract.BlendImpressionEntry
import com.streamify.blend.contract.BlendMemberInput
import com.streamify.blend.contract.BlendOverlayV1
import com.streamify.blend.contract.BridgeSeedQuery
import com.streamify.blend.contract.ExternalBridgeTrack
import com.streamify.blend.engine.BlendAssembler
import com.streamify.blend.engine.BlendBridgePlanner
import com.streamify.brain.adapter.CapsuleExportCoordinator
import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.supabase.v5.BlendBootstrapDto
import com.streamify.supabase.v5.BlendSlateTrackPayloadDto
import com.streamify.supabase.v5.PlaneHBlendClient
import com.streamify.supabase.v5.RpcResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Port for fetching live `RDAMVM<videoId>` bridge tracks (e.g. via `HybridCatalogAdapter` /
 * `PlaylistRepository.getRadio`) with a hard 1,200ms host timeout.
 */
fun interface BlendBridgeFetcher {
    suspend fun fetchBridgeTracks(query: BridgeSeedQuery): List<ExternalBridgeTrack>
}

sealed interface BlendAssemblyOutcome {
    data class Committed(
        val playlistId: String,
        val blendEpoch: Long,
        val matchPct: Int,
    ) : BlendAssemblyOutcome

    data class AlreadyFresh(
        val playlistId: String,
        val blendEpoch: Long,
    ) : BlendAssemblyOutcome

    data class InsufficientSignal(
        val reason: String,
    ) : BlendAssemblyOutcome

    data class Failed(
        val message: String,
    ) : BlendAssemblyOutcome
}

/**
 * Host orchestrator (B3 <-> B2/B5 bridge) in `composeApp`:
 * 1. Ensures local user's B1 capsule is fresh (`ensureFreshCapsuleForBlend`).
 * 2. Calls `prepareBlendAssembly` + downloads peer capsules in parallel (local user read in-memory).
 * 3. Runs pure `BlendBridgePlanner.plan()` and fetches <= 3 RDAMVM radio bridges (`1,200ms` timeout).
 * 4. Runs pure `BlendAssembler.assemble()`.
 * 5. Commits via `commitBlendSlate` with 1x `EPOCH_CONFLICT` retry, updates [BlendOverlayStore],
 *    and invokes [onSlateCommitted] (`PlaylistSyncEngine.syncPlaylistImmediate`).
 */
class BlendAssemblyCoordinator(
    private val client: PlaneHBlendClient,
    private val capsuleCoordinator: CapsuleExportCoordinator,
    private val overlayStore: BlendOverlayStore,
    private val currentUserIdProvider: () -> String?,
    private val nowEpochMsProvider: () -> Long,
    private val bridgeFetcher: BlendBridgeFetcher = BlendBridgeFetcher { emptyList() },
    private val gzipDecompress: (ByteArray) -> ByteArray = { it },
    private val onSlateCommitted: suspend (String) -> Unit = {},
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    suspend fun assembleAndCommit(playlistId: String): BlendAssemblyOutcome {
        capsuleCoordinator.ensureFreshCapsuleForBlend()

        for (attempt in 0..1) {
            val bootstrap =
                when (val bootstrapResult = client.prepareBlendAssembly(playlistId)) {
                    is RpcResult.Ok -> bootstrapResult.data
                    is RpcResult.TransientFailure ->
                        return BlendAssemblyOutcome.Failed(bootstrapResult.message)
                    is RpcResult.TerminalError ->
                        return BlendAssemblyOutcome.Failed("${bootstrapResult.errorCode}: ${bootstrapResult.message}")
                    is RpcResult.Unauthorized ->
                        return BlendAssemblyOutcome.Failed("Unauthorized: ${bootstrapResult.reason}")
                    else ->
                        return BlendAssemblyOutcome.Failed("prepare_blend_assembly failed")
                }

            if (bootstrap.status != "OK" || bootstrap.memberSetHash.isNullOrBlank()) {
                return BlendAssemblyOutcome.Failed("Unexpected bootstrap status: ${bootstrap.status}")
            }

            val members = loadMemberCapsules(bootstrap)
            val serverVetoes = bootstrap.vetoedTrackIds.toSet()
            val bridgeQueries = BlendBridgePlanner.plan(members, serverVetoes)
            val externalBridges =
                if (bridgeQueries.isEmpty()) {
                    emptyList()
                } else {
                    withTimeoutOrNull(BRIDGE_TIMEOUT_MS) {
                        coroutineScope {
                            bridgeQueries
                                .map { q -> async { bridgeFetcher.fetchBridgeTracks(q) } }
                                .awaitAll()
                                .flatten()
                        }
                    }.orEmpty()
                }

            val utcDateIso = formatEpochMsUtcDate(nowEpochMsProvider())
            val input =
                BlendAssemblyInput(
                    playlistId = playlistId,
                    memberSetHash = bootstrap.memberSetHash!!,
                    utcDateIso = utcDateIso,
                    members = members,
                    serverVetoedTrackIds = serverVetoes,
                    impressionHistory =
                        bootstrap.impressionHistory.map {
                            BlendImpressionEntry(
                                trackId = it.trackId,
                                lastServedDateIso = it.lastServedDate,
                                serveStreak = it.serveStreak,
                            )
                        },
                    externalBridgeCandidates = externalBridges,
                )

            val (assembled, payloadTracks, overlayJson) =
                withContext(Dispatchers.Default) {
                    val slate =
                        when (val result = BlendAssembler.assemble(input)) {
                            is BlendAssemblyResult.InsufficientSignal -> {
                                return@withContext Triple(null, emptyList<BlendSlateTrackPayloadDto>(), null)
                            }
                            is BlendAssemblyResult.Success -> result.slate
                        }
                    val tracksPayload =
                        slate.tracks.map { track ->
                            BlendSlateTrackPayloadDto(
                                videoId = track.videoId,
                                title = track.meta.title,
                                artistName = track.meta.artistName,
                                albumName = track.meta.albumName,
                                durationSec = track.meta.durationSec,
                                thumbUrl = track.meta.thumbUrl,
                                primaryContributor = track.primaryContributor,
                            )
                        }
                    val oJson = json.encodeToJsonElement(BlendOverlayV1.serializer(), slate.overlay).jsonObject
                    Triple(slate, tracksPayload, oJson)
                }
            if (assembled == null || overlayJson == null) {
                val reason = (BlendAssembler.assemble(input) as? BlendAssemblyResult.InsufficientSignal)?.reason
                    ?: "Insufficient taste signal"
                return BlendAssemblyOutcome.InsufficientSignal(reason)
            }

            val commitDto =
                when (
                    val commitRes =
                        client.commitBlendSlate(
                            playlistId = playlistId,
                            expectedEpoch = bootstrap.blendEpoch,
                            tracks = payloadTracks,
                            overlayV1 = overlayJson,
                            matchPct = assembled.matchPct,
                        )
                ) {
                    is RpcResult.Ok -> commitRes.data
                    is RpcResult.TransientFailure ->
                        return BlendAssemblyOutcome.Failed(commitRes.message)
                    is RpcResult.TerminalError ->
                        return BlendAssemblyOutcome.Failed("${commitRes.errorCode}: ${commitRes.message}")
                    is RpcResult.Unauthorized ->
                        return BlendAssemblyOutcome.Failed("Unauthorized: ${commitRes.reason}")
                    else ->
                        return BlendAssemblyOutcome.Failed("commit_blend_slate failed")
                }

            when (commitDto.status) {
                "OK", "APPLIED" -> {
                    val newEpoch = commitDto.blendEpoch ?: (bootstrap.blendEpoch + 1L)
                    overlayStore.upsertOverlay(
                        BlendSessionOverlay(
                            playlistId = playlistId,
                            status = "active",
                            blendEpoch = newEpoch,
                            matchPct = assembled.matchPct,
                            overlayV1 = overlayJson,
                            lastAssembledAt = utcDateIso,
                        ),
                    )
                    onSlateCommitted(playlistId)
                    return BlendAssemblyOutcome.Committed(
                        playlistId = playlistId,
                        blendEpoch = newEpoch,
                        matchPct = assembled.matchPct,
                    )
                }
                "EPOCH_CONFLICT" -> {
                    if (attempt == 1) {
                        return BlendAssemblyOutcome.AlreadyFresh(
                            playlistId = playlistId,
                            blendEpoch = commitDto.blendEpoch ?: bootstrap.blendEpoch,
                        )
                    }
                    // Retry once on EPOCH_CONFLICT (e.g. concurrent member join).
                }
                else -> {
                    return BlendAssemblyOutcome.Failed("Unexpected commit status: ${commitDto.status}")
                }
            }
        }
        return BlendAssemblyOutcome.Failed("Exceeded Blend assembly retry budget")
    }

    private suspend fun loadMemberCapsules(bootstrap: BlendBootstrapDto): List<BlendMemberInput> =
        coroutineScope {
            val selfUid = currentUserIdProvider()
            bootstrap.members
                .map { head ->
                    async {
                        val capsule =
                            if (selfUid != null && head.userId == selfUid) {
                                capsuleCoordinator.getOrDistillLocalCapsule()
                            } else if (head.capsuleRev != null && head.storagePath != null) {
                                try {
                                    val bytes = client.downloadPeerCapsule(head.userId).getOrThrow()
                                    withContext(Dispatchers.Default) {
                                        val rawJson = gzipDecompress(bytes).decodeToString()
                                        json.decodeFromString(TasteCapsuleV1.serializer(), rawJson)
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    null
                                }
                            } else {
                                null
                            }
                        BlendMemberInput(
                            userId = head.userId,
                            displayName = head.displayName,
                            capsule = capsule,
                        )
                    }
                }.awaitAll()
        }

    companion object {
        const val BRIDGE_TIMEOUT_MS = 1_200L

        /** Pure UTC `YYYY-MM-DD` formatter using Howard Hinnant's civil-from-days formula. */
        internal fun formatEpochMsUtcDate(epochMs: Long): String {
            val days = epochMs / 86_400_000L
            val z = days + 719468L
            val era = (if (z >= 0L) z else z - 146096L) / 146097L
            val doe = z - era * 146097L
            val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
            val y = yoe + era * 400L
            val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
            val mp = (5L * doy + 2L) / 153L
            val d = doy - (153L * mp + 2L) / 5L + 1L
            val m = mp + if (mp < 10L) 3L else -9L
            val year = y + if (m <= 2L) 1L else 0L
            val mm = m.toString().padStart(2, '0')
            val dd = d.toString().padStart(2, '0')
            return "$year-$mm-$dd"
        }
    }
}