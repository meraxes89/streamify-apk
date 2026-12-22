package com.maxrave.kotlinytmusicscraper.extractor

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Canonical single-flight owner for YouTube `visitorData` used by both InnerTube
 * requests and BotGuard `PoToken` minting so tokens stay bound to the active identity.
 */
interface VisitorDataSession {
    /** Returns a cached non-blank `visitorData` or fetches one once under a single-flight lock. */
    suspend fun ensureVisitorData(): String

    /** Clears the cached value only if it still matches [staleVisitorData]. */
    fun invalidate(staleVisitorData: String)
}

/**
 * Thread-safe [VisitorDataSession] that coalesces concurrent cold-start bootstrap calls
 * onto a single [fetcher] invocation.
 */
class DefaultVisitorDataSession(
    initialVisitorData: () -> String? = { null },
    private val fetcher: suspend () -> String?,
    private val onVisitorDataUpdated: (String) -> Unit = {},
) : VisitorDataSession {
    private val mutex = Mutex()

    @kotlin.concurrent.Volatile
    private var cached: String? = initialVisitorData()?.takeIf { it.isNotBlank() }

    override suspend fun ensureVisitorData(): String {
        cached?.takeIf { it.isNotBlank() }?.let { return it }
        return mutex.withLock {
            cached?.takeIf { it.isNotBlank() }?.let { return@withLock it }
            val fetched =
                try {
                    fetcher()?.trim()?.takeIf { it.isNotEmpty() }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            if (fetched != null) {
                cached = fetched
                onVisitorDataUpdated(fetched)
                fetched
            } else {
                cached.orEmpty()
            }
        }
    }

    override fun invalidate(staleVisitorData: String) {
        if (staleVisitorData.isNotBlank() && cached == staleVisitorData) {
            cached = null
        }
    }
}
