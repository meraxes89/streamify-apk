package com.streamify.playback.session.tracking

/** No-op on the single-threaded JS/wasmJs host: no `Volatile` exists there. */
actual annotation class SessionVolatile()
