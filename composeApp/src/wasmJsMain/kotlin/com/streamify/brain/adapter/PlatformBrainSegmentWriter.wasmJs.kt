package com.streamify.brain.adapter

import com.maxrave.logger.Logger
import kotlinx.browser.window

/**
 * WasmJS [BrainSegmentWriter] over `window.localStorage` — the same persistence substrate the
 * Sync v5 store already uses on this target. Storage limits cap what the browser can hold, so
 * the shared adapters' bounds (2,000 log entries, 1,500 exposures) stay the real limit here.
 *
 * Quota or disabled-storage errors keep an in-memory fallback for the active session, log a
 * warning, and propagate so callers never treat a failed write as durable.
 */
actual fun createPlatformBrainSegmentWriter(): BrainSegmentWriter = WasmBrainSegmentWriter()

class WasmBrainSegmentWriter : KeyValueBrainSegmentWriter(
    storage = object : BrainKeyValueStorage {
        override fun getItem(key: String): String? = window.localStorage.getItem(key)
        override fun setItem(key: String, value: String) {
            window.localStorage.setItem(key, value)
        }
        override fun removeItem(key: String) {
            window.localStorage.removeItem(key)
        }
    },
    onPersistFailure = { message, error ->
        Logger.w("HomeBrain", "$message: ${error.message}")
    },
)
