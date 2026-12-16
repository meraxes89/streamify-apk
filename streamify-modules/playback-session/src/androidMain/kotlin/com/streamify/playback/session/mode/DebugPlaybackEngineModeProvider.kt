package com.streamify.playback.session.mode

import android.content.Context
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

/**
 * The developer-facing runtime toggle (issue #657 deliverable 2): a boolean in
 * the `streamify_developer` preferences selects `FSM_V2`; anything else —
 * missing preference, fresh install, other platforms — is [PlaybackEngineMode.LEGACY].
 *
 * The media service factory reads it once at construction (a singleton), so
 * flipping the flag mid-process does nothing until the process dies and
 * restarts — there is intentionally no live mode switch (ownership transfer
 * of players/focus/queue mid-playback is undefined; see the S06 mode-switch
 * notes). Selecting FSM_V2 before the slot driver is wired into the factory
 * is an observed no-op — the factory logs and stays on the legacy adapter.
 * Registered in debug builds only (see `SimpMusicApplication`): a dev-set or
 * restored preference on a release install can never select the experimental
 * engine, whose factory fallback is LEGACY when no provider is registered.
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
