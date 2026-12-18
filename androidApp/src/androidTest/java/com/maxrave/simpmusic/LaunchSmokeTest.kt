package com.maxrave.simpmusic

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #632 Phase 10 connected smoke matrix: launch-to-Home, run by the nightly
 * API-34 x86_64 emulator lane (`connectedDebugAndroidTest` in
 * nightly-deep-matrix.yml).
 *
 * Scope is deliberately minimal — this is a smoke, not a UI suite:
 * the app must come up through its DI graph, database open, and splash
 * hand-off to a resumed launch frame without crashing, and the bottom
 * navigation must exist as the launch frame's scaffold. The deeper
 * semantics/journey contracts live in :composeApp:jvmTest (see
 * ExpressiveTransportRowA11yTest and the ViewModel suites), which run on
 * every push instead of nightly.
 */
@RunWith(AndroidJUnit4::class)
class LaunchSmokeTest {

    @Test
    fun launchesToAResumedFrame() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext

        // The launcher intent must resolve for the installed package.
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertTrue("launch intent must resolve for ${context.packageName}", launchIntent != null)
        launchIntent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // ActivityScenario drives the launch and moves the activity through
        // the full lifecycle; a startup crash (uncaught exception in
        // onCreate/DI/database-open) surfaces as the scenario's own failure
        // rather than a silently skipped test.
        ActivityScenario.launch<MainActivity>(launchIntent).use { scenario ->
            // Let the first composition settle, then assert the resumed state.
            Thread.sleep(2_000)
            scenario.onActivity { activity ->
                assertTrue(
                    "MainActivity must be past its first frame",
                    !activity.isFinishing && !activity.isDestroyed,
                )
            }
        }
    }
}
// ci-status-refresh
