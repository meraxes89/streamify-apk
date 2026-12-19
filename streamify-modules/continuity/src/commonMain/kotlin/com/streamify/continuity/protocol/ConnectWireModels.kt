package com.streamify.continuity.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object ConnectEventNames {
    const val STATE_SYNC = "connect_state_sync"
    const val CMD = "connect_cmd"
    const val HANDOFF_INTENT = "connect_handoff_intent"
    const val HANDOFF_CLAIM = "connect_handoff_claim"
    const val QUEUE_DELTA = "connect_queue_delta"
    const val QUEUE_FULL_REQUEST = "connect_queue_full_req"
    const val QUEUE_FULL_RESPONSE = "connect_queue_full_res"
}

@Serializable
enum class ConnectRepeatMode {
    OFF,
    ONE,
    ALL,
}

@Serializable
enum class ConnectCommandType {
    PLAY,
    PAUSE,
    SEEK,
    SKIP_NEXT,
    SKIP_PREV,
    PLAY_TRACK,
    SET_SHUFFLE,
    SET_REPEAT,
    SET_VOLUME,
    QUEUE_INSERT,
    QUEUE_MOVE,
    QUEUE_DELETE,
    SET_QUEUE,
    TRANSFER_TO_DEVICE,
}

@Serializable
data class ConnectQueueWindowItem(
    @SerialName("qid") val queueItemId: String,
    @SerialName("sk") val sortKey: String,
    @SerialName("tid") val trackId: String,
    @SerialName("t") val title: String = "",
    @SerialName("a") val artist: String = "",
    @SerialName("art") val artworkUrl: String? = null,
    @SerialName("dur") val durationMs: Long = 0L,
)

@Serializable
data class ConnectCommand(
    @SerialName("v") val v: Int = 1,
    @SerialName("cid") val cmdId: String,
    @SerialName("from") val controllerDeviceId: String,
    @SerialName("to") val targetDeviceId: String,
    @SerialName("ep") val expectedEpoch: Long,
    @SerialName("cseq") val cmdSeq: Long,
    @SerialName("type") val type: ConnectCommandType,
    @SerialName("pos") val positionMs: Long? = null,
    @SerialName("vol") val volumePct: Int? = null,
    @SerialName("shuf") val shuffleEnabled: Boolean? = null,
    @SerialName("rep") val repeatMode: ConnectRepeatMode? = null,
    @SerialName("tid") val trackId: String? = null,
    @SerialName("qid") val queueItemId: String? = null,
    @SerialName("sk") val sortKey: String? = null,
    @SerialName("sc") val sourceContext: String? = null,
    @SerialName("sid") val sourceId: String? = null,
    @SerialName("items") val items: List<ConnectQueueWindowItem> = emptyList(),
    @SerialName("tsum") val trackSummary: ConnectQueueWindowItem? = null,
)

/**
 * Compact (< 1.5 KB) authoritative state broadcast emitted only on state transitions.
 */
@Serializable
data class ConnectStateSync(
    @SerialName("v") val v: Int = 1,
    @SerialName("dev") val activeDeviceId: String,
    @SerialName("ep") val handoffEpoch: Long,
    @SerialName("seq") val stateSeq: Long,
    @SerialName("play") val isPlaying: Boolean,
    @SerialName("buf") val isBuffering: Boolean = false,
    @SerialName("rate") val playbackRate: Float = 1.0f,
    @SerialName("vol") val volumePct: Int = 100,
    @SerialName("apos") val anchorPosMs: Long,
    @SerialName("ats") val anchorServerMs: Long,
    @SerialName("dur") val durationMs: Long = 0L,
    @SerialName("cqid") val currentQueueItemId: String? = null,
    @SerialName("sc") val sourceContext: String = "unknown",
    @SerialName("sid") val sourceId: String? = null,
    @SerialName("ctok") val continuationToken: String? = null,
    @SerialName("qv") val queueVersion: Long = 0L,
    @SerialName("qh") val queueHash: String = "0",
    @SerialName("cidx") val currentIndex: Int = 0,
    @SerialName("shuf") val shuffleEnabled: Boolean = false,
    @SerialName("rep") val repeatMode: ConnectRepeatMode = ConnectRepeatMode.OFF,
    @SerialName("win") val windowTracks: List<ConnectQueueWindowItem> = emptyList(),
    @SerialName("lcid") val lastCmdId: String? = null,
)

@Serializable
data class ConnectHandoffIntent(
    @SerialName("v") val v: Int = 1,
    @SerialName("iid") val intentId: String,
    @SerialName("prov") val provisionalOwnerDeviceId: String,
    @SerialName("ep") val baseEpoch: Long,
    @SerialName("ts") val sentServerMs: Long,
)

@Serializable
data class ConnectHandoffClaim(
    @SerialName("v") val v: Int = 1,
    @SerialName("owner") val newOwnerDeviceId: String,
    @SerialName("ep") val newEpoch: Long,
    @SerialName("ts") val sentServerMs: Long,
    @SerialName("tid") val trackId: String? = null,
    @SerialName("qid") val queueItemId: String? = null,
    @SerialName("tsum") val trackSummary: ConnectQueueWindowItem? = null,
    @SerialName("apos") val anchorPosMs: Long = 0L,
    @SerialName("play") val shouldPlay: Boolean = true,
    @SerialName("qv") val queueVersion: Long = 0L,
)

@Serializable
enum class QueueDeltaOpType {
    INSERT,
    MOVE,
    DELETE,
}

@Serializable
data class ConnectQueueDeltaOp(
    @SerialName("qv") val queueVersion: Long,
    @SerialName("op") val op: QueueDeltaOpType,
    @SerialName("item") val item: ConnectQueueWindowItem,
)

@Serializable
data class ConnectQueueDeltaBatch(
    @SerialName("v") val v: Int = 1,
    @SerialName("ep") val handoffEpoch: Long,
    @SerialName("ops") val ops: List<ConnectQueueDeltaOp>,
    @SerialName("qh") val resultingHash: String,
)

@Serializable
data class ConnectQueueFullRequest(
    @SerialName("v") val v: Int = 1,
    @SerialName("from") val requesterDeviceId: String,
    @SerialName("ep") val handoffEpoch: Long,
)

@Serializable
data class ConnectQueueFullResponse(
    @SerialName("v") val v: Int = 1,
    @SerialName("to") val targetDeviceId: String,
    @SerialName("ep") val handoffEpoch: Long,
    @SerialName("qv") val queueVersion: Long,
    @SerialName("qh") val queueHash: String,
    @SerialName("items") val items: List<ConnectQueueWindowItem>,
)
