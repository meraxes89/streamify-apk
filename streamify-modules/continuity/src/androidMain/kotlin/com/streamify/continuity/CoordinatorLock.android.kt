package com.streamify.continuity

import java.util.concurrent.locks.ReentrantLock

internal actual class CoordinatorLock {
    private val delegate = ReentrantLock()
    actual fun lock() = delegate.lock()
    actual fun unlock() = delegate.unlock()
}
