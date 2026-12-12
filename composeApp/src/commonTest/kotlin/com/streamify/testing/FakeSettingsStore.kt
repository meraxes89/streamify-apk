package com.streamify.testing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory key-value settings double (#615) — the disk-free stand-in for
 * the DataStore/SharedPreferences layer so state suites never touch I/O.
 * Pure commonMain-safe Kotlin: no platform imports, no file system, no
 * wall-clock reads.
 *
 * Typed view: [state] exposes the whole map as a [StateFlow] (so
 * collectLatest-style consumers work), while [string]/[int]/[boolean]/…
 * helpers read the current snapshot for arrange/assert phases.
 */
class FakeSettingsStore {
    private val _values = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _lastWriterTag = MutableStateFlow<String?>(null)

    /** Whole-store snapshot flow — for consumers that collect the map. */
    val state: StateFlow<Map<String, String>> = _values.asStateFlow()

    /** Tag set by the most recent [put] carrying one (test-only provenance). */
    val lastWriterTag: StateFlow<String?> = _lastWriterTag.asStateFlow()

    // ── Raw string API ────────────────────────────────────────────────────────

    /** Current raw value for [key], or null. */
    fun raw(key: String): String? = _values.value[key]

    /** Writes [key] = [value] (null removes the key, like DataStore delete). */
    fun put(
        key: String,
        value: String?,
        writerTag: String? = null,
    ) {
        _values.update { map ->
            if (value == null) map - key else map + (key to value)
        }
        _lastWriterTag.value = writerTag
    }

    fun remove(key: String): Unit = put(key, null)

    fun clear() {
        _values.value = emptyMap()
        _lastWriterTag.value = null
    }

    // ── Typed helpers ─────────────────────────────────────────────────────────

    /** Typed string read with default (mirrors `Flow.first()` defaults in stores). */
    fun string(
        key: String,
        default: String = "",
    ): String = raw(key) ?: default

    /** Typed Int read; unparsable values fall back to [default] like real codecs. */
    fun int(
        key: String,
        default: Int = 0,
    ): Int = raw(key)?.toIntOrNull() ?: default

    /** Typed Long read; unparsable values fall back to [default]. */
    fun long(
        key: String,
        default: Long = 0L,
    ): Long = raw(key)?.toLongOrNull() ?: default

    /** Typed Float read; unparsable values fall back to [default]. */
    fun float(
        key: String,
        default: Float = 0f,
    ): Float = raw(key)?.toFloatOrNull() ?: default

    /** Typed Boolean read; DataStore-style "1"/"0" strings, tolerant of true/false. */
    fun boolean(
        key: String,
        default: Boolean = false,
    ): Boolean =
        when (raw(key)) {
            null -> default
            "1" -> true
            "0" -> false
            "true" -> true
            "false" -> false
            else -> default
        }

    // ── Typed writers ─────────────────────────────────────────────────────────

    fun putInt(key: String, value: Int) = put(key, value.toString())

    fun putLong(key: String, value: Long) = put(key, value.toString())

    fun putFloat(key: String, value: Float) = put(key, value.toString())

    fun putBoolean(key: String, value: Boolean) = put(key, if (value) "1" else "0")

    /** Number of keys currently stored. */
    val size: Int get() = _values.value.size
}

/**
 * Alias matching the issue's naming (`FakePreferences`) — same in-memory
 * double, distinct name for suites that talk about the platform
 * SharedPreferences/DataStore surface rather than the settings store.
 */
typealias FakePreferences = FakeSettingsStore
