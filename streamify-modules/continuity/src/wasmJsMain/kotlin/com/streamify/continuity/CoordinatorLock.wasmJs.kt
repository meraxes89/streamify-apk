package com.streamify.continuity

internal actual class CoordinatorLock {
    actual fun lock() = Unit
    actual fun unlock() = Unit
}
