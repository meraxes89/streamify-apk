package com.maxrave.domain.sync

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Explicit KMP [CoroutineContext.Element] guarding remote playlist sync applier writes
 * against re-enqueueing into `playlist_outbox_op` across Android, JVM, iOS, and Wasm.
 */
class PlaylistSyncWriteGuard(
    val source: String = "plane_g_applier",
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PlaylistSyncWriteGuard> {
        suspend fun isActive(): Boolean = coroutineContext[Key] != null
    }
}
