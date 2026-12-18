package com.maxrave.media3.session

import org.junit.Ignore
import org.junit.Test

/**
 * Remaining red acceptance specification for S06 Part 1 Phase 4.
 *
 * - T4–T7 moved to green JVM tests in `PlaybackPhase2SyncTransportTest`.
 * - T1–T3 and T8 moved to green JVM tests in `PlaybackPhase3SessionTest`.
 * - Partial lifecycle/focus fixes already landed via absorbed patch `0044` (`PlaybackLifecycleTest`).
 */
class PlaybackPhase1AcceptanceTest {
    @Ignore("Enable in Phase 4: TurntableWidgetBridge single-collector guard (P1-5)")
    @Test
    fun t9_repeatedWidgetRefreshesKeepSingleCollector() {
        // Trigger 20 TurntableWidget refreshes across 3 service restart cycles; collector count stays strictly 1.
    }
}
