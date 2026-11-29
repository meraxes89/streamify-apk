package com.streamify.brain.adapter

import kotlinx.browser.window
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * WasmJS [BrainSegmentWriter] over `window.localStorage` — the same persistence substrate the
 * Sync v5 store already uses on this target. Storage limits cap what the browser can hold, so
 * the shared adapters' bounds (2,000 log entries, 1,500 exposures) stay the real limit here.
 */
actual fun createPlatformBrainSegmentWriter(): BrainSegmentWriter = WasmBrainSegmentWriter()

class WasmBrainSegmentWriter : BrainSegmentWriter {
    private val mutex = Mutex()

    private fun logKey(segment: String) = "hb_${segment}_log"
    private fun snapKey(segment: String) = "hb_${segment}_snap"

    private fun readStorage(key: String): String? = try {
        window.localStorage.getItem(key)
    } catch (_: Throwable) {
        null
    }

    private fun writeStorage(key: String, value: String) {
        try {
            window.localStorage.setItem(key, value)
        } catch (_: Throwable) {
            // Quota exceeded or storage disabled: persistence is best-effort on wasmJs.
        }
    }

    private fun removeStorage(key: String) {
        try {
            window.localStorage.removeItem(key)
        } catch (_: Throwable) {
        }
    }

    override suspend fun appendLine(segment: String, line: String): Long = mutex.withLock {
        val existing = readStorage(logKey(segment)).orEmpty()
        val updated = existing + line + "\n"
        writeStorage(logKey(segment), updated)
        updated.count { it == '\n' }.toLong()
    }

    override suspend fun writeSnapshot(segment: String, json: String) = mutex.withLock {
        writeStorage(snapKey(segment), json)
    }

    override suspend fun readSnapshot(segment: String): String? = mutex.withLock {
        readStorage(snapKey(segment))
    }

    override suspend fun readLines(segment: String): List<String> = mutex.withLock {
        readStorage(logKey(segment)).orEmpty().split('\n').filter { it.isNotBlank() }
    }

    override suspend fun clearSegment(segment: String) = mutex.withLock {
        removeStorage(logKey(segment))
        removeStorage(snapKey(segment))
    }

    override suspend fun truncateLog(segment: String) = mutex.withLock {
        removeStorage(logKey(segment))
    }
}
