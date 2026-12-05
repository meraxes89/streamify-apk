package com.maxrave.simpmusic.startup

import com.maxrave.domain.manager.DataStoreManager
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
        assertEquals(DataStoreManager.FALSE, defaults.enableLiquidGlass)
        assertTrue(
            defaults.themeColorSource == DataStoreManager.THEME_COLOR_WALLPAPER ||
                defaults.themeColorSource == DataStoreManager.THEME_COLOR_DEFAULT,
        )
    }
}
