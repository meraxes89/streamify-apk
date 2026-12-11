package com.maxrave.simpmusic.expect.ui

import com.maxrave.domain.manager.DataStoreManager

actual fun defaultNowPlayingStyle(): String = DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC