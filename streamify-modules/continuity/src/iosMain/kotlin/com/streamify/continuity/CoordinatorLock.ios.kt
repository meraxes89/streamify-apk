package com.streamify.continuity

import platform.Foundation.NSRecursiveLock

internal actual class CoordinatorLock {
    private val delegate = NSRecursiveLock()
    actual fun lock() = delegate.lock()
    actual fun unlock() = delegate.unlock()
}
