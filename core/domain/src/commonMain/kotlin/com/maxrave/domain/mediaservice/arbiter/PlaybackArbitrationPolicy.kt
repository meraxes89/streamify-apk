package com.maxrave.domain.mediaservice.arbiter

/** Result of evaluating a [CommandEnvelope] against the active [PlaybackLease] and queue epoch. */
sealed interface ArbitrationDecision {
    /**
     * Command is permitted. When [newLease] is non-null, the arbiter atomically transitions
     * to [newLease] before executing the command.
     */
    data class Allow(
        val newLease: PlaybackLease? = null,
    ) : ArbitrationDecision

    data class Deny(
        val reason: RejectReason,
    ) : ArbitrationDecision
}

/**
 * Pure table-driven lease & writer arbitration policy shared across all KMP targets.
 *
 * Centralizes rules that would otherwise be scattered across UI, MediaSession, and
 * the four feature bridges.
 */
object PlaybackArbitrationPolicy {
    fun evaluate(
        activeLease: PlaybackLease,
        envelope: CommandEnvelope,
        currentQueueEpoch: Long,
    ): ArbitrationDecision {
        val cmd = envelope.command
        val src = envelope.source

        // Explicit lease transitions
        when (cmd) {
            is PlaybackCommand.AcquireLease -> return evaluateAcquire(activeLease, src, cmd.lease)
            is PlaybackCommand.ReleaseLease -> return evaluateRelease(activeLease, src, cmd.lease)
            is PlaybackCommand.TransferToLocal -> {
                val allowedSource = src == CommandSource.UI || src == CommandSource.CONNECT || src == CommandSource.SYSTEM_INTERNAL
                val allowedLease = activeLease == PlaybackLease.CONNECT_REMOTE_CONTROLLER || activeLease == PlaybackLease.NONE
                return if (allowedSource && allowedLease) {
                    val nextLease = if (activeLease == PlaybackLease.CONNECT_REMOTE_CONTROLLER) PlaybackLease.NONE else null
                    ArbitrationDecision.Allow(newLease = nextLease)
                } else {
                    ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
                }
            }
            else -> Unit
        }

        val leaseDecision =
            when (activeLease) {
                PlaybackLease.NONE -> ArbitrationDecision.Allow()
                PlaybackLease.VAULT_QUARANTINE -> evaluateVaultLease(src, cmd)
                PlaybackLease.CONNECT_REMOTE_CONTROLLER -> evaluateConnectLease(src)
                PlaybackLease.LISTEN_TOGETHER_GUEST -> evaluateListenTogetherLease(src, cmd)
                PlaybackLease.WRAPPED_SOUNDTRACK -> evaluateWrappedLease(src, cmd)
            }
        if (leaseDecision is ArbitrationDecision.Deny) {
            return leaseDecision
        }

        // CAS fencing for index-sensitive queue mutations
        if (cmd.isIndexSensitiveQueueMutation &&
            envelope.expectedQueueEpoch != null &&
            envelope.expectedQueueEpoch != currentQueueEpoch
        ) {
            return ArbitrationDecision.Deny(RejectReason.STALE_QUEUE_EPOCH)
        }

        return leaseDecision
    }

    private fun evaluateAcquire(
        activeLease: PlaybackLease,
        source: CommandSource,
        targetLease: PlaybackLease,
    ): ArbitrationDecision {
        if (targetLease == PlaybackLease.NONE) {
            return ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
        val ownerMatches =
            source == CommandSource.SYSTEM_INTERNAL ||
                when (targetLease) {
                    PlaybackLease.VAULT_QUARANTINE -> source == CommandSource.VAULT
                    PlaybackLease.WRAPPED_SOUNDTRACK -> source == CommandSource.WRAPPED
                    PlaybackLease.LISTEN_TOGETHER_GUEST -> source == CommandSource.LISTEN_TOGETHER
                    PlaybackLease.CONNECT_REMOTE_CONTROLLER -> source == CommandSource.CONNECT
                    PlaybackLease.NONE -> false
                }
        if (!ownerMatches) {
            return ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
        return if (activeLease == PlaybackLease.NONE || activeLease == targetLease) {
            ArbitrationDecision.Allow(newLease = targetLease)
        } else if (activeLease == PlaybackLease.WRAPPED_SOUNDTRACK && targetLease == PlaybackLease.VAULT_QUARANTINE) {
            // Private Vault quarantine may preempt a temporary Wrapped soundtrack.
            ArbitrationDecision.Allow(newLease = targetLease)
        } else {
            ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
    }

    private fun evaluateRelease(
        activeLease: PlaybackLease,
        source: CommandSource,
        targetLease: PlaybackLease,
    ): ArbitrationDecision {
        if (activeLease == PlaybackLease.NONE) {
            return ArbitrationDecision.Allow(newLease = PlaybackLease.NONE)
        }
        if (activeLease != targetLease) {
            return ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
        val authorized =
            source == CommandSource.SYSTEM_INTERNAL ||
                when (targetLease) {
                    PlaybackLease.VAULT_QUARANTINE -> source == CommandSource.VAULT
                    PlaybackLease.WRAPPED_SOUNDTRACK -> source == CommandSource.WRAPPED || source == CommandSource.UI
                    PlaybackLease.LISTEN_TOGETHER_GUEST -> source == CommandSource.LISTEN_TOGETHER || source == CommandSource.UI
                    PlaybackLease.CONNECT_REMOTE_CONTROLLER -> source == CommandSource.CONNECT || source == CommandSource.UI
                    PlaybackLease.NONE -> true
                }
        return if (authorized) {
            ArbitrationDecision.Allow(newLease = PlaybackLease.NONE)
        } else {
            ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
    }

    private fun evaluateVaultLease(
        source: CommandSource,
        command: PlaybackCommand,
    ): ArbitrationDecision =
        when {
            source == CommandSource.VAULT || source == CommandSource.SYSTEM_INTERNAL -> ArbitrationDecision.Allow()
            (source == CommandSource.UI || source == CommandSource.MEDIA_SESSION) &&
                (
                    command is PlaybackCommand.Pause ||
                        command is PlaybackCommand.Stop ||
                        command is PlaybackCommand.SeekTo ||
                        command is PlaybackCommand.SetVolume
                ) -> ArbitrationDecision.Allow()
            else -> ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }

    private fun evaluateConnectLease(source: CommandSource): ArbitrationDecision =
        when (source) {
            CommandSource.CONNECT, CommandSource.SYSTEM_INTERNAL -> ArbitrationDecision.Allow()
            else -> ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }

    private fun evaluateListenTogetherLease(
        source: CommandSource,
        command: PlaybackCommand,
    ): ArbitrationDecision =
        when {
            source == CommandSource.LISTEN_TOGETHER || source == CommandSource.SYSTEM_INTERNAL -> ArbitrationDecision.Allow()
            (source == CommandSource.UI || source == CommandSource.MEDIA_SESSION) &&
                command is PlaybackCommand.SetVolume -> ArbitrationDecision.Allow()
            else -> ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }

    private fun evaluateWrappedLease(
        source: CommandSource,
        command: PlaybackCommand,
    ): ArbitrationDecision =
        when {
            source == CommandSource.WRAPPED || source == CommandSource.SYSTEM_INTERNAL -> ArbitrationDecision.Allow()
            source == CommandSource.UI &&
                (
                    command is PlaybackCommand.Pause ||
                        command is PlaybackCommand.SeekTo ||
                        command is PlaybackCommand.SetVolume
                ) -> ArbitrationDecision.Allow()
            // Auto-yield: explicit user playback atomically revokes WRAPPED_SOUNDTRACK.
            source == CommandSource.UI &&
                (
                    command is PlaybackCommand.ReplaceQueue ||
                        command is PlaybackCommand.Play ||
                        command is PlaybackCommand.PlayIndex
                ) -> ArbitrationDecision.Allow(newLease = PlaybackLease.NONE)
            else -> ArbitrationDecision.Deny(RejectReason.LEASE_CONFLICT)
        }
}
