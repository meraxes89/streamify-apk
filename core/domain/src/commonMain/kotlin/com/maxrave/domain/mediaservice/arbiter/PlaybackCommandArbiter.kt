package com.maxrave.domain.mediaservice.arbiter

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeSource

/**
 * Synchronous, single-writer local playback command arbiter.
 *
 * MUST be invoked on the playback control thread (Main Looper on Android,
 * `Desktop-Player-Thread` on Desktop, Main on iOS/WasmJS) so transport mutations
 * never incur an async dispatch hop (preventing P0-3 regressions).
 */
class PlaybackCommandArbiter(
    private val auditLog: CommandAuditLog = CommandAuditLog(),
    private val maxIdempotencyKeys: Int = DEFAULT_IDEMPOTENCY_CAPACITY,
    private val monotonicMillis: () -> Long = defaultMonotonicClock(),
) {
    private val _activeLease = MutableStateFlow(PlaybackLease.NONE)
    val activeLease: StateFlow<PlaybackLease> = _activeLease.asStateFlow()

    private val _queueEpoch = MutableStateFlow(0L)
    val queueEpoch: StateFlow<Long> = _queueEpoch.asStateFlow()

    var commandSeq: Long = 0L
        private set

    var sessionActive: Boolean = true

    /** True while the arbiter is synchronously invoking an accepted command handler. */
    var isInDispatch: Boolean = false
        private set

    private val recentIdempotencyKeys = ArrayDeque<String>()

    fun dispatch(
        envelope: CommandEnvelope,
        execute: () -> Unit = {},
    ): CommandResult {
        val ts = monotonicMillis()
        val leaseBefore = _activeLease.value
        val epochBefore = _queueEpoch.value
        val cmd = envelope.command

        val isLeaseControl =
            cmd is PlaybackCommand.AcquireLease ||
                cmd is PlaybackCommand.ReleaseLease ||
                cmd is PlaybackCommand.TransferToLocal
        if (!sessionActive && !isLeaseControl) {
            return reject(ts, envelope, leaseBefore, epochBefore, RejectReason.SESSION_INACTIVE)
        }

        val idemKey = envelope.idempotencyKey
        if (idemKey != null && recentIdempotencyKeys.contains(idemKey)) {
            return reject(ts, envelope, leaseBefore, epochBefore, RejectReason.DUPLICATE_IDEMPOTENCY_KEY)
        }

        return when (val decision = PlaybackArbitrationPolicy.evaluate(leaseBefore, envelope, epochBefore)) {
            is ArbitrationDecision.Deny -> {
                reject(ts, envelope, leaseBefore, epochBefore, decision.reason)
            }

            is ArbitrationDecision.Allow -> {
                val seq = ++commandSeq
                val newEpoch = if (cmd.isQueueMutation) epochBefore + 1L else epochBefore
                decision.newLease?.let { _activeLease.value = it }
                if (newEpoch != epochBefore) {
                    _queueEpoch.value = newEpoch
                }
                if (idemKey != null) {
                    recordIdempotencyKey(idemKey)
                }
                val wasInDispatch = isInDispatch
                isInDispatch = true
                try {
                    execute()
                } finally {
                    isInDispatch = wasInDispatch
                }
                auditLog.record(
                    CommandAuditEntry(
                        tsMonoMs = ts,
                        seq = seq,
                        queueEpoch = newEpoch,
                        source = envelope.source,
                        commandName = cmd.name,
                        activeLease = _activeLease.value,
                        accepted = true,
                    ),
                )
                CommandResult.Accepted(commandSeq = seq, queueEpoch = newEpoch)
            }
        }
    }

    fun auditSnapshot(): List<CommandAuditEntry> = auditLog.snapshot()

    private fun reject(
        tsMonoMs: Long,
        envelope: CommandEnvelope,
        lease: PlaybackLease,
        epoch: Long,
        reason: RejectReason,
    ): CommandResult.Rejected {
        auditLog.record(
            CommandAuditEntry(
                tsMonoMs = tsMonoMs,
                seq = commandSeq,
                queueEpoch = epoch,
                source = envelope.source,
                commandName = envelope.command.name,
                activeLease = lease,
                accepted = false,
                rejectReason = reason,
            ),
        )
        return CommandResult.Rejected(
            reason = reason,
            activeLease = lease,
            currentQueueEpoch = epoch,
        )
    }

    private fun recordIdempotencyKey(key: String) {
        recentIdempotencyKeys.addLast(key)
        while (recentIdempotencyKeys.size > maxIdempotencyKeys) {
            recentIdempotencyKeys.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_IDEMPOTENCY_CAPACITY = 64

        private fun defaultMonotonicClock(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            return { mark.elapsedNow().inWholeMilliseconds }
        }
    }
}
