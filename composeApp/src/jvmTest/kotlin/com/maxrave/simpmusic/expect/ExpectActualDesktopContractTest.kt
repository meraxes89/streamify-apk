package com.maxrave.simpmusic.expect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * JVM actuals for the `expect/actual` platform contracts named in #618.
 *
 * These pin the *shape* of the desktop platform adapters — the properties
 * every target must uphold (non-blank folder path, unmetered always false
 * on Desktop) so a future refactor of the actuals that breaks the contract
 * fails here, on the JVM lane, before reaching any platform shell.
 *
 * The folder-path contract runs against the real `user.home` (the JVM
 * actual reads a JVM property, no disk access needed for the assertions);
 * every assertion is on the returned string only.
 */
class ExpectActualDesktopContractTest {

    @Test
    fun downloadFolderPathIsNonBlankAbsoluteAndEndsWithDownloads() {
        val path = getDownloadFolderPath()
        val separator = java.io.File.separatorChar
        val isAbsolute =
            when {
                separator == '/' -> path.startsWith("/")
                else -> path.length > 2 && path[1] == ':' && (path[0] in 'A'..'Z' || path[0] in 'a'..'z')
            }

        assertNotNull(path)
        assertTrue(path.isNotBlank(), "desktop download folder path must never be blank")
        assertTrue(isAbsolute, "desktop download folder path must be absolute (unix root or windows drive); got '$path'")
        assertTrue(
            path.endsWith("Downloads"),
            "the JVM actual appends /Downloads to user.home; got '$path'",
        )
    }

    @Test
    fun downloadFolderPathMatchesTheUsersHome() {
        val expected = System.getProperty("user.home") + "/Downloads"
        assertEquals(expected, getDownloadFolderPath())
    }

    @Test
    fun unmeteredNetworkIsAlwaysFalseOnDesktop() {
        // Desktop has no Smart downloads; the gate must never report a
        // metered-state change source there.
        assertFalse(isOnUnmeteredNetwork())
        assertFalse(isOnUnmeteredNetwork(), "the desktop actual must be a constant false, not state-dependent")
    }

    @Test
    fun wallpaperDynamicColorIsUnsupportedOnDesktop() {
        // Desktop themes never follow the OS wallpaper; the common
        // StartupThemeSnapshot path must not take the dynamic-color branch.
        assertFalse(com.maxrave.simpmusic.expect.ui.isWallpaperDynamicColorSupported())
    }
}
