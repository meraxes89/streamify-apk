package com.maxrave.simpmusic.ui.screen.other

import co.touchlab.kermit.Message
import co.touchlab.kermit.MessageStringFormatter
import co.touchlab.kermit.Severity
import co.touchlab.kermit.Tag
import co.touchlab.kermit.io.RollingFileLogWriter
import co.touchlab.kermit.io.RollingFileLogWriterConfig
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * App-log file capture gate (#527 follow-up).
 *
 * The writers are installed at startup but stay disabled: nothing is written
 * to the log files until the user turns capture on in the App log screen, and
 * capture then stops by itself after [CAPTURE_DURATION_MS] — the gate is
 * checked on every log call, so expiry holds even if the app process is
 * restarted inside the window (the deadline is persisted in DataStore).
 *
 * This replaces the unconditional `Logger.enableFileLogging` startup calls:
 * core's wrapper has no disable API and `core/` is upstream, so the gate
 * lives here in the rolling writers' `isLoggable` instead. File names,
 * rolling sizes, severities, and the line format mirror core's writers
 * exactly, so `AppLogScreen` parsing is unchanged.
 */
object AppLogCapture {

    /** DataStore key holding the capture deadline as epoch milliseconds ("0"/absent = off). */
    const val PREF_DEADLINE_KEY = "app_log_capture_deadline_ms"

    const val CAPTURE_DURATION_MS: Long = 60L * 60L * 1000L

    // Mirrors core Logger's rolling counts (its consts are private).
    private const val APP_LOG_FILES = 3
    private const val ERROR_LOG_FILES = 2

    private val _enabledUntilMs = MutableStateFlow(0L)

    /** Epoch-ms until which capture is on; 0 means off. */
    val enabledUntilMs: StateFlow<Long> = _enabledUntilMs.asStateFlow()

    /** Test seam: replaceable clock so expiry logic can be exercised deterministically. */
    var nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val installedState = MutableStateFlow(false)
    private val userToggledState = MutableStateFlow(false)

    /** Folder [install] writes to; null before install. Readback goes through here, not
     *  core `Logger.logFiles()` — that one only knows the directory when
     *  `Logger.enableFileLogging()` ran, which this gate replaced (#527 follow-up). */
    @Volatile
    var logDirectory: String? = null
        private set

    fun install(directory: String) {
        if (!installedState.compareAndSet(expect = false, update = true)) return
        logDirectory = directory
        val path = Path(directory)
        // The writer opens its file but never creates the folder.
        runCatching { SystemFileSystem.createDirectories(path) }
        co.touchlab.kermit.Logger.addLogWriter(
            GatedRollingFileWriter(
                directory = path,
                name = Logger.APP_LOG,
                rollOnSize = 1_000_000,
                maxLogFiles = APP_LOG_FILES,
                minSeverity = Severity.Info,
            ),
            GatedRollingFileWriter(
                directory = path,
                name = Logger.ERROR_LOG,
                rollOnSize = 512_000,
                maxLogFiles = ERROR_LOG_FILES,
                minSeverity = Severity.Error,
            ),
        )
    }

    /** Rolling files behind [name], oldest first with the live file last — same naming
     *  and ordering as core `Logger.logFiles()`, which `LogTail` depends on. */
    fun logFiles(name: String): List<String> {
        val directory = logDirectory ?: return emptyList()
        val count = if (name == Logger.ERROR_LOG) ERROR_LOG_FILES else APP_LOG_FILES
        return logFilePaths(directory, name, count)
    }

    internal fun logFilePaths(
        directory: String,
        name: String,
        maxFiles: Int,
    ): List<String> = (maxFiles - 1 downTo 0).map { index ->
        Path(directory, if (index == 0) "$name.log" else "$name-$index.log").toString()
    }

    fun isCapturing(): Boolean = _enabledUntilMs.value > nowMs()

    fun enableForOneHour(): Long {
        userToggledState.value = true
        val deadline = nowMs() + CAPTURE_DURATION_MS
        _enabledUntilMs.value = deadline
        return deadline
    }

    fun disable() {
        userToggledState.value = true
        _enabledUntilMs.value = 0L
    }

    /** Restores a persisted deadline; an already-past deadline resolves to off.
     *  Never overrides a live toggle made by the user before startup restore completed. */
    fun restore(persistedDeadlineMs: Long) {
        if (userToggledState.value) return
        _enabledUntilMs.value = resolveDeadline(persistedDeadlineMs, nowMs())
    }

    internal fun resetForTests() {
        userToggledState.value = false
        _enabledUntilMs.value = 0L
    }

    internal fun resolveDeadline(persistedDeadlineMs: Long, nowMsValue: Long): Long =
        if (persistedDeadlineMs > nowMsValue) persistedDeadlineMs else 0L

    /** Flips an elapsed deadline back to off; safe to call any number of times. */
    fun expireIfDue() {
        val deadline = _enabledUntilMs.value
        if (deadline in 1..nowMs()) {
            _enabledUntilMs.value = 0L
        }
    }

    suspend fun restoreFrom(dataStore: DataStoreManager) {
        val persisted = dataStore.getString(PREF_DEADLINE_KEY).first()?.toLongOrNull() ?: 0L
        restore(persisted)
    }

    suspend fun persistDeadline(dataStore: DataStoreManager, deadlineMs: Long) {
        // NonCancellable prevents a quick back-navigation after toggling from dropping the write.
        withContext(NonCancellable + Dispatchers.IO) {
            dataStore.putString(PREF_DEADLINE_KEY, deadlineMs.toString())
        }
    }

    /** "HH:mm" in the device time zone, for user-facing capture state copy. */
    fun formatDeadlineTime(deadlineMs: Long): String {
        val local = Instant.fromEpochMilliseconds(deadlineMs).toLocalDateTime(TimeZone.currentSystemDefault())
        return local.hour.toString().padStart(2, '0') + ":" + local.minute.toString().padStart(2, '0')
    }
}

private class GatedRollingFileWriter(
    directory: Path,
    name: String,
    rollOnSize: Long,
    maxLogFiles: Int,
    private val minSeverity: Severity,
) : RollingFileLogWriter(
    config = RollingFileLogWriterConfig(
        logFileName = name,
        logFilePath = directory,
        rollOnSize = rollOnSize,
        maxLogFiles = maxLogFiles,
    ),
    messageStringFormatter = AppLogCaptureFormatter,
) {
    override fun isLoggable(
        tag: String,
        severity: Severity,
    ): Boolean = severity >= minSeverity && AppLogCapture.isCapturing()
}

/** Mirrors core's `LogLineFormatter` byte-for-byte so `AppLogScreen` parsing is unchanged. */
private object AppLogCaptureFormatter : MessageStringFormatter {
    override fun formatMessage(
        severity: Severity?,
        tag: Tag?,
        message: Message,
    ): String = "${severity?.name?.first() ?: '-'}/${tag?.tag.orEmpty()}: ${redactSecrets(message.message)}"
}
