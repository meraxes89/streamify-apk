package com.streamify.playback.session.mode

/**
 * RFC-009 Phase 2B (issue #657): which playback engine implementation the media
 * service constructs at Koin/service-construction time.
 *
 *  - [LEGACY] — `CrossfadeExoPlayerAdapter`, today's stack, byte-for-byte.
 *  - [FSM_V2] — the `Media3SlotDriver` + `PlaybackEngine` path (Phase 2A). Until
 *    the driver lands, selecting it is an observed no-op: the factory logs and
 *    stays on LEGACY, so flipping the flag is always safe.
 */
enum class PlaybackEngineMode {
    LEGACY,
    FSM_V2,
}

/**
 * Read at Koin/service construction. The Android implementation reads a
 * developer preference (`streamify_developer/playback_engine_fsm_v2`, default
 * `false`); the default object serves every other platform and tests.
 */
fun interface PlaybackEngineModeProvider {
    fun currentMode(): PlaybackEngineMode
}

/** The always-safe default: LEGACY. */
object LegacyPlaybackEngineModeProvider : PlaybackEngineModeProvider {
    override fun currentMode(): PlaybackEngineMode = PlaybackEngineMode.LEGACY
}
