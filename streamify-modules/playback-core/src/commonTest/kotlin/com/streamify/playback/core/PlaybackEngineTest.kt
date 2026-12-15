package com.streamify.playback.core

import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.ResolutionOrigin
import com.streamify.playback.contract.SlotId
import com.streamify.playback.contract.SlotRole
import com.streamify.playback.contract.StreamPlanEvent
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.contract.TrackChangeReason
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deterministic S06 scenarios (issue #649): every timing below is virtual
 * time on the harness scheduler, and the construction invariants are asserted
 * after **every** transition by [EngineHarness.step].
 */
class PlaybackEngineTest {

    private fun harness(scope: TestScope, prepareMs: Long = 100L): EngineHarness {
        val h = EngineHarness(PlaybackEngineConfig(), scope)
        h.driver.prepareDelayMs = { _ -> prepareMs }
        return h
    }

    /** Drive a harness to `track-1` playing on a READY primary (epoch 1, t=100). */
    private fun EngineHarness.playingTrackOne(prepareMs: Long = 100L): EngineHarness {
        dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"),
                startPositionMs = 0L,
                atMs = nowMs,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        flush()
        advanceTimeBy(prepareMs)
        return this
    }

    /** Drive a harness to a completed hot-swap commit: new primary + old slot under watch. */
    private fun EngineHarness.hotSwapCommitted(prepareMs: Long = 100L): Pair<SlotId, SlotId> {
        val oldPrimary = primarySlot!!.slotId
        dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000", bitrateBps = 320_000),
                ),
                nowMs,
            ),
        )
        flush()
        advanceTimeBy(prepareMs) // staging READY -> gain ramp starts
        advanceTimeBy(125L) // ramp completes -> zero-gap promotion, watch armed
        val newPrimary = primarySlot!!.slotId
        assertTrue(state.slots.first { it.slotId == oldPrimary }.role == SlotRole.OUTGOING_WATCH)
        return oldPrimary to newPrimary
    }

    // ─────────────────────── fresh load & promotion ───────────────────────

    @Test
    fun freshLoadStagesPrecacheThenPromotesAtomically() = runTest {
        val h = harness(this)
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"),
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()

        // Staged muted on a PRECACHE slot; nothing is audible or logical yet.
        val staged = h.state.slots.first { it.role == SlotRole.PRECACHE }
        assertEquals(SlotPlayerState.PREPARING, staged.playerState)
        assertEquals(0f, staged.gain)
        assertTrue(h.domainEvents.isEmpty())
        assertEquals(QualityProvenance.RESOLVING, h.state.activePlaybackQuality!!.provenance)

        h.advanceTimeBy(100L) // driver fires SlotReady at t=100

        val primary = h.state.primarySlot!!
        assertEquals(staged.slotId, primary.slotId)
        assertEquals(SlotPlayerState.READY, primary.playerState)
        assertEquals(1f, primary.gain)
        val lease = h.state.audioLease
        assertNotNull(lease)
        assertEquals(primary.slotId, lease.ownerSlot)
        assertEquals(h.state.config.audioSessionId, lease.audioSessionId)
        assertTrue(lease.ownsDspSink)

        val event = h.domainEvents.single() as PlaybackDomainEvent.LogicalTrackChanged
        assertEquals(EpochId(1L), event.epoch)
        assertEquals("track-1", event.mediaId)
        assertEquals(0, event.queueIndex)
        assertEquals(TrackChangeReason.USER_SELECT, event.reason)

        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
        assertEquals("yt:track-1:251", h.state.activePlaybackQuality!!.key.cacheKey)
        assertEquals(160_000, h.state.activePlaybackQuality!!.bitrateBps)
    }

    @Test
    fun freshLoadWithoutLeaseResolvesThroughTheBroker() = runTest {
        val h = harness(this, prepareMs = 40L)
        h.broker.scriptInitial("track-1", { epoch -> testLease(epoch, "track-1") }, delayMs = 60L)

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()

        // Nothing staged yet: the resolve request is the only visible work.
        assertTrue(h.state.slots.all { it.role == SlotRole.IDLE })
        assertNull(h.state.activePlaybackQuality)
        assertEquals(
            listOf(Triple("track-1", EpochId(1L), ResolutionOrigin.FOREGROUND_PLAY)),
            h.broker.resolveCalls,
        )

        h.advanceTimeBy(60L) // broker delivers the InitialLease
        assertEquals(SlotRole.PRECACHE, h.state.slots.first { it.role != SlotRole.IDLE }.role)
        assertEquals(QualityProvenance.RESOLVING, h.state.activePlaybackQuality!!.provenance)

        h.advanceTimeBy(40L) // staged prepare completes -> promotion
        assertEquals(SlotRole.PRIMARY, h.state.primarySlot!!.role)
        assertEquals(1, h.domainEvents.size)
    }

    @Test
    fun transientResolutionFailuresRetryWithinBudgetThenSucceed() = runTest {
        val h = harness(this, prepareMs = 40L)
        h.broker.transientFailuresBeforeSuccess["track-1"] = 2
        h.broker.scriptInitial("track-1", { epoch -> testLease(epoch, "track-1") }, delayMs = 30L)

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.advanceTimeBy(30L)
        // Transient failure #1 -> bounded retry re-issued to the broker.
        assertEquals(2, h.broker.resolveCalls.size)
        h.advanceTimeBy(30L)
        // Transient failure #2 -> second (and last) retry.
        assertEquals(3, h.broker.resolveCalls.size)
        h.advanceTimeBy(30L)
        // Third resolve succeeds: the InitialLease stages...
        assertEquals(SlotRole.PRECACHE, h.state.slots.first { it.role != SlotRole.IDLE }.role)
        h.advanceTimeBy(40L) // ...and the staged prepare promotes.
        assertEquals(SlotRole.PRIMARY, h.state.primarySlot!!.role)
        assertEquals(1, h.domainEvents.size)
    }

    @Test
    fun transientResolutionBudgetExhaustionGivesUp() = runTest {
        val h = harness(this, prepareMs = 40L)
        h.broker.transientFailuresBeforeSuccess["track-1"] = 3
        h.broker.scriptInitial("track-1", { epoch -> testLease(epoch, "track-1") }, delayMs = 30L)

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.settle()
        // Initial resolve + two bounded retries — the third transient failure
        // gives up honestly with no primary, no lease and no domain event.
        assertEquals(3, h.broker.resolveCalls.size)
        assertNull(h.state.primarySlot)
        assertNull(h.state.audioLease)
        assertTrue(h.domainEvents.isEmpty())
    }

    // ─────────────────── epoch / generation fencing (#649) ───────────────────

    @Test
    fun staleEpochAndGenerationCallbacksAreDropped() = runTest {
        val h = harness(this).playingTrackOne()

        // Stale epoch: an upgrade lease from the previous epoch must be dropped.
        val before = h.state
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(EpochId(0L), "track-1", provider = StreamProvider.SAAVN),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        assertEquals(before.droppedStaleEvents + 1, h.state.droppedStaleEvents)
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })
        assertTrue(h.staleDrops.last().contains("stale epoch"))

        // Stale generation: a late SlotReady from a re-tasked slot is dropped.
        val before2 = h.state
        val primary = h.state.primarySlot!!
        h.dispatch(EngineIntent.SlotReady(primary.slotId, generation = primary.generation - 1L, positionMs = 999L, atMs = h.nowMs))
        h.flush()
        assertEquals(before2.droppedStaleEvents + 1, h.state.droppedStaleEvents)
        assertEquals(before2.slots, h.state.slots)
        assertEquals(before2.epoch, h.state.epoch)

        // Stale fade tick: no crossfade plan in flight.
        h.dispatch(EngineIntent.FadeTick(h.nowMs))
        h.flush()
        assertTrue(h.staleDrops.last().contains("FadeTick"))
    }

    @Test
    fun staleUpgradeArrivesAfterNewEpochIsDroppedNotStaged() = runTest {
        val h = harness(this).playingTrackOne()
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                startPositionMs = 0L,
                atMs = h.nowMs,
                reason = TrackChangeReason.QUEUE_MUTATION,
            ),
        )
        h.flush()
        // The upgrade candidate targets epoch 1 (the superseded playback instance).
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(EpochId(1L), "track-1", provider = StreamProvider.SAAVN),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })
        assertTrue(h.state.slots.none { it.role == SlotRole.OUTGOING_WATCH })
        h.advanceTimeBy(100L)
        assertEquals("track-2", (h.domainEvents.last() as PlaybackDomainEvent.LogicalTrackChanged).mediaId)
    }

    // ─────────────────── hot-swap: staging → ramp → commit ───────────────────

    @Test
    fun hotSwapUpgradesQualityWithoutALogicalTrackChange() = runTest {
        val h = harness(this).playingTrackOne()
        val oldPrimary = h.state.primarySlot!!.slotId

        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000", bitrateBps = 320_000),
                ),
                h.nowMs,
            ),
        )
        h.flush()

        // Ticket accepted: staging prepared AHEAD of the live position, muted.
        val staging = h.state.slots.first { it.role == SlotRole.HOT_SWAP_STAGING }
        assertEquals(h.state.primarySlot!!.positionMs, staging.positionMs)
        assertEquals(0f, staging.gain)
        assertEquals(QualityProvenance.PREPARING_SWAP, h.state.activePlaybackQuality!!.provenance)
        // The primary keeps the lease and full gain while the staging prepares (#606).
        assertEquals(oldPrimary, h.state.audioLease!!.ownerSlot)

        h.advanceTimeBy(100L) // staging READY -> gain ramp begins
        assertEquals(0, h.domainEvents.count { it is PlaybackDomainEvent.StreamQualityUpgraded })
        assertEquals(oldPrimary, h.state.audioLease!!.ownerSlot) // mid-ramp: no dual ownership
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)

        h.advanceTimeBy(125L) // ramp completes -> atomic promotion

        val newPrimary = h.state.primarySlot!!
        assertEquals(staging.slotId, newPrimary.slotId)
        assertEquals(newPrimary.slotId, h.state.audioLease!!.ownerSlot)
        assertTrue(newPrimary.hotSwapPromoted)

        // Exactly one of each: the swap never re-fires the logical-track pipeline.
        assertEquals(1, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
        val upgraded = h.domainEvents.single { it is PlaybackDomainEvent.StreamQualityUpgraded } as PlaybackDomainEvent.StreamQualityUpgraded
        assertEquals("yt:track-1:251", upgraded.previousKey.cacheKey)
        assertEquals("saavn:track-1:320000", upgraded.newKey.cacheKey)
        assertEquals(320_000, upgraded.verifiedBitrateBps)
        assertEquals(h.state.epoch, upgraded.epoch)

        assertEquals(QualityProvenance.LIVE_UPGRADED, h.state.activePlaybackQuality!!.provenance)
        assertEquals("saavn:track-1:320000", h.state.activePlaybackQuality!!.key.cacheKey)

        // Old primary demoted to a paused, muted 10 s OUTGOING_WATCH.
        val watched = h.state.slots.first { it.role == SlotRole.OUTGOING_WATCH }
        assertEquals(oldPrimary, watched.slotId)
        assertFalse(watched.playWhenReady)
        assertEquals(0f, watched.gain)
        assertEquals(h.nowMs + 10_000L, h.state.watch!!.untilMs)
    }

    @Test
    fun stagingFailureRetriesOnceThenDropsTheTicket() = runTest {
        val h = harness(this).playingTrackOne()
        val upgradeKey = ContentKey(StreamProvider.SAAVN, "track-1", "320000")
        h.driver.failureInjection = { _, lease -> lease.contentKey == upgradeKey }

        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()

        h.advanceTimeBy(100L) // prepare #1 fails -> bounded retry re-staged
        assertEquals(2, h.state.pendingUpgrade!!.prepareAttempts)
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)
        val primaryBefore = h.state.primarySlot!!.slotId
        assertEquals(primaryBefore, h.state.audioLease!!.ownerSlot) // primary never disturbed

        h.advanceTimeBy(100L) // prepare #2 fails -> ticket dies, primary keeps serving
        assertNull(h.state.pendingUpgrade)
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })
        assertEquals(primaryBefore, h.state.primarySlot!!.slotId)
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
        assertEquals(0, h.domainEvents.count { it is PlaybackDomainEvent.StreamQualityUpgraded })
    }

    @Test
    fun prepareBudgetTimeoutRestagesThenExpiresTheTicket() = runTest {
        val h = EngineHarness(PlaybackEngineConfig(hotSwapPrepareBudgetMs = 200L), this)
        h.driver.prepareDelayMs = { _ -> 300L } // slower than the 200 ms budget
        h.playingTrackOne(prepareMs = 300L)

        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()

        h.advanceTimeBy(200L) // budget #1 expires -> re-stage (attempts = 2)
        assertEquals(2, h.state.pendingUpgrade!!.prepareAttempts)
        h.advanceTimeBy(200L) // budget #2 expires -> ticket dies
        assertNull(h.state.pendingUpgrade)
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
    }

    // ─────────────── OUTGOING_WATCH: the 10 s boundary (#575) ───────────────

    @Test
    fun outgoingWatchRevertsAtPlusNinePointNineSeconds() = runTest {
        val h = harness(this).playingTrackOne()
        val (oldPrimary, newPrimary) = h.hotSwapCommitted()
        val commitAt = h.nowMs
        val failedPositionMs = 12_345L

        // The promoted primary fails 9.9 s into the 10 s window.
        h.dispatch(
            EngineIntent.SlotError(
                slotId = newPrimary,
                generation = h.state.slot(newPrimary).generation,
                error = "decoder died",
                positionMs = failedPositionMs,
                atMs = commitAt + 9_900L,
            ),
        )
        h.flush()

        // Immediate revert: the watched slot is primary again, at the failed position.
        val restored = h.state.primarySlot!!
        assertEquals(oldPrimary, restored.slotId)
        assertEquals(failedPositionMs, restored.positionMs)
        assertEquals(restored.slotId, h.state.audioLease!!.ownerSlot)
        assertTrue(restored.gain > 0f)
        assertNull(h.state.watch)
        assertTrue(h.state.slots.first { it.slotId == newPrimary }.role == SlotRole.IDLE)

        // Revert is invisible to the logical-track pipeline and the badge flips
        // back atomically to the previous key.
        assertEquals(1, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
        assertEquals(1, h.domainEvents.count { it is PlaybackDomainEvent.StreamQualityUpgraded })
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
        assertEquals("yt:track-1:251", h.state.activePlaybackQuality!!.key.cacheKey)
    }

    @Test
    fun outgoingWatchReleasesAtExactlyPlusTenSeconds() = runTest {
        val h = harness(this).playingTrackOne()
        val (oldPrimary, newPrimary) = h.hotSwapCommitted()
        val commitAt = h.nowMs

        h.advanceTimeBy(10_000L) // WatchElapsed fires exactly at t+10.0s

        assertNull(h.state.watch)
        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == oldPrimary }.role)
        assertEquals(newPrimary, h.state.primarySlot!!.slotId)
        assertEquals(QualityProvenance.LIVE_UPGRADED, h.state.activePlaybackQuality!!.provenance)

        // After the window a primary failure can no longer revert: the old slot
        // is gone for good.
        h.dispatch(
            EngineIntent.SlotError(
                slotId = newPrimary,
                generation = h.state.slot(newPrimary).generation,
                error = "late decoder death",
                positionMs = 20_000L,
                atMs = commitAt + 10_100L,
            ),
        )
        h.flush()
        assertNull(h.state.primarySlot)
        assertNull(h.state.audioLease)
        assertNull(h.state.activePlaybackQuality)
    }

    // ───────────────────────── crossfade lifecycle ─────────────────────────

    @Test
    fun crossfadeFadesBothSlotsThenCommitsOnce() = runTest {
        val h = harness(this).playingTrackOne()
        val oldPrimary = h.state.primarySlot!!.slotId
        val fadeDurationMs = 500L

        h.dispatch(
            EngineIntent.CrossfadeStart(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                durationMs = fadeDurationMs,
                atMs = h.nowMs,
            ),
        )
        h.flush()

        val incoming = h.state.slots.first { it.role == SlotRole.CROSSFADE_INCOMING }
        assertEquals(EpochId(2L), h.state.epoch)
        // The logical track is still the old one until the fade commits.
        assertEquals("track-1", h.state.logicalTrack!!.mediaId)

        h.advanceTimeBy(100L) // incoming READY -> fade begins
        val fadeStart = h.nowMs
        h.advanceTimeBy(150L) // mid-fade
        val progress = (h.nowMs - fadeStart).toFloat() / fadeDurationMs
        val incomingGain = h.state.slots.first { it.slotId == incoming.slotId }.gain
        assertEquals(progress.toDouble(), incomingGain.toDouble(), 1e-3)
        // #606: the OUTGOING primary still owns the single DSP sink mid-crossfade.
        assertEquals(oldPrimary, h.state.audioLease!!.ownerSlot)
        assertEquals(SlotRole.PRIMARY, h.state.slots.first { it.slotId == oldPrimary }.role)
        assertEquals((1f - progress).toDouble(), h.state.slots.first { it.slotId == oldPrimary }.gain.toDouble(), 1e-3)

        h.advanceTimeBy(350L) // fade completes
        val committed = h.state.primarySlot!!
        assertEquals(incoming.slotId, committed.slotId)
        assertEquals(1f, committed.gain)
        assertEquals(committed.slotId, h.state.audioLease!!.ownerSlot)
        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == oldPrimary }.role)
        assertEquals("track-2", h.state.logicalTrack!!.mediaId)

        val events = h.domainEvents.filterIsInstance<PlaybackDomainEvent.LogicalTrackChanged>()
        assertEquals(2, events.size) // initial load + crossfade commit
        val commit = events.last()
        assertEquals(EpochId(2L), commit.epoch)
        assertEquals("track-2", commit.mediaId)
        assertEquals(1, commit.queueIndex)
        assertEquals(TrackChangeReason.AUTO_ADVANCE, commit.reason)
    }

    @Test
    fun crossfadeIncomingFailureCancelsTheFadeAndKeepsTheOldTrack() = runTest {
        val h = harness(this).playingTrackOne()
        h.dispatch(
            EngineIntent.CrossfadeStart(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                durationMs = 500L,
                atMs = h.nowMs,
            ),
        )
        h.flush()
        val incoming = h.state.slots.first { it.role == SlotRole.CROSSFADE_INCOMING }
        h.advanceTimeBy(100L) // READY -> fade begins
        h.dispatch(
            EngineIntent.SlotError(
                slotId = incoming.slotId,
                generation = h.state.slot(incoming.slotId).generation,
                error = "network died mid-fade",
                positionMs = 250L,
                atMs = h.nowMs,
            ),
        )
        h.flush()

        assertNull(h.state.crossfade)
        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == incoming.slotId }.role)
        val primary = h.state.primarySlot!!
        assertEquals("track-1", h.state.logicalTrack!!.mediaId)
        assertEquals(1f, primary.gain) // mid-fade gain was restored on cancel
        assertEquals(1, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
    }

    /**
     * Regression for the #578 chaos finding: an upgrade ticket parked `ARMED`
     * by a pause used to survive `CrossfadeStart` and re-stage mid-fade (via a
     * position update), letting `HotSwapCommit` promote a second primary while
     * the fade plan was still alive. The ticket must die with the crossfade,
     * a position update must never resurrect it mid-fade, and the fade commit
     * must leave exactly one primary.
     */
    @Test
    fun armedTicketDiesWithCrossfadeAndNeverReStagesMidFade() = runTest {
        val h = harness(this).playingTrackOne()

        // Accept an upgrade ticket, then park it ARMED via a pause.
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        h.dispatch(EngineIntent.Pause(h.nowMs))
        h.flush()
        assertEquals(UpgradePhase.ARMED, h.state.pendingUpgrade!!.phase)

        // Play re-stages the ticket (ADR-027 re-evaluation); the crossfade
        // below then starts from the playing state it requires (#663 gate).
        h.dispatch(EngineIntent.Play(h.nowMs))
        h.flush()
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)

        // Starting a crossfade kills the parked ticket outright.
        h.dispatch(
            EngineIntent.CrossfadeStart(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                durationMs = 400L,
                atMs = h.nowMs,
            ),
        )
        h.flush()
        assertNull(h.state.pendingUpgrade)
        val incoming = h.state.slots.first { it.role == SlotRole.CROSSFADE_INCOMING }

        h.advanceTimeBy(100L) // incoming READY -> fade begins (old primary still fades out)
        val primary = h.state.primarySlot!!
        h.dispatch(EngineIntent.SlotPositionUpdate(primary.slotId, primary.generation, 1_000L, h.nowMs))
        h.flush()

        // The position update must not resurrect the ticket nor stage a slot mid-fade.
        assertNull(h.state.pendingUpgrade)
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })
        assertNotNull(h.state.crossfade)

        // The fade commits with exactly one live slot holding the lease.
        h.advanceTimeBy(400L)
        assertEquals(incoming.slotId, h.state.primarySlot!!.slotId)
        assertEquals(1, h.state.slots.count { it.role != SlotRole.IDLE })
        assertEquals(incoming.slotId, h.state.audioLease!!.ownerSlot)
        assertEquals(2, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
    }

    // ──────────────── #606 A2DP manual track-switch matrix ────────────────

    @Test
    fun a2dpManualTrackSwitchMatrixHoldsTheLeaseAndPinnedSession() = runTest {
        val h = harness(this, prepareMs = 50L)
        repeat(8) { i ->
            h.dispatch(EngineIntent.AudioRouteChanged(if (i % 2 == 0) AudioRoute.A2DP else AudioRoute.SPEAKER))
            h.dispatch(
                EngineIntent.ManualSkip(
                    mediaId = "track-$i",
                    queueIndex = i,
                    lease = testLease(EpochId(i + 1L), "track-$i"),
                    atMs = h.nowMs,
                ),
            )
            h.flush()

            // Between the skip and the promotion there is no primary and no
            // lease at all — the outgoing players are stopped and released
            // BEFORE the incoming one is promoted (the #606 fix).
            assertEquals(0, h.state.slots.count { it.role == SlotRole.PRIMARY })
            assertNull(h.state.audioLease)

            h.advanceTimeBy(50L) // prepare completes -> promotion

            val primary = h.state.primarySlot!!
            assertEquals(SlotPlayerState.READY, primary.playerState)
            assertEquals(primary.slotId, h.state.audioLease!!.ownerSlot)
            assertTrue(primary.gain > 0f)
            // No orphaned topology: exactly one live slot after each switch.
            assertEquals(1, h.state.slots.count { it.role != SlotRole.IDLE })
        }

        // The generated session id is pinned across every swapped instance (#606).
        val sessions = h.leaseEffects.filterNotNull().map { it.audioSessionId }.distinct()
        assertEquals(listOf(h.state.config.audioSessionId), sessions)
        assertEquals(8, h.domainEvents.count { it is PlaybackDomainEvent.LogicalTrackChanged })
        // While on A2DP for most of the matrix, every switch kept exactly one owner.
        assertEquals(AudioRoute.SPEAKER, h.state.audioRoute)
    }

    // ───────────────────── audio-focus / attention matrix ─────────────────────

    /** Phases in which an attention event can land. */
    private fun driveToPhase(h: EngineHarness, phase: String, prepareMs: Long) {
        h.playingTrackOne(prepareMs)
        when (phase) {
            "staging" -> {
                h.dispatch(
                    EngineIntent.StreamPlanArrived(
                        StreamPlanEvent.UpgradeCandidateLease(
                            testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                        ),
                        h.nowMs,
                    ),
                )
                h.flush()
            }

            "watch" -> h.hotSwapCommitted(prepareMs)
            "crossfade" -> {
                h.dispatch(
                    EngineIntent.CrossfadeStart(
                        mediaId = "track-2",
                        queueIndex = 1,
                        lease = testLease(EpochId(2L), "track-2"),
                        durationMs = 400L,
                        atMs = h.nowMs,
                    ),
                )
                h.advanceTimeBy(prepareMs + 100L) // fade is now mid-flight
            }
        }
    }

    @Test
    fun audioFocusAttentionMatrixPreservesOwnershipInvariants() = runTest {
        val phases = listOf("steady", "staging", "watch", "crossfade")
        val intents: List<Pair<String, (Long) -> EngineIntent>> = listOf(
            "play" to { EngineIntent.Play(it) },
            "pause" to { EngineIntent.Pause(it) },
            "duck-on" to { EngineIntent.Duck(true, it) },
            "duck-off" to { EngineIntent.Duck(false, it) },
            "focus-lost" to { EngineIntent.FocusLost(it) },
        )
        for (phase in phases) {
            for ((name, makeIntent) in intents) {
                val h = harness(this, prepareMs = 50L)
                driveToPhase(h, phase, prepareMs = 50L)
                val before = h.state
                val intentAtMs = h.nowMs

                h.dispatch(makeIntent(intentAtMs))
                h.advanceTimeBy(25L)

                val primary = h.state.primarySlot
                when (name) {
                    "pause", "focus-lost" -> {
                        assertFalse(h.state.attention.playWhenReady)
                        // Transport entry (#575): an in-flight crossfade cancels and
                        // an upgrade ticket is parked ARMED, never silently lost.
                        if (phase == "crossfade") assertNull(h.state.crossfade)
                        if (phase == "staging") assertEquals(UpgradePhase.ARMED, h.state.pendingUpgrade!!.phase)
                    }

                    "duck-on", "duck-off" -> {
                        if (primary != null && primary.playerState == SlotPlayerState.READY) {
                            val factor = if (name == "duck-on") h.state.config.duckGain else 1f
                            // Mid-fade duck scales the interpolation itself (#663):
                            // the outgoing primary holds (1-progress)*factor with
                            // progress measured at the Duck intent's timestamp.
                            val plan = h.state.crossfade
                            val expected =
                                if (plan?.startedAtMs != null && plan.durationMs > 0L) {
                                    val progress =
                                        ((intentAtMs - plan.startedAtMs).toFloat() / plan.durationMs)
                                            .coerceIn(0f, 1f)
                                    (if (progress >= 1f) 1f else 1f - progress) * factor
                                } else {
                                    factor
                                }
                            assertEquals(expected.toDouble(), primary.gain.toDouble(), 0.0001)
                            assertTrue(primary.gain > 0f) // ducking never silences the primary
                            assertEquals(primary.slotId, h.state.audioLease!!.ownerSlot)
                        }
                    }

                    "play" -> {
                        assertTrue(h.state.attention.playWhenReady)
                        // A paused+ARMED ticket re-stages on play (ADR-027 re-evaluation).
                        if (phase == "staging") {
                            val ticket = h.state.pendingUpgrade
                            assertTrue(ticket == null || ticket.phase == UpgradePhase.PREPARING)
                        }
                    }
                }
                // The per-step harness assertions already proved the structural
                // invariants; here we additionally pin the epoch fence.
                assertTrue(h.state.epoch.value >= before.epoch.value)
            }
        }
    }

    @Test
    fun parkedUpgradeTicketRestagesThroughPositionUpdateAndPlay() = runTest {
        val h = harness(this).playingTrackOne()
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()

        // Pause parks the ticket ARMED without consuming the retry budget.
        h.dispatch(EngineIntent.Pause(h.nowMs))
        h.flush()
        assertEquals(UpgradePhase.ARMED, h.state.pendingUpgrade!!.phase)
        assertEquals(1, h.state.pendingUpgrade!!.prepareAttempts)
        assertTrue(h.state.slots.none { it.role == SlotRole.HOT_SWAP_STAGING })

        // A position update while paused must NOT re-stage (eligibility guard).
        val primary = h.state.primarySlot!!
        h.dispatch(
            EngineIntent.SlotPositionUpdate(primary.slotId, primary.generation, positionMs = 900L, atMs = h.nowMs),
        )
        h.flush()
        assertEquals(UpgradePhase.ARMED, h.state.pendingUpgrade!!.phase)

        // Play re-stages at the live position, budget still uncounted.
        h.dispatch(EngineIntent.Play(h.nowMs))
        h.flush()
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)
        assertEquals(1, h.state.pendingUpgrade!!.prepareAttempts)
        val staging = h.state.slots.first { it.role == SlotRole.HOT_SWAP_STAGING }
        assertEquals(900L, staging.positionMs)
    }

    // ─────────────── ActivePlaybackQuality provenance lifecycle ───────────────

    @Test
    fun activePlaybackQualityWalksTheFullProvenanceLifecycle() = runTest {
        val h = harness(this, prepareMs = 60L)
        h.broker.scriptInitial("track-1", { epoch -> testLease(epoch, "track-1") }, delayMs = 40L)

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        assertNull(h.state.activePlaybackQuality) // resolve in flight, nothing known

        h.advanceTimeBy(40L)
        assertEquals(QualityProvenance.RESOLVING, h.state.activePlaybackQuality!!.provenance)

        h.advanceTimeBy(60L)
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)

        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000", bitrateBps = 320_000),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        assertEquals(QualityProvenance.PREPARING_SWAP, h.state.activePlaybackQuality!!.provenance)
        assertEquals("yt:track-1:251", h.state.activePlaybackQuality!!.key.cacheKey) // still the old key

        h.advanceTimeBy(60L) // staging READY -> ramp
        h.advanceTimeBy(125L) // commit
        assertEquals(QualityProvenance.LIVE_UPGRADED, h.state.activePlaybackQuality!!.provenance)
        assertEquals("saavn:track-1:320000", h.state.activePlaybackQuality!!.key.cacheKey)
        assertEquals(320_000, h.state.activePlaybackQuality!!.bitrateBps)

        // Revert inside the watch window flips the projection back atomically.
        val failed = h.state.primarySlot!!
        h.dispatch(
            EngineIntent.SlotError(
                slotId = failed.slotId,
                generation = failed.generation,
                error = "boom",
                positionMs = 4_000L,
                atMs = h.nowMs,
            ),
        )
        h.flush()
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
        assertEquals("yt:track-1:251", h.state.activePlaybackQuality!!.key.cacheKey)

        // Paused-hold is honest IDLE (ADR-028), play restores READY.
        h.dispatch(EngineIntent.Pause(h.nowMs))
        h.flush()
        assertEquals(QualityProvenance.IDLE, h.state.activePlaybackQuality!!.provenance)
        h.dispatch(EngineIntent.Play(h.nowMs))
        h.flush()
        assertEquals(QualityProvenance.READY, h.state.activePlaybackQuality!!.provenance)
    }

    // ──────────────────── declarative spec discipline ────────────────────

    @Test
    fun everyEmittedSlotTargetSpecSatisfiesTheContractInvariants() = runTest {
        val h = harness(this, prepareMs = 50L)
        h.playingTrackOne(prepareMs = 50L)
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN),
                ),
                h.nowMs,
            ),
        )
        h.advanceTimeBy(50L)
        h.advanceTimeBy(125L)
        h.dispatch(EngineIntent.Duck(true, h.nowMs))
        h.dispatch(EngineIntent.Seek(60_000L, h.nowMs))
        h.dispatch(EngineIntent.ManualSkip("track-3", 2, testLease(EpochId(4L), "track-3"), h.nowMs))
        h.settle()

        // The contract's own init block already throws on any violation, so the
        // recorded history being constructible is the assertion; volumes and
        // single-owner discipline are re-checked explicitly here.
        h.configureEffects.forEach { spec ->
            assertTrue(spec.volume in 0f..1f)
            assertTrue(spec.role != SlotRole.IDLE || (!spec.playWhenReady && !spec.ownsDspSink))
        }
        assertTrue(h.configureEffects.isNotEmpty())
    }

    // ─────────────────── #663 Phase 2 hardening pins ───────────────────

    @Test
    fun foreignLeaseOnCommandPlaneIsFenced() = runTest {
        val h = harness(this)
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-2",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"), // lease names another track
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        assertEquals(EpochId.INITIAL, h.state.epoch)
        assertEquals(null, h.state.logicalTrack)
        assertTrue(h.state.slots.all { it.role == SlotRole.IDLE })
        assertEquals(1, h.state.droppedStaleEvents)
    }

    @Test
    fun outOfPoolSlotReportsAreFencedNotCrashing() = runTest {
        val h = harness(this).playingTrackOne()
        val before = h.state
        h.dispatch(EngineIntent.SlotReady(SlotId(99), generation = 0L, positionMs = 0L, atMs = h.nowMs))
        h.dispatch(EngineIntent.SlotError(SlotId(99), generation = 0L, error = "x", positionMs = 0L, atMs = h.nowMs))
        h.dispatch(EngineIntent.SlotPositionUpdate(SlotId(99), generation = 0L, positionMs = 0L, atMs = h.nowMs))
        h.dispatch(EngineIntent.HotSwapPrepareTimeout(SlotId(99), generation = 0L, atMs = h.nowMs))
        h.flush()
        assertEquals(before.droppedStaleEvents + 4, h.state.droppedStaleEvents)
        assertEquals(before.primarySlot, h.state.primarySlot)
    }

    @Test
    fun crossfadeStartWhilePausedOrWithBadDurationIsDropped() = runTest {
        val h = harness(this).playingTrackOne()
        h.dispatch(EngineIntent.Pause(h.nowMs))
        h.flush()
        val epochBefore = h.state.epoch
        h.dispatch(
            EngineIntent.CrossfadeStart(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                durationMs = 500L,
                atMs = h.nowMs,
            ),
        )
        h.flush()
        assertEquals(epochBefore, h.state.epoch)
        assertTrue(h.state.slots.none { it.role == SlotRole.CROSSFADE_INCOMING })

        h.dispatch(EngineIntent.Play(h.nowMs))
        h.flush()
        h.dispatch(
            EngineIntent.CrossfadeStart(
                mediaId = "track-2",
                queueIndex = 1,
                lease = testLease(EpochId(2L), "track-2"),
                durationMs = 0L,
                atMs = h.nowMs,
            ),
        )
        h.flush()
        assertEquals(epochBefore, h.state.epoch)
        assertTrue(h.state.slots.none { it.role == SlotRole.CROSSFADE_INCOMING })
    }

    @Test
    fun duplicatePlayDoesNotDegradeStagingSlot() = runTest {
        val h = harness(this).playingTrackOne()
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        val staging = h.state.slots.first { it.role == SlotRole.HOT_SWAP_STAGING }

        h.dispatch(EngineIntent.Play(h.nowMs)) // redundant: already playing
        h.flush()

        val after = h.state.slots.first { it.role == SlotRole.HOT_SWAP_STAGING }
        assertEquals(staging.slotId, after.slotId)
        assertTrue(after.playWhenReady)
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)
    }

    @Test
    fun watchBoundaryIsByTimestampNotInboxOrder() = runTest {
        val h = harness(this).playingTrackOne()
        val (oldPrimary, newPrimary) = h.hotSwapCommitted()
        val commitAt = h.nowMs

        // The error is reduced BEFORE the clock passes the window, but its
        // timestamp is past watch.untilMs: no revert may resurrect the old slot.
        h.dispatch(
            EngineIntent.SlotError(
                slotId = newPrimary,
                generation = h.state.slot(newPrimary).generation,
                error = "late failure",
                positionMs = 30_000L,
                atMs = commitAt + 10_050L,
            ),
        )
        h.flush()

        assertEquals(null, h.state.primarySlot)
        assertEquals(null, h.state.watch)
        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == oldPrimary }.role)
        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == newPrimary }.role)
    }

    @Test
    fun revertedKeyIsBlacklistedForTheLogicalInstance() = runTest {
        val h = harness(this).playingTrackOne()
        val (oldPrimary, newPrimary) = h.hotSwapCommitted()
        val commitAt = h.nowMs

        h.dispatch(
            EngineIntent.SlotError(
                slotId = newPrimary,
                generation = h.state.slot(newPrimary).generation,
                error = "decoder died",
                positionMs = 40_000L,
                atMs = commitAt + 9_900L,
            ),
        )
        h.flush()
        assertEquals(oldPrimary, h.state.primarySlot!!.slotId)
        val failedKey = ContentKey(StreamProvider.SAAVN, "track-1", "320000")
        assertTrue(failedKey in h.state.revertedContentKeys)

        // The same failed key re-candidated under the post-revert epoch: fenced.
        val drops = h.state.droppedStaleEvents
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        assertEquals(null, h.state.pendingUpgrade)
        assertEquals(drops + 1, h.state.droppedStaleEvents)
    }

    @Test
    fun precacheDriverErrorRetriesResolutionWithinBudget() = runTest {
        val h = harness(this)
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"),
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        val staged = h.state.slots.first { it.role == SlotRole.PRECACHE }

        h.dispatch(
            EngineIntent.SlotError(
                slotId = staged.slotId,
                generation = staged.generation,
                error = "cdn 403 on GET",
                positionMs = 0L,
                atMs = h.nowMs,
            ),
        )
        h.flush()

        assertEquals(SlotRole.IDLE, h.state.slots.first { it.slotId == staged.slotId }.role)
        assertEquals(1, h.allEffects.count { it is DriverEffect.ResolveStream })
        assertEquals(1, h.state.logicalTrack!!.resolveAttempts)
    }

    @Test
    fun precachePrepareWatchdogRetriesResolution() = runTest {
        // Driver never readies within the budget (60s stalls): the watchdog
        // must release the slot and re-resolve instead of hanging forever.
        val h = harness(this, prepareMs = 60_000L)
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"),
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        assertTrue(h.state.slots.any { it.role == SlotRole.PRECACHE })

        h.advanceTimeBy(8_000L)

        assertTrue(h.state.slots.none { it.role == SlotRole.PRECACHE })
        assertEquals(1, h.allEffects.count { it is DriverEffect.ResolveStream })
        assertEquals(1, h.state.logicalTrack!!.resolveAttempts)
    }

    @Test
    fun seekWithoutPrimaryBuffersIntoStartPosition() = runTest {
        val h = harness(this)
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        h.dispatch(EngineIntent.Seek(45_000L, h.nowMs))
        h.flush()
        assertEquals(45_000L, h.state.logicalTrack!!.startPositionMs)
    }

    @Test
    fun hotSwapCommitWhileStagingStillPreparingIsDropped() = runTest {
        val h = harness(this).playingTrackOne()
        val oldPrimary = h.state.primarySlot!!.slotId
        h.dispatch(
            EngineIntent.StreamPlanArrived(
                StreamPlanEvent.UpgradeCandidateLease(
                    testLease(h.state.epoch, "track-1", provider = StreamProvider.SAAVN, variant = "320000"),
                ),
                h.nowMs,
            ),
        )
        h.flush()
        assertEquals(SlotPlayerState.PREPARING, h.state.slots.first { it.role == SlotRole.HOT_SWAP_STAGING }.playerState)

        h.dispatch(EngineIntent.HotSwapCommit(h.nowMs))
        h.flush()

        assertEquals(oldPrimary, h.state.primarySlot!!.slotId)
        assertEquals(UpgradePhase.PREPARING, h.state.pendingUpgrade!!.phase)
    }

    @Test
    fun nullLeaseLoadResolvesThroughBrokerAndStaleDeliveryIsFenced() = runTest {
        val h = harness(this)
        h.broker.scriptInitial("track-1", { epoch -> testLease(epoch, "track-1") }, delayMs = 50L)
        h.broker.scriptInitial("track-2", { epoch -> testLease(epoch, "track-2") }, delayMs = 50L)

        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = null,
                startPositionMs = 0L,
                atMs = h.nowMs,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        assertEquals(1, h.broker.resolveCount["track-1"])

        // Skip before the broker answers: the epoch-1 delivery must fence.
        h.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-2",
                queueIndex = 1,
                lease = null,
                startPositionMs = 0L,
                atMs = h.nowMs,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        h.flush()
        h.advanceTimeBy(50L) // both deliveries land; epoch-1 lease is stale
        h.advanceTimeBy(100L) // track-2 precache READY -> PRIMARY

        assertEquals("track-2", h.state.logicalTrack?.mediaId)
        assertEquals("track-2", h.state.primarySlot?.lease?.mediaId)
        assertEquals(h.state.epoch, h.state.primarySlot?.lease?.epoch)
        assertTrue(h.state.slots.none { it.lease?.mediaId == "track-1" })
    }
}
