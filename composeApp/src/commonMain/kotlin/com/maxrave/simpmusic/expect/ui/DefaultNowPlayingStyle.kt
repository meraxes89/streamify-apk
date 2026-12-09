package com.maxrave.simpmusic.expect.ui

/**
 * The Now Playing style a fresh install (or a collector's first frame) starts
 * with when the user has never chosen one: Apple Music on Android 8+
 * (`minSdk = 26`; every surface now has an API 26–30 fallback, #538 P2),
 * Spotify everywhere else. Mirrors the `core/data` expect of the same name
 * that backs the DataStore fallback — keep the two in step. An explicit user
 * choice in `NOW_PLAYING_STYLE` always wins over this default.
 */
expect fun defaultNowPlayingStyle(): String