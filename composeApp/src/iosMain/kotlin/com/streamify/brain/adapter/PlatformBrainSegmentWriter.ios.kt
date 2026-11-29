package com.streamify.brain.adapter

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSURL
import platform.Foundation.dataUsingEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * iOS [BrainSegmentWriter] over files in the app's Documents directory
 * (`Documents/home-brain/<segment>/`): append log (one JSON line per append, via
 * [NSFileHandle.seekToEndOfFile]) plus a compacted snapshot written atomically. Uses only
 * Foundation APIs — no desktop SQLite / java.* — keeping 4-target KMP parity intact.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun createPlatformBrainSegmentWriter(): BrainSegmentWriter = IosBrainSegmentWriter()

@OptIn(ExperimentalForeignApi::class)
class IosBrainSegmentWriter : BrainSegmentWriter {
    private val mutex = Mutex()

    private fun dirUrl(segment: String): NSURL {
        val docs = NSFileManager.defaultManager.URLForDirectory(
            directory = NSDocumentDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )!!
        val dir = docs.URLByAppendingPathComponent("home-brain")!!
            .URLByAppendingPathComponent(segment)!!
        NSFileManager.defaultManager.createDirectoryAtURL(
            url = dir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
        return dir
    }

    private fun logPath(segment: String): String =
        dirUrl(segment).URLByAppendingPathComponent("$segment.log")!!.path!!

    private fun snapshotPath(segment: String): String =
        dirUrl(segment).URLByAppendingPathComponent("snapshot.json")!!.path!!

    private fun text(path: String): String? {
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
        return runCatching {
            NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    override suspend fun appendLine(segment: String, line: String): Long = withContext(Dispatchers.Default) {
        mutex.withLock {
            val path = logPath(segment)
            if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
                writeUtf8("$line\n", path)
            } else {
                val handle = NSFileHandle.fileHandleForWritingAtPath(path)
                checkNotNull(handle) { "cannot open $path for writing" }
                try {
                    handle.seekToEndOfFile()
                    handle.writeData(("$line\n").nsData())
                } finally {
                    handle.closeFile()
                }
            }
            (text(path) ?: "").count { it == '\n' }.toLong()
        }
    }

    override suspend fun writeSnapshot(segment: String, json: String) = withContext(Dispatchers.Default) {
        mutex.withLock {
            writeUtf8(json, snapshotPath(segment))
        }
    }

    override suspend fun readSnapshot(segment: String): String? = withContext(Dispatchers.Default) {
        mutex.withLock {
            text(snapshotPath(segment))
        }
    }

    override suspend fun readLines(segment: String): List<String> = withContext(Dispatchers.Default) {
        mutex.withLock {
            (text(logPath(segment)) ?: "").split('\n').filter { it.isNotBlank() }
        }
    }

    override suspend fun clearSegment(segment: String): Unit = withContext(Dispatchers.Default) {
        mutex.withLock {
            NSFileManager.defaultManager.removeItemAtPath(logPath(segment), error = null)
            NSFileManager.defaultManager.removeItemAtPath(snapshotPath(segment), error = null)
        }
    }

    override suspend fun truncateLog(segment: String): Unit = withContext(Dispatchers.Default) {
        mutex.withLock {
            NSFileManager.defaultManager.removeItemAtPath(logPath(segment), error = null)
        }
    }

    private fun writeUtf8(content: String, path: String) {
        (content as NSString).writeToFile(
            path = path,
            atomically = true,
            encoding = NSUTF8StringEncoding,
            error = null,
        )
    }

    private fun String.nsData(): NSData =
        (this as NSString).dataUsingEncoding(NSUTF8StringEncoding)!!
}
