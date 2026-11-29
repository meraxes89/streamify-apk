package com.streamify.brain.adapter

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android [BrainSegmentWriter] over plain files under `filesDir/home-brain/`: one JSON line per
 * append in `<segment>/<segment>.log` plus a compacted `snapshot.json`. Replaces the old
 * full-blob JSON rewrites into the shared DataStore preferences file on every track impression.
 */
actual fun createPlatformBrainSegmentWriter(): BrainSegmentWriter =
    AndroidBrainSegmentWriter()

class AndroidBrainSegmentWriter(
    private val rootProvider: () -> File = { AndroidBrainSegmentWriter.defaultRoot() },
) : BrainSegmentWriter {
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
                tmp.writeText(json)
                if (!tmp.renameTo(snap)) {
                    snap.writeText(json)
                    tmp.delete()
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

    private fun dirFor(segment: String): File = File(rootProvider(), segment).apply { mkdirs() }

    companion object {
        @Volatile
        private var appContext: Context? = null

        /** Called once from [com.maxrave.simpmusic.SimpMusicApplication] before Koin resolves brain adapters. */
        fun install(context: Context) {
            appContext = context.applicationContext
        }

        internal fun defaultRoot(): File {
            val ctx = appContext
            val base = ctx?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
            return File(base, "home-brain")
        }
    }
}
