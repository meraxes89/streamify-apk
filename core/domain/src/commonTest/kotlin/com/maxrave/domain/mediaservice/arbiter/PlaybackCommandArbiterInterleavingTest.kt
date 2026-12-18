package com.maxrave.domain.mediaservice.arbiter

import com.maxrave.domain.data.player.GenericMediaItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Multi-writer interleaving acceptance tests (P2-T6) verifying lease arbitration and
 * `queueEpoch` CAS fencing across all 6 writer families.
 */
class PlaybackCommandArbiterInterleavingTest {
    private val queueA = listOf(GenericMediaItem.EMPTY.copy(mediaId = "a"))
    private val queueB = listOf(GenericMediaItem.EMPTY.copy(mediaId = "b"))

    @Test
    fun p2_t6_connectQueueReplaceInvalidatesConcurrentUiDragReorder() {
        val arbiter = PlaybackCommandArbiter()
        val initial =
            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.ReplaceQueue(queueA))),
            )
        val uiSnapshotEpoch = initial.queueEpoch

        // Connect replaces the queue before UI's drag-reorder arrives
        val connectReplace =
            assertIs<CommandResult.Accepted>(
                arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.ReplaceQueue(queueB))),
            )
        assertEquals(uiSnapshotEpoch + 1L, connectReplace.queueEpoch)

        var mutated = false
        val staleUiMove =
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(
                    CommandEnvelope(
                        source = CommandSource.UI,
                        command = PlaybackCommand.MoveItem(0, 1),
                        expectedQueueEpoch = uiSnapshotEpoch,
                    ),
                ) {
                    mutated = true
                },
            )
        assertEquals(RejectReason.STALE_QUEUE_EPOCH, staleUiMove.reason)
        assertEquals(connectReplace.queueEpoch, staleUiMove.currentQueueEpoch)
        assertEquals(false, mutated)
    }

    @Test
    fun p2_t6_mediaSessionRepeatAndAutoQueueAreBlockedUnderVaultAndRoomLeases() {
        val arbiter = PlaybackCommandArbiter()
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.AcquireLease(PlaybackLease.VAULT_QUARANTINE))),
        )
        assertEquals(
            RejectReason.LEASE_CONFLICT,
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SetRepeatMode(1))),
            ).reason,
        )
        assertEquals(
            RejectReason.LEASE_CONFLICT,
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.ReplaceQueue(queueB))),
            ).reason,
        )
        // Safe interrupt remains allowed
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.Pause)),
        )

        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.VAULT, PlaybackCommand.ReleaseLease(PlaybackLease.VAULT_QUARANTINE))),
        )
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.LISTEN_TOGETHER, PlaybackCommand.AcquireLease(PlaybackLease.LISTEN_TOGETHER_GUEST))),
        )
        assertEquals(
            RejectReason.LEASE_CONFLICT,
            assertIs<CommandResult.Rejected>(
                arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SkipNext)),
            ).reason,
        )
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.MEDIA_SESSION, PlaybackCommand.SetVolume(0.4f))),
        )
    }

    @Test
    fun p2_t6_wrappedYieldsToUiAndAuditLogCapturesEveryWriterTransition() {
        val log = CommandAuditLog()
        val arbiter = PlaybackCommandArbiter(auditLog = log)

        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.WRAPPED, PlaybackCommand.AcquireLease(PlaybackLease.WRAPPED_SOUNDTRACK))),
        )
        assertIs<CommandResult.Rejected>(
            arbiter.dispatch(CommandEnvelope(CommandSource.CONNECT, PlaybackCommand.ReplaceQueue(queueA))),
        )
        assertIs<CommandResult.Accepted>(
            arbiter.dispatch(CommandEnvelope(CommandSource.UI, PlaybackCommand.ReplaceQueue(queueB))),
        )
        assertEquals(PlaybackLease.NONE, arbiter.activeLease.value)

        val snapshot = log.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(CommandSource.WRAPPED, snapshot[0].source)
        assertEquals(true, snapshot[0].accepted)
        assertEquals(CommandSource.CONNECT, snapshot[1].source)
        assertEquals(false, snapshot[1].accepted)
        assertEquals(RejectReason.LEASE_CONFLICT, snapshot[1].rejectReason)
        assertEquals(CommandSource.UI, snapshot[2].source)
        assertEquals(true, snapshot[2].accepted)
        assertEquals(PlaybackLease.NONE, snapshot[2].activeLease)
    }
}
