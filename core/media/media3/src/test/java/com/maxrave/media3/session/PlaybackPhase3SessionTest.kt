package com.maxrave.media3.session

import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.media3.service.PlaybackLifecyclePolicy
import com.maxrave.media3.service.TaskRemovedDecision
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * Pure-JVM acceptance suite for S06 Part 1 Phase 3 (T1–T3, T8) using only `libs.junit`.
 */
class PlaybackPhase3SessionTest {
    private class SyncCoroutineDispatcher : CoroutineDispatcher() {
        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            block.run()
        }
    }

    private class RecordingHost(
        private val log: MutableList<String>? = null,
    ) : PlaybackSessionHost {
        var activeGeneration: Long = 0L
            private set
        var attachedSession: PlaybackSessionHandle? = null
            private set

        override fun attachSession(session: PlaybackSessionHandle) {
            activeGeneration = session.generation
            attachedSession = session
            log?.add("host.attachSession(${session.generation})")
        }

        override fun onSessionReleasing(
            generation: Long,
            reason: ReleaseReason,
        ) {
            log?.add("host.onSessionReleasing($generation,$reason)")
        }

        override fun detachSession(expectedGeneration: Long) {
            log?.add("host.detachSession($expectedGeneration)")
            if (activeGeneration == expectedGeneration) {
                activeGeneration = 0L
                attachedSession = null
            }
        }
    }

    private class FakeSessionAdapter(
        private val players: List<FakePlayerTransport> = emptyList(),
        private val focusPort: FakeAudioFocusPort? = null,
        private val log: MutableList<String>? = null,
    ) : SessionAdapterLifecycle {
        var boundGeneration: Long = 0L
            private set
        var boundScope: CoroutineScope? = null
            private set

        override fun bindSession(
            generation: Long,
            sessionScope: CoroutineScope,
        ) {
            boundGeneration = generation
            boundScope = sessionScope
            log?.add("adapter.bindSession($generation)")
        }

        override fun beginRelease(generation: Long) {
            log?.add("adapter.beginRelease($generation)")
        }

        override fun finishRelease(generation: Long) {
            players.forEach { transport ->
                runCatching {
                    transport.release()
                }
                log?.add("player.release(${transport.slotId})")
            }
            focusPort?.let { port ->
                runCatching {
                    port.abandonFocus()
                }
                log?.add("focus.abandon()")
            }
        }
    }

    @Test
    fun t1_sessionGenerationRestartRestoresFreshScopeAndAdapterBinding() {
        val dispatcher = SyncCoroutineDispatcher()
        val host = RecordingHost()
        val adapter = FakeSessionAdapter()

        val scope1 = CoroutineScope(SupervisorJob() + dispatcher)
        val session1 =
            DefaultPlaybackSession(
                generation = 1L,
                sessionScope = scope1,
                adapter = adapter,
                host = host,
                mediaSessionReleaser = {},
                artworkPlayerReleaser = {},
            )

        session1.start()
        assertEquals(SessionLifecycle.ACTIVE, session1.lifecycle)
        assertEquals(1L, host.activeGeneration)
        assertSame(scope1, adapter.boundScope)
        assertTrue(scope1.isActive)

        session1.release(ReleaseReason.TASK_REMOVED)
        assertEquals(SessionLifecycle.RELEASED, session1.lifecycle)
        assertFalse(scope1.isActive)
        assertEquals(0L, host.activeGeneration)

        val scope2 = CoroutineScope(SupervisorJob() + dispatcher)
        val session2 =
            DefaultPlaybackSession(
                generation = 2L,
                sessionScope = scope2,
                adapter = adapter,
                host = host,
                mediaSessionReleaser = {},
                artworkPlayerReleaser = {},
            )

        session2.start()
        assertEquals(SessionLifecycle.ACTIVE, session2.lifecycle)
        assertEquals(2L, host.activeGeneration)
        assertEquals(2L, adapter.boundGeneration)
        assertSame(scope2, adapter.boundScope)
        assertFalse(scope1.isActive)
        assertTrue(scope2.isActive)

        var ranOnGen2 = false
        adapter.boundScope!!.launch { ranOnGen2 = true }
        assertTrue(ranOnGen2)
    }

    @Test
    fun t2_releaseFollowsExact7StepOrderAndIsStrictlyIdempotent() {
        val log = mutableListOf<String>()
        val primary = FakePlayerTransport(slotId = "primary")
        val secondary = FakePlayerTransport(slotId = "secondary")
        val precache = FakePlayerTransport(slotId = "precache")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        focus.requestFocus {}

        val dispatcher = SyncCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val host = RecordingHost(log)
        val adapter = FakeSessionAdapter(players = listOf(primary, secondary, precache), focusPort = focus, log = log)
        val session =
            DefaultPlaybackSession(
                generation = 1L,
                sessionScope = scope,
                adapter = adapter,
                host = host,
                mediaSessionReleaser = { log.add("mediaSession.release()") },
                artworkPlayerReleaser = { log.add("artworkPlayer.release()") },
            )

        session.start()
        log.clear()

        session.release(ReleaseReason.TASK_REMOVED)

        assertEquals(
            listOf(
                "adapter.beginRelease(1)",
                "host.onSessionReleasing(1,TASK_REMOVED)",
                "mediaSession.release()",
                "artworkPlayer.release()",
                "player.release(primary)",
                "player.release(secondary)",
                "player.release(precache)",
                "focus.abandon()",
                "host.detachSession(1)",
            ),
            log,
        )
        assertEquals(1, primary.releaseCount)
        assertEquals(1, secondary.releaseCount)
        assertEquals(1, precache.releaseCount)
        assertEquals(1, focus.abandonCount)
        assertFalse(scope.isActive)
        assertEquals(SessionLifecycle.RELEASED, session.lifecycle)

        // Second release call must be a strict no-op.
        log.clear()
        session.release(ReleaseReason.SERVICE_DESTROYED)
        assertTrue(log.isEmpty())
        assertEquals(1, primary.releaseCount)
        assertEquals(1, secondary.releaseCount)
        assertEquals(1, precache.releaseCount)
        assertEquals(1, focus.abandonCount)
    }

    @Test
    fun t3_releaseIsolatesPlayerAndMediaSessionFaults() {
        val log = mutableListOf<String>()
        val recordedErrors = mutableListOf<String>()
        val primary = FakePlayerTransport(slotId = "primary", throwOnRelease = IllegalStateException("player #1 boom"))
        val secondary = FakePlayerTransport(slotId = "secondary")
        val precache = FakePlayerTransport(slotId = "precache")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        focus.requestFocus {}

        val dispatcher = SyncCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val host = RecordingHost(log)
        val adapter = FakeSessionAdapter(players = listOf(primary, secondary, precache), focusPort = focus, log = log)
        val session =
            DefaultPlaybackSession(
                generation = 1L,
                sessionScope = scope,
                adapter = adapter,
                host = host,
                mediaSessionReleaser = {
                    log.add("mediaSession.release()")
                    throw RuntimeException("session boom")
                },
                artworkPlayerReleaser = { log.add("artworkPlayer.release()") },
                onError = { step, _ -> recordedErrors.add(step) },
            )

        session.start()
        session.release(ReleaseReason.TASK_REMOVED)

        assertEquals(1, primary.releaseCount)
        assertEquals(1, secondary.releaseCount)
        assertEquals(1, precache.releaseCount)
        assertEquals(1, focus.abandonCount)
        assertTrue(log.contains("artworkPlayer.release()"))
        assertTrue(log.contains("host.detachSession(1)"))
        assertEquals(0L, host.activeGeneration)
        assertFalse(scope.isActive)
        assertEquals(SessionLifecycle.RELEASED, session.lifecycle)
        assertEquals(listOf("mediaSession.release"), recordedErrors)
    }

    @Test
    fun t8_hotCacheNeverBlocksPolicyAndStaleDetachNeverClearsGen2() {
        val dispatcher = SyncCoroutineDispatcher()
        val cacheScope = CoroutineScope(SupervisorJob() + dispatcher)
        val neverCompletingFlow = flow<String> { /* simulate slow/pending DataStore read */ }
        val cache =
            PlaybackPreferencesCache(
                killServiceOnExitFlow = neverCompletingFlow,
                crossfadeEnabledFlow = MutableSharedFlow(),
                crossfadeDurationMsFlow = MutableSharedFlow(),
                crossfadeDjModeFlow = MutableSharedFlow(),
                watchVideoInsteadOfPlayingAudioFlow = MutableSharedFlow(),
                crossfadeSkipAlbumFlow = MutableSharedFlow(),
                scope = cacheScope,
                collectionDispatcher = dispatcher,
            )

        val startNs = System.nanoTime()
        val hotKillOnExit = cache.killServiceOnExit
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected safe default true before initial DataStore emission", hotKillOnExit)
        assertTrue("Hot cache read stalled: ${elapsedMs}ms", elapsedMs < 1L)

        // !isOngoing guard must remain intact even when killServiceOnExit is false.
        assertEquals(
            TaskRemovedDecision.STOP_AND_RELEASE,
            PlaybackLifecyclePolicy.decideOnTaskRemoved(
                killServiceOnExit = false,
                playWhenReady = false,
                playbackState = PlayerConstants.STATE_READY,
            ),
        )

        // Stale Gen 1 detach arriving after Gen 2 attached must leave Gen 2 untouched.
        val host = RecordingHost()
        val adapter = FakeSessionAdapter()
        val gen1 =
            DefaultPlaybackSession(
                generation = 1L,
                sessionScope = CoroutineScope(SupervisorJob() + dispatcher),
                adapter = adapter,
                host = host,
                mediaSessionReleaser = {},
                artworkPlayerReleaser = {},
            )
        val gen2 =
            DefaultPlaybackSession(
                generation = 2L,
                sessionScope = CoroutineScope(SupervisorJob() + dispatcher),
                adapter = adapter,
                host = host,
                mediaSessionReleaser = {},
                artworkPlayerReleaser = {},
            )

        gen1.start()
        gen2.start()
        assertEquals(2L, host.activeGeneration)

        host.detachSession(expectedGeneration = 1L)
        assertEquals(2L, host.activeGeneration)
        assertSame(gen2, host.attachedSession)
    }

    @Test
    fun t11_sessionRegistryRegistersBeforeAttachAndRemovesBeforeRelease() {
        val log = mutableListOf<String>()
        val dispatcher = SyncCoroutineDispatcher()
        val host = RecordingHost(log)
        val adapter = FakeSessionAdapter(log = log)

        fun buildSession(generation: Long): DefaultPlaybackSession =
            DefaultPlaybackSession(
                generation = generation,
                sessionScope = CoroutineScope(SupervisorJob() + dispatcher),
                adapter = adapter,
                host = host,
                mediaSessionReleaser = { log.add("mediaSession.release($generation)") },
                artworkPlayerReleaser = { log.add("artworkPlayer.release($generation)") },
                sessionRegistry =
                    object : SessionRegistryPort {
                        override fun addSession() {
                            log.add("registry.addSession($generation)")
                        }

                        override fun removeSession() {
                            log.add("registry.removeSession($generation)")
                        }
                    },
            )

        // Generation 1: addSession before host.attachSession; removeSession before mediaSession.release (TASK_REMOVED).
        val gen1 = buildSession(1L)
        gen1.start()
        val addGen1 = log.indexOf("registry.addSession(1)")
        val attachGen1 = log.indexOf("host.attachSession(1)")
        assertTrue("Expected addSession(1) to run", addGen1 >= 0)
        assertTrue("Expected addSession(1) before host.attachSession(1)", addGen1 < attachGen1)

        gen1.release(ReleaseReason.TASK_REMOVED)
        val removeGen1 = log.indexOf("registry.removeSession(1)")
        val releaseGen1 = log.indexOf("mediaSession.release(1)")
        assertTrue("Expected removeSession(1) to run", removeGen1 >= 0)
        assertTrue("Expected removeSession(1) before mediaSession.release(1)", removeGen1 < releaseGen1)

        // Generation 2: same ordering invariants on restart and SERVICE_DESTROYED teardown.
        log.clear()
        val gen2 = buildSession(2L)
        gen2.start()
        val addGen2 = log.indexOf("registry.addSession(2)")
        val attachGen2 = log.indexOf("host.attachSession(2)")
        assertTrue("Expected addSession(2) to run", addGen2 >= 0)
        assertTrue("Expected addSession(2) before host.attachSession(2)", addGen2 < attachGen2)

        gen2.release(ReleaseReason.SERVICE_DESTROYED)
        val removeGen2 = log.indexOf("registry.removeSession(2)")
        val releaseGen2 = log.indexOf("mediaSession.release(2)")
        assertTrue("Expected removeSession(2) to run", removeGen2 >= 0)
        assertTrue("Expected removeSession(2) before mediaSession.release(2)", removeGen2 < releaseGen2)
    }
}
