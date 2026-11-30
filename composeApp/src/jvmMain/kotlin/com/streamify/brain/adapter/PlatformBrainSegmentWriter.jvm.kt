package com.streamify.brain.adapter

import com.maxrave.data.io.getHomeFolderPath
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * JVM [BrainSegmentWriter] over plain files under `~/.simpmusic/home-brain/`: each segment keeps
 * `log` (one JSON line per append) and `snapshot.json` (the compacted whole state). Appends are
 * O(1) file writes instead of re-serializing the full blob into shared DataStore preferences.
 */
actual fun createPlatformBrainSegmentWriter(): BrainSegmentWriter = JvmBrainSegmentWriter()

class JvmBrainSegmentWriter : BrainSegmentWriter {
    private val root: File = File(getHomeFolderPath(listOf(".simpmusic", "home-brain")))
    private val mutex = Mutex()

    override suspend fun appendLine(segment: String, line: String): Long = withContext(Dispatchers.IO) {
        mutex.withLock {
            val logFile = logFileFor(segment)
            logFile.appendText(line + "\n")
            countNonBlankLines(logFile)
        }
    }

    override suspend fun writeSnapshot(segment: String, json: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val snap = snapshotFileFor(segment)
                val tmp = File(snap.parentFile, snap.name + ".tmp")
                try {
                    tmp.writeText(json)
                    try {
                        Files.move(
                            tmp.toPath(),
                            snap.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(
                            tmp.toPath(),
                            snap.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
        }
    }

    override suspend fun readSnapshot(segment: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val snap = snapshotFileFor(segment)
            if (snap.isFile) snap.readText() else null
        }.takeIf { !it.isNullOrBlank() }
    }

    override suspend fun readLines(segment: String): List<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val logFile = logFileFor(segment)
            if (logFile.isFile) logFile.readLines().filter { it.isNotBlank() } else emptyList()
        }
    }

    override suspend fun clearSegment(segment: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                logFileFor(segment).delete()
                snapshotFileFor(segment).delete()
            }
        }
    }

    override suspend fun truncateLog(segment: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                logFileFor(segment).delete()
            }
        }
    }

    private fun countNonBlankLines(file: File): Long {
        if (!file.isFile) return 0L
        var count = 0L
        file.forEachLine { if (it.isNotBlank()) count++ }
        return count
    }

    private fun logFileFor(segment: String): File = File(dirFor(segment), "$segment.log")

    private fun snapshotFileFor(segment: String): File = File(dirFor(segment), "snapshot.json")

    private fun dirFor(segment: String): File = File(root, segment).apply { mkdirs() }
}
