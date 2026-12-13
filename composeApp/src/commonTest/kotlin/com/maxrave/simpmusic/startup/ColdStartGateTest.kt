package com.maxrave.simpmusic.startup

import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ColdStartGateTest {
    @BeforeTest
    fun setUp() {
        ColdStartGate.resetForTest(BootStage.PRE_COMPOSE)
    }

    @AfterTest
    fun tearDown() {
        ColdStartGate.resetForTest(BootStage.PRE_COMPOSE)
    }

    @Test
    fun advancesMonotonicallyAndNeverRegresses() {
        assertEquals(BootStage.PRE_COMPOSE, ColdStartGate.stage.value)
        assertTrue(ColdStartGate.isAtLeast(BootStage.PRE_COMPOSE))
        assertFalse(ColdStartGate.isAtLeast(BootStage.SPLASH_ACTIVE))

        ColdStartGate.advanceTo(BootStage.SPLASH_ACTIVE)
        assertEquals(BootStage.SPLASH_ACTIVE, ColdStartGate.stage.value)
        assertTrue(ColdStartGate.isAtLeast(BootStage.SPLASH_ACTIVE))

        // Attempt regression -> must be ignored
        ColdStartGate.advanceTo(BootStage.PRE_COMPOSE)
        assertEquals(BootStage.SPLASH_ACTIVE, ColdStartGate.stage.value)

        // Skip intermediate stage -> allowed forward
        ColdStartGate.advanceTo(BootStage.INTERACTIVE_READY)
        assertEquals(BootStage.INTERACTIVE_READY, ColdStartGate.stage.value)
        assertTrue(ColdStartGate.isAtLeast(BootStage.SPLASH_PREMOUNT_SHELL))
        assertTrue(ColdStartGate.isAtLeast(BootStage.INTERACTIVE_READY))

        // Attempt regression back to SPLASH_PREMOUNT_SHELL -> must be ignored
        ColdStartGate.advanceTo(BootStage.SPLASH_PREMOUNT_SHELL)
        assertEquals(BootStage.INTERACTIVE_READY, ColdStartGate.stage.value)
    }

    @Test
    fun defaultThemeSnapshotUsesSafeDefaults() {
        val defaults = StartupThemeSnapshot.defaultForPlatform()
        assertEquals(DataStoreManager.THEME_MODE_SYSTEM, defaults.themeMode)
        assertEquals(DataStoreManager.DEFAULT_THEME_COLOR_HEX, defaults.customThemeColorHex)
        assertEquals(DataStoreManager.TRUE, defaults.enableLiquidGlass)
        assertEquals(
            com.maxrave.simpmusic.ui.theme.THEME_COLOR_ALBUM_ART,
            defaults.themeColorSource,
        )
    }

    // ── #618: concurrency, fallback, and state-reset invariants ────────────────

    @Test
    fun concurrentAdvanceToNeverLosesTheHighestStageOrRegresses(): Unit = runBlocking {
        // 16 workers race the CAS loop with different (and repeated) targets;
        // the gate must end at the highest stage any worker reached and never
        // regress below it mid-race. Deterministic outcome: the final stage is
        // always INTERACTIVE_READY because at least one worker targets it.
        val workers = 16
        val targets =
            listOf(
                BootStage.SPLASH_ACTIVE,
                BootStage.SPLASH_PREMOUNT_SHELL,
                BootStage.INTERACTIVE_READY,
            )
        (0 until workers).map { workerId ->
            async(Dispatchers.Default) {
                repeat(50) { i ->
                    ColdStartGate.advanceTo(targets[(workerId + i) % targets.size])
                }
            }
        }.awaitAll()

        assertEquals(BootStage.INTERACTIVE_READY, ColdStartGate.stage.value)
        assertTrue(ColdStartGate.isAtLeast(BootStage.INTERACTIVE_READY))
    }

    @Test
    fun concurrentRegressionAttemptsNeverPullTheGateBackwards(): Unit = runBlocking {
        ColdStartGate.advanceTo(BootStage.INTERACTIVE_READY)

        // Regression storms from many workers must be no-ops against a gate
        // already past those stages.
        val regressionTargets =
            listOf(BootStage.PRE_COMPOSE, BootStage.SPLASH_ACTIVE, BootStage.SPLASH_PREMOUNT_SHELL)
        (0 until 16).map { workerId ->
            async(Dispatchers.Default) {
                repeat(25) {
                    ColdStartGate.advanceTo(regressionTargets[workerId % regressionTargets.size])
                }
            }
        }.awaitAll()

        assertEquals(BootStage.INTERACTIVE_READY, ColdStartGate.stage.value)
    }

    @Test
    fun resetForTestRestoresArbitraryInitialStages() {
        // The test seam must allow arranging any starting stage, including
        // mid-boot states, for downstream suites (timeout/fallback tests).
        ColdStartGate.resetForTest(BootStage.SPLASH_PREMOUNT_SHELL)
        assertEquals(BootStage.SPLASH_PREMOUNT_SHELL, ColdStartGate.stage.value)
        assertTrue(ColdStartGate.isAtLeast(BootStage.SPLASH_ACTIVE))
        assertFalse(ColdStartGate.isAtLeast(BootStage.INTERACTIVE_READY))

        // Advance from the reset point still works monotonically.
        ColdStartGate.advanceTo(BootStage.INTERACTIVE_READY)
        assertTrue(ColdStartGate.isAtLeast(BootStage.INTERACTIVE_READY))
    }
}
