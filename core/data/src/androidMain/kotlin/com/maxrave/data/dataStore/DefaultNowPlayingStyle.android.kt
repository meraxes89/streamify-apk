package com.maxrave.data.dataStore

import com.maxrave.domain.manager.DataStoreManager

actual fun defaultNowPlayingStyle(): String = DataStoreManager.NOW_PLAYING_STYLE_APPLE_MUSIC
