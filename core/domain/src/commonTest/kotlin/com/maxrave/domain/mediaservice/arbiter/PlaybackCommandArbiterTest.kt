package com.maxrave.domain.mediaservice.arbiter

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.PlayerError
import com.maxrave.domain.mediaservice.roles.MutablePlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackUiEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Pure multiplatform unit tests for S06 Part 2 PR 1 (`PlaybackCommandArbiter`,
 * `PlaybackArbitrationPolicy`, `CommandAuditLog`, and `MutablePlaybackEventBus`).
 */
class PlaybackCommandArbiterTest {
    private val sampleItems = listOf(GenericMediaItem.EMPTY)

    @Test
    fun p2_t1_dispatchExecutesSynchronouslyWithMonotonicSequenceAndBypassFlag() {
        var clock = 100L
        val arbiter = PlaybackCommandArbiter(monotonicMillis = { clock++ })
        var executed = false
        var sawInDispatch = false

        val res =
            arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.Play)) {
                executed = true
                sawInDispatch = arbiter.isInDispatch
            }

        assertTrue(executed)
        assertTrue(sawInDispatch)
        assertFalse(arbiter.isInDispatch)
        val accepted = assertIs<CommandResult.Accepted>(res)
        assertEquals(1L, accepted.commandSeq)
        assertEquals(0L, accepted.queueEpoch)

        val second = assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.Pause)))
        assertEquals(2L, second.commandSeq)
    }

    @Test
    fun p2_t2_vaultQuarantineAllowsOnlyVaultAndSafeInterrupts() {
        val arbiter = PlaybackCommandArbiter()
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.AcquireLease(PlaybackLease.VAULT_QUARANTINE))),
        )
        assertEquals(PlaybackLease.VAULT_QUARANTINE, arbiter.activeLease.value)

        // Vault owns all mutations
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReplaceQueue(sampleItems))))

        // UI & MediaSession may only pause/stop/seek/volume
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.Pause)))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.Stop)))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.SeekTo(1_000L))))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SetVolume(0.5f))))

        // External writers and PLAY/ReplaceQueue/TransferToLocal are rejected
        listOf(
            CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.Play),
            CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.ReplaceQueue(sampleItems)),
            CommandEnvelope(CommandSource.WIDGET, PlaybackCommand.Play),
            CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.AcquireLease(PlaybackLease.WRAPPED_SOUNDTRACK)),
            CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.ReplaceQueue(sampleItems)),
            CommandEnvelope(CommandSource.UI, PlaybackCommand.Play),
            CommandEnvelope(CommandSource.UI, PlaybackCommand.TransferToLocal),
        ).forEach { envelope ->
            val rejected = assertIs<CommandResult.Rejected>(arbiter.dispatch(envelope))
            assertEquals(RejectReason.LEASE_CONFLICT, rejected.reason)
            assertEquals(PlaybackLease.VAULT_QUARANTINE, rejected.activeLease)
        }

        // Only explicit Vault release exits quarantine
        assertIs<CommandResult.Rejected>(
            arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.ReleaseLease(PlaybackLease.VAULT_QUARANTINE))),
        )
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReleaseLease(PlaybackLease.VAULT_QUARANTINE))),
        )
        assertEquals(PlaybackLease.NONE, arbiter.activeLease.value)
    }

    @Test
    fun p2_t3_connectRemoteControllerBlocksLocalUntilTransferToLocal() {
        val arbiter = PlaybackCommandArbiter()
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.AcquireLease(PlaybackLease.CONNECT_REMOTE_CONTROLLER))),
        )

        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.WIDGET, PlaybackCommand.Play)))
        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.Play)))
        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.ReplaceQueue(sampleItems))))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.SeekTo(5_000L))))

        // UI TransferToLocal atomically releases the lease
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.TransferToLocal)))
        assertEquals(PlaybackLease.NONE, arbiter.activeLease.value)
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.Play)))
    }

    @Test
    fun p2_t4_listenTogetherGuestAllowsOnlyLocalVolumeForUiAndMediaSession() {
        val arbiter = PlaybackCommandArbiter()
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.AcquireLease(PlaybackLease.LISTEN_TOGETHER_GUEST))),
        )

        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.SetVolume(0.7f))))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SetVolume(0.8f))))
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.SeekTo(12_000L))))

        listOf(
            CommandEnvelope(CommandSource.UI, PlaybackCommand.MoveItem(0, 1)),
            CommandEnvelope(CommandSource.UI, PlaybackCommand.RemoveItem(0)),
            CommandEnvelope(CommandSource.UI, PlaybackCommand.ReplaceQueue(sampleItems)),
            CommandEnvelope(CommandSource.UI, PlaybackCommand.SkipNext),
            CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SeekTo(0L)),
            CommandEnvelope(CommandSource.WIDGET, PlaybackCommand.Play),
            CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.ReplaceQueue(sampleItems)),
        ).forEach { envelope ->
            val rejected = assertIs<CommandResult.Rejected>(arbiter.dispatch(envelope))
            assertEquals(RejectReason.LEASE_CONFLICT, rejected.reason)
        }
    }

    @Test
    fun p2_t5_wrappedSoundtrackAutoYieldsOnExplicitUiPlayback() {
        val arbiter = PlaybackCommandArbiter()
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.AcquireLease(PlaybackLease.WRAPPED_SOUNDTRACK))),
        )

        // Background writers blocked
        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.ReplaceQueue(sampleItems))))
        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.ReplaceQueue(sampleItems))))
        assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.WIDGET, PlaybackCommand.ReplaceQueue(sampleItems))))

        // UI Pause / Seek / Volume do NOT drop the lease
        assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.Pause)))
        assertEquals(PlaybackLease.WRAPPED_SOUNDTRACK, arbiter.activeLease.value)

        // Explicit UI ReplaceQueue atomically revokes WRAPPED_SOUNDTRACK
        var replaced = false
        val res =
            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.ReplaceQueue(sampleItems))) {
                    replaced = true
                },
            )
        assertTrue(replaced)
        assertEquals(PlaybackLease.NONE, arbiter.activeLease.value)
        assertEquals(1L, res.queueEpoch)
    }

    @Test
    fun p2_t7_epochFencingIdempotencySessionInactiveAnd128EntryAuditRing() {
        val auditLog = CommandAuditLog(capacity = CommandAuditLog.DEFAULT_CAPACITY)
        var clock = 0L
        val arbiter = PlaybackCommandArbiter(auditLog = auditLog, monotonicMillis = { clock++ })

        val r1 = assertIs<CommandResult.Accepted>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.ReplaceQueue(sampleItems))))
        assertEquals(1L, r1.queueEpoch)

        // Stale epoch rejected; matching epoch accepted and bumps epoch
        val stale =
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.MoveItem(0, 1), expectedQueueEpoch = 0L)),
            )
        assertEquals(RejectReason.STALE_QUEUE_EPOCH, stale.reason)
        assertEquals(1L, stale.currentQueueEpoch)

        val r2 =
            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.MoveItem(0, 1), expectedQueueEpoch = 1L)),
            )
        assertEquals(2L, r2.queueEpoch)

        // Duplicate idempotency key rejected
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.SeekTo(500L), idempotencyKey = "k-1")),
        )
        val dup =
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.SeekTo(500L), idempotencyKey = "k-1")),
            )
        assertEquals(RejectReason.DUPLICATE_IDEMPOTENCY_KEY, dup.reason)

        // Session inactive blocks non-lease commands
        arbiter.sessionActive = false
        val inactive = assertIs<CommandResult.Rejected>(arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.Play)))
        assertEquals(RejectReason.SESSION_INACTIVE, inactive.reason)
        arbiter.sessionActive = true

        // Overwrite 128-entry ring buffer and confirm chronological retention of newest 128 entries
        repeat(150) {
            arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.SeekTo(it.toLong())))
        }
        val entries = auditLog.snapshot()
        assertEquals(128, entries.size)
        assertTrue(entries.zipWithNext().all { (a, b) -> a.tsMonoMs < b.tsMonoMs })

        // Event bus accepts events non-blockingly under burst load
        val bus = MutablePlaybackEventBus()
        repeat(32) { idx ->
            bus.emit(PlaybackUiEvent.Error(PlayerError(idx, "ERR_$idx", "err-$idx")))
        }
    }
}
