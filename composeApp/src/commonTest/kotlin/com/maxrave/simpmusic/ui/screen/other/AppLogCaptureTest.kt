package com.maxrave.simpmusic.ui.screen.other

import kotlinx.io.files.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLogCaptureTest {

    private var fakeNowMs = 1_000_000L

    @BeforeTest
    fun setup() {
        AppLogCapture.resetForTests()
        AppLogCapture.nowMs = { fakeNowMs }
    }

    @AfterTest
    fun tearDown() {
        AppLogCapture.resetForTests()
        AppLogCapture.nowMs = { kotlin.time.Clock.System.now().toEpochMilliseconds() }
    }

    @Test
    fun captureIsOffByDefault() {
        assertFalse(AppLogCapture.isCapturing())
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
    }

    @Test
    fun enableForOneHourSetsDeadlineOneHourOut() {
        val deadline = AppLogCapture.enableForOneHour()

        assertEquals(fakeNowMs + AppLogCapture.CAPTURE_DURATION_MS, deadline)
        assertEquals(deadline, AppLogCapture.enabledUntilMs.value)
        assertTrue(AppLogCapture.isCapturing())
    }

    @Test
    fun captureStopsByItselfAfterOneHour() {
        AppLogCapture.enableForOneHour()

        fakeNowMs += AppLogCapture.CAPTURE_DURATION_MS - 1
        assertTrue(AppLogCapture.isCapturing())

        fakeNowMs += 2
        assertFalse(AppLogCapture.isCapturing())

        AppLogCapture.expireIfDue()
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
    }

    @Test
    fun disableStopsImmediately() {
        AppLogCapture.enableForOneHour()
        AppLogCapture.disable()

        assertFalse(AppLogCapture.isCapturing())
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
    }

    @Test
    fun restoreKeepsFutureDeadlineAndDropsElapsedOne() {
        AppLogCapture.restore(fakeNowMs + 60_000L)
        assertEquals(fakeNowMs + 60_000L, AppLogCapture.enabledUntilMs.value)
        assertTrue(AppLogCapture.isCapturing())

        AppLogCapture.restore(fakeNowMs - 1)
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
        assertFalse(AppLogCapture.isCapturing())

        AppLogCapture.restore(0L)
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
    }

    @Test
    fun logFilesAreEmptyBeforeInstallAndLiveFileIsLast() {
        // Readback must come from AppLogCapture's own directory: core
        // Logger.logFiles() stays empty because enableFileLogging() never runs.
        assertEquals(emptyList(), AppLogCapture.logFiles("app"))

        val app = AppLogCapture.logFilePaths("/logs", "app", 3)
        // Expected paths go through Path too: toString() uses the platform
        // separator (backslash on Windows), so hardcoded "/logs/..." literals
        // only match on Unix-like systems.
        assertEquals(
            listOf(
                Path("/logs", "app-2.log").toString(),
                Path("/logs", "app-1.log").toString(),
                Path("/logs", "app.log").toString(),
            ),
            app,
        )
        assertEquals(
            listOf(Path("/logs", "error.log").toString()),
            AppLogCapture.logFilePaths("/logs", "error", 1),
        )
    }

    @Test
    fun resolveDeadlineBoundary() {
        assertEquals(0L, AppLogCapture.resolveDeadline(100L, 100L))
        assertEquals(101L, AppLogCapture.resolveDeadline(101L, 100L))
        assertEquals(0L, AppLogCapture.resolveDeadline(0L, 100L))
    }

    @Test
    fun restoreDoesNotOverwriteLiveUserToggle() {
        // User enables capture before startup restore completes.
        val enabledDeadline = AppLogCapture.enableForOneHour()
        AppLogCapture.restore(0L)
        assertEquals(enabledDeadline, AppLogCapture.enabledUntilMs.value)
        assertTrue(AppLogCapture.isCapturing())

        // User disables capture before a stale future deadline finishes loading.
        AppLogCapture.disable()
        AppLogCapture.restore(fakeNowMs + 60_000L)
        assertEquals(0L, AppLogCapture.enabledUntilMs.value)
        assertFalse(AppLogCapture.isCapturing())
    }
}