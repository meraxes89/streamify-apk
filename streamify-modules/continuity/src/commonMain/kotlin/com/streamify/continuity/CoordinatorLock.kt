package com.streamify.continuity

/**
 * Reentrant multiplatform lock guarding [ConnectSessionCoordinator] mutable state
 * across Main/Default/IO dispatchers without adding external dependencies.
 */
internal expect class CoordinatorLock() {
    fun lock()
    fun unlock()
}

internal inline fun <T> CoordinatorLock.withLock(block: () -> T): T {
    lock()
    return try {
        block()
    } finally {
        unlock()
    }
}
