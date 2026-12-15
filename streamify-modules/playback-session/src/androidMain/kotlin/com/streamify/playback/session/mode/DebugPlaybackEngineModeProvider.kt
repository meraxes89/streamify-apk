package com.streamify.playback.session.mode

import android.content.Context
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

/**
 * The developer-facing runtime toggle (issue #657 deliverable 2): a boolean in
 * the `streamify_developer` preferences selects `FSM_V2`; anything else —
 * missing preference, fresh install, other platforms — is [PlaybackEngineMode.LEGACY].
 *
 * The media service factory reads it once at construction, so the switch takes
 * effect on the next service start: flip the flag, restart playback. Until
 * Phase 2A's `Media3SlotDriver` lands, selecting FSM_V2 is an observed no-op —
 * the factory logs and stays on the legacy adapter, which is what makes the
 * toggle safe to ship dark.
 */
class DebugPlaybackEngineModeProvider(
    context: Context,
) : PlaybackEngineModeProvider {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun currentMode(): PlaybackEngineMode =
        if (preferences.getBoolean(FSM_V2_FLAG, false)) {
            PlaybackEngineMode.FSM_V2
        } else {
            PlaybackEngineMode.LEGACY
        }

    private companion object {
        const val PREFERENCES_NAME = "streamify_developer"
        const val FSM_V2_FLAG = "playback_engine_fsm_v2"
    }
}

/**
 * Koin registration for the Android app: the only Phase 2B definition the
 * media service needs. The service factory resolves the provider with
 * `getOrNull` and falls back to [LegacyPlaybackEngineModeProvider] when this
 * module is not loaded (unit tests, other hosts), so the core wiring stays
 * safe by construction.
 */
val playbackSessionAndroidModule =
    module {
        single<PlaybackEngineModeProvider> { DebugPlaybackEngineModeProvider(context = androidContext()) }
    }
