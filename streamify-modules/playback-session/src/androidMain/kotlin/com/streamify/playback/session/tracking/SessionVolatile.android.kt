package com.streamify.playback.session.tracking

/** Real `Volatile` on the JVM family (`kotlin.concurrent.Volatile` is itself a typealias there). */
actual typealias SessionVolatile = kotlin.jvm.Volatile
