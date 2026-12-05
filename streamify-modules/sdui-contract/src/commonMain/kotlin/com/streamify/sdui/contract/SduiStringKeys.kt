package com.streamify.sdui.contract

/**
 * Canonical string keys for [SduiText.ResKey]. Every key listed in [ALL] must be mapped by
 * `ComposeStringResAdapter` in `composeApp` (enforced by a `commonTest` parity gate).
 */
object SduiStringKeys {
    const val HOME_TITLE = "sdui.home.title"
    const val HOME_QUICK_PICKS = "sdui.home.quick_picks"
    const val HOME_FOR_YOU = "sdui.home.for_you"
    const val HOME_NEW_RELEASES = "sdui.home.new_releases"
    const val SEARCH_EXPLORE_TITLE = "sdui.search.explore_title"
    const val SEARCH_MOODS_GENRES = "sdui.search.moods_genres"
    const val LIBRARY_TITLE = "sdui.library.title"
    const val LIBRARY_PLAYLISTS = "sdui.library.playlists"
    const val LIBRARY_LIKED_SONGS = "sdui.library.liked_songs"
    const val LIBRARY_DOWNLOADS = "sdui.library.downloads"
    const val ACTION_PLAY = "sdui.action.play"
    const val ACTION_SHUFFLE = "sdui.action.shuffle"
    const val ACTION_SAVE = "sdui.action.save"
    const val ACTION_SEE_ALL = "sdui.action.see_all"
    const val ACTION_RETRY = "sdui.action.retry"
    const val STATE_LOADING = "sdui.state.loading"
    const val STATE_EMPTY = "sdui.state.empty"

    val ALL: Set<String> =
        setOf(
            HOME_TITLE,
            HOME_QUICK_PICKS,
            HOME_FOR_YOU,
            HOME_NEW_RELEASES,
            SEARCH_EXPLORE_TITLE,
            SEARCH_MOODS_GENRES,
            LIBRARY_TITLE,
            LIBRARY_PLAYLISTS,
            LIBRARY_LIKED_SONGS,
            LIBRARY_DOWNLOADS,
            ACTION_PLAY,
            ACTION_SHUFFLE,
            ACTION_SAVE,
            ACTION_SEE_ALL,
            ACTION_RETRY,
            STATE_LOADING,
            STATE_EMPTY,
        )
}