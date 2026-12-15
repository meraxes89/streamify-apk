package com.streamify.playback.session.tracking

/**
 * Cross-thread visibility for the tracker's mutable fields on the targets that
 * support it. `kotlin.concurrent.Volatile` is JVM/Native-only, so the module
 * declares its own annotation: JVM-family and Apple actuals map to the real
 * `Volatile`, and the single-threaded JS/wasmJs hosts get a no-op — found when
 * #657's PR first made `:composeApp` (and therefore this module) compile for
 * wasmJs.
 */
expect annotation class SessionVolatile()
