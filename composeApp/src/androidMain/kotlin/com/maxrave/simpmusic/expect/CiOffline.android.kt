package com.maxrave.simpmusic.expect

actual fun ciOfflineEnabled(): Boolean = System.getProperty("streamify.ciOffline") == "true"
