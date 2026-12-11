package com.maxrave.simpmusic.expect.ui

/**
 * The Now Playing style pinned for every install and collector first frame:
 * Apple Music on every platform (Android 8+ / `minSdk = 26`; every surface
 * now has an API 26–30 fallback, #538 P2). Mirrors the `core/data` expect of
 * the same name — keep the two in step. Neither a stored preference nor a
 * synced setting overrides it; the DataStore flow always emits Apple Music.
 */
expect fun defaultNowPlayingStyle(): String