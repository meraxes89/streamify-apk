package com.streamify.playback.session.shadow

import android.util.Log

/**
 * Read-only Shadow Mode logging sink (issue #657 deliverable 3): every
 * structured [ShadowDivergence] lands on logcat under the `ShadowMode` tag in
 * its stable single-line form, so Debug/Nightly runs can be scanned, filtered
 * and aggregated (`adb logcat -s ShadowMode`) before the FSM_V2 cutover.
 */
object AndroidShadowDivergenceSink : ShadowDivergenceSink {
    private const val TAG = "ShadowMode"

    override fun onDivergence(divergence: ShadowDivergence) {
        Log.w(TAG, divergence.asLogLine())
    }
}
