package com.maxrave.simpmusic.expect

/**
 * Deterministic offline CI mode (Tier 1 emulation, Trap 1): when true, boot must
 * not fire live network work — SDUI remote screens, remote greeting config,
 * update checks, LAN library sync, smart downloads — so UI journeys run against
 * local state only and never flake on Supabase/YouTube reachability.
 *
 * Android: set from `BuildConfig.CI_OFFLINE_SEED` (ciMinified) by
 * `SimpMusicApplication` into the `streamify.ciOffline` system property before
 * composition. Desktop: `-Dstreamify.ciOffline=true`. Wasm/iOS: always false.
 */
expect fun ciOfflineEnabled(): Boolean

/** Pure skip decisions, unit-tested in commonTest. */
object CiOfflinePolicy {
    fun skipSduiNetwork(enabled: Boolean): Boolean = enabled

    fun skipGreetingSync(enabled: Boolean): Boolean = enabled

    fun skipUpdateCheck(enabled: Boolean): Boolean = enabled

    fun skipBackgroundSync(enabled: Boolean): Boolean = enabled
}
