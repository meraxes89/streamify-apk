package com.maxrave.data.dataStore

/**
 * The Now Playing style pinned for every install (#538 P2, carried in
 * core.patch): Apple Music always — neither a stored preference nor a
 * synced setting overrides it; see
 * [DataStoreManagerImpl.nowPlayingStyle]. Mirrors the composeApp expect
 * of the same name used to seed collector initials — keep in step.
 */
expect fun defaultNowPlayingStyle(): String
