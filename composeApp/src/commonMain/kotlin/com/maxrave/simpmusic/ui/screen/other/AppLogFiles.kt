package com.maxrave.simpmusic.ui.screen.other

import com.maxrave.domain.extension.epochMillisToLocalDateTime
import com.maxrave.domain.extension.now
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.expect.shareImage
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.utils.VersionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.number
import java.io.File
import java.io.RandomAccessFile
import kotlin.time.Clock
import kotlin.time.Instant

// Reading back the files Logger.enableFileLogging writes: parsing, tailing and exporting.
// The screen that shows them is AppLogScreen.

/** One entry of the on-disk log: its head line, plus whatever followed it (a stack trace). */
internal data class LogLine(
    val id: Long,
    val epochMillis: Long,
    val level: Char,
    val tag: String,
    val message: String,
    val detail: String,
) {
    val isError get() = level == 'E' || level == 'A'

    fun matches(query: String): Boolean =
        query.isBlank() ||
            tag.contains(query, ignoreCase = true) ||
            message.contains(query, ignoreCase = true) ||
            detail.contains(query, ignoreCase = true)

    fun render(): String =
        buildString {
            append(clockTime(epochMillis)).append(' ').append(level).append('/').append(tag).append(": ").append(message)
            if (detail.isNotEmpty()) append('\n').append(detail)
        }
}

internal fun levelRank(level: Char): Int = "VDIWEA".indexOf(level)

private const val MAX_READ_CHUNK_BYTES = 2 * 1024 * 1024
private const val HEAD_SIGNATURE_BYTES = 64

/**
 * Follows one rolling log ([AppLogCapture.logFiles]) the way `tail -f` follows a file: the first call
 * reads every file of it, later calls only what was appended to the live file since. Not
 * thread-safe; one caller at a time.
 */
internal class LogTail(
    private val name: String,
    private val keep: Int,
    private val filesProvider: () -> List<File> = { AppLogCapture.logFiles(name).map(::File) },
) {
    private var liveOffset = -1L
    private var liveHeadSignature: ByteArray? = null
    private var nextId = 0L

    var lines: List<LogLine> = emptyList()
        private set

    /** Forgets what was read; the next [poll] takes every file again from the top. */
    fun reset() {
        liveOffset = -1L
        liveHeadSignature = null
        lines = emptyList()
    }

    /** True when [lines] changed. */
    fun poll(): Boolean {
        val files = filesProvider()
        val live = files.lastOrNull() ?: return false
        if (!live.exists()) {
            if (liveOffset < 0) {
                reload(files)
                return lines.isNotEmpty()
            }
            reset()
            return true
        }
        return RandomAccessFile(live, "r").use { raf ->
            val size = raf.length()
            val head = readHeadSignature(raf, size)
            val rotated =
                liveOffset < 0 ||
                    size < liveOffset ||
                    (liveHeadSignature != null && !head.contentEquals(liveHeadSignature))
            when {
                rotated -> {
                    reload(files)
                    true
                }

                size == liveOffset -> false

                else -> {
                    val (text, end) = readCompleteLines(raf, liveOffset)
                    liveOffset = end
                    liveHeadSignature = readHeadSignature(raf, raf.length())
                    if (text.isEmpty()) return@use false
                    append(text)
                    true
                }
            }
        }
    }

    private fun reload(files: List<File>) {
        nextId = 0
        val text = StringBuilder()
        files.dropLast(1).filter(File::exists).forEach { text.append(it.readText()) }
        val live = files.last()
        if (live.exists()) {
            RandomAccessFile(live, "r").use { raf ->
                val (liveText, end) = readCompleteLines(raf, 0)
                text.append(liveText)
                liveOffset = end
                liveHeadSignature = readHeadSignature(raf, raf.length())
            }
        } else {
            liveOffset = 0L
            liveHeadSignature = null
        }
        lines = emptyList()
        append(text.toString())
    }

    private fun append(text: String) {
        val parsed = parseLog(text, nextId)
        nextId += parsed.lines.size
        var current = lines
        // A read can end between a head line and its stack trace; the rest belongs to the last entry.
        // If current is empty (e.g. rollover started mid-stack-trace), keep it as a continuation entry
        // instead of silently dropping it.
        if (parsed.leading.isNotEmpty()) {
            if (current.isNotEmpty()) {
                val last = current.last()
                val detail = listOf(last.detail, parsed.leading).filter(String::isNotEmpty).joinToString("\n")
                current = current.dropLast(1) + last.copy(detail = detail)
            } else {
                val fallbackTime = parsed.lines.firstOrNull()?.epochMillis ?: nowEpochMillis()
                current =
                    listOf(
                        LogLine(
                            id = nextId++,
                            epochMillis = fallbackTime,
                            level = 'I',
                            tag = "Log",
                            message = "(continued)",
                            detail = parsed.leading,
                        ),
                    )
            }
        }
        lines = (current + parsed.lines).takeLast(keep)
    }
}

private fun readHeadSignature(
    raf: RandomAccessFile,
    length: Long,
): ByteArray {
    val count = minOf(length, HEAD_SIGNATURE_BYTES.toLong()).toInt()
    if (count <= 0) return ByteArray(0)
    val bytes = ByteArray(count)
    raf.seek(0)
    raf.readFully(bytes)
    return bytes
}

/** Everything from [from] to the last complete line (bounded to [MAX_READ_CHUNK_BYTES]), and the offset just past it. */
private fun readCompleteLines(
    raf: RandomAccessFile,
    from: Long,
): Pair<String, Long> {
    val length = raf.length()
    if (length <= from) return "" to from
    val toRead = minOf(length - from, MAX_READ_CHUNK_BYTES.toLong()).toInt()
    val bytes = ByteArray(toRead)
    raf.seek(from)
    raf.readFully(bytes)
    val end = bytes.lastIndexOf('\n'.code.toByte())
    if (end < 0) return "" to from
    return bytes.decodeToString(0, end + 1) to from + end + 1
}

private class ParsedLog(
    val leading: String,
    val lines: List<LogLine>,
)

// "2026-10-06T07:02:31.802Z I/Tag: message" — RollingFileLogWriter's timestamp, then the
// "L/Tag: message" that Logger's LogLineFormatter writes.
private val HEAD_LINE = Regex("""^(\S+) ([VDIWEA])/([^:]*): (.*)$""")

private fun parseLog(
    text: String,
    firstId: Long,
): ParsedLog {
    val leading = StringBuilder()
    val lines = ArrayList<LogLine>()
    var head: MatchResult? = null
    var time = 0L
    val detail = StringBuilder()

    fun close() {
        val match = head ?: return
        lines +=
            LogLine(
                id = firstId + lines.size,
                epochMillis = time,
                level = match.groupValues[2].first(),
                tag = match.groupValues[3],
                message = match.groupValues[4],
                detail = detail.toString().trimEnd(),
            )
        detail.clear()
    }

    for (raw in text.lineSequence()) {
        val match = HEAD_LINE.matchEntire(raw)
        val millis = match?.let { runCatching { Instant.parse(it.groupValues[1]).toEpochMilliseconds() }.getOrNull() }
        if (match != null && millis != null) {
            close()
            head = match
            time = millis
        } else if (raw.isNotBlank()) {
            (if (head == null) leading else detail).appendLine(raw)
        }
    }
    close()
    return ParsedLog(leading.toString().trimEnd(), lines)
}

/** `HH:mm:ss.SSS` for today, with the date in front for anything older. */
internal fun clockTime(epochMillis: Long): String {
    val time = epochMillisToLocalDateTime(epochMillis)
    val today = now().date
    val clock =
        "${time.hour.pad()}:${time.minute.pad()}:${time.second.pad()}.${(time.nanosecond / 1_000_000).toString().padStart(3, '0')}"
    return if (time.date == today) clock else "${time.day.pad()}/${time.month.number.pad()} $clock"
}

private fun Int.pad(): String = toString().padStart(2, '0')

internal fun nowEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

/**
 * Cookies, tokens and auth headers never leave the device in an export, even though the files on
 * it are the app's own. Patterns, not a parser: a log line has no grammar to parse.
 */
private val SECRETS =
    listOf(
        Regex("""(?i)\b(authorization|cookie|set-cookie)(\s*[:=]\s*)[^\r\n]+""") to "$1$2[redacted]",
        Regex("""\b(SAPISID|APISID|HSID|SSID|SID|SIDCC|LOGIN_INFO|sp_dc|sp_key|__Secure-[\w-]+)=[^;\s&"']+""") to "$1=[redacted]",
        Regex("""(?i)([?&](?:key|token|access_token|refresh_token|api_key|sig|signature)=)[^&\s"']+""") to "$1[redacted]",
        Regex("""(?i)\b(bearer\s+)[\w.~+/=-]+""") to "$1[redacted]",
        // JSON fields carrying tokens, passwords, or client secrets.
        Regex("""(?i)("(?:access_token|refresh_token|id_token|api_key|password|client_secret|token|authorization|cookie)"\s*:\s*")[^"]*(")""") to "$1[redacted]$2",
        // AI provider keys: OpenAI, OpenRouter, Anthropic and most compatible routers start with sk-.
        Regex("""\bsk-[\w-]{16,}""") to "sk-[redacted]",
        // Netscape cookie-file rows (domain, flag, path, secure, expiry, name, value), tab separated.
        Regex("""((?:TRUE|FALSE)\t\d+\t[^\t\r\n]+\t)[^\t\r\n]+""") to "$1[redacted]",
        // A googlevideo URL carries the listener's IP, as ip=… or as an /ip/… path segment.
        Regex("""(?i)([?&/]ip[=/])[0-9a-f:.]+""") to "$1[redacted]",
    )

internal fun redactSecrets(text: String): String = SECRETS.fold(text) { acc, (pattern, replacement) -> pattern.replace(acc, replacement) }

/** Deletes rotated backups and truncates the active log file to 0 bytes so open writers stay valid. */
internal fun clearLogFiles(filesByName: Map<String, List<File>>) {
    for (files in filesByName.values) {
        files.dropLast(1).forEach { runCatching { if (it.exists()) it.delete() } }
        files.lastOrNull()?.let { live ->
            runCatching {
                if (live.exists()) {
                    RandomAccessFile(live, "rw").use { it.setLength(0L) }
                }
            }
        }
    }
}

internal suspend fun clearAllLogs() {
    withContext(Dispatchers.IO) {
        clearLogFiles(
            mapOf(
                Logger.APP_LOG to AppLogCapture.logFiles(Logger.APP_LOG).map(::File),
                Logger.ERROR_LOG to AppLogCapture.logFiles(Logger.ERROR_LOG).map(::File),
            ),
        )
    }
}

/** Every log file, oldest first, streamed line-by-line and redacted into one text file handed to [shareImage]. */
internal suspend fun exportLog(chooserTitle: String): Boolean {
    val bytes =
        withContext(Dispatchers.IO) {
            runCatching {
                buildString {
                    appendLine("SimpMusic ${VersionManager.getVersionName()} · ${getPlatform().osName()}")
                    for (name in listOf(Logger.APP_LOG, Logger.ERROR_LOG)) {
                        appendLine()
                        appendLine("===== $name.log =====")
                        AppLogCapture
                            .logFiles(name)
                            .map(::File)
                            .filter(File::exists)
                            .forEach { file ->
                                file.bufferedReader().useLines { seq ->
                                    seq.forEach { line -> appendLine(redactSecrets(line)) }
                                }
                            }
                    }
                }.encodeToByteArray()
            }.getOrNull()
        } ?: return false
    val stamp = now()
    val fileName =
        "simpmusic-log-${stamp.year}${stamp.month.number.pad()}${stamp.day.pad()}-" +
            "${stamp.hour.pad()}${stamp.minute.pad()}${stamp.second.pad()}.txt"
    return shareImage(bytes, fileName, chooserTitle, mimeType = "text/plain")
}
