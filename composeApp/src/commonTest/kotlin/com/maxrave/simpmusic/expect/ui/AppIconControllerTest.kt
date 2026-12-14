package com.maxrave.simpmusic.expect.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppIconControllerTest {
    @Test
    fun allVariantsHaveUniqueManifestAliasesStartingWithLauncher() {
        val aliases = AppIconVariant.entries.map { it.alias }
        assertEquals(aliases.size, aliases.distinct().size)
        assertTrue(aliases.all { it.startsWith("Launcher") })
        assertEquals("LauncherDefault", AppIconVariant.Default.alias)
    }

    @Test
    fun planAppIconUpdatesEnablesSelectedFirstThenDisablesOthers() {
        val target = AppIconVariant.Cyan
        val plan = planAppIconUpdates(target)

        assertEquals(AppIconVariant.entries.size, plan.size)
        assertEquals(AppIconComponentUpdate(target.alias, enable = true), plan.first())
        assertTrue(plan.drop(1).all { !it.enable && it.alias != target.alias })
    }
}
