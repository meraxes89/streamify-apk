package com.streamify.supabase

import kotlinx.coroutines.CoroutineDispatcher

internal expect val platformIoDispatcher: CoroutineDispatcher

private var ioDispatcherOverride: CoroutineDispatcher? = null

internal val ioDispatcher: CoroutineDispatcher
    get() = ioDispatcherOverride ?: platformIoDispatcher

internal fun setIoDispatcherForTesting(dispatcher: CoroutineDispatcher?) {
    ioDispatcherOverride = dispatcher
}
