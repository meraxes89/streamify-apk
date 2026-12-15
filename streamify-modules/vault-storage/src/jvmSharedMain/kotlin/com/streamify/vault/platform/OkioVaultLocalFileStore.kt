package com.streamify.vault.platform

import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultStorageDirectories
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.FileHandle
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * Okio `FileSystem.SYSTEM` implementation shared by `androidMain` and `jvmMain`.
 */
class OkioVaultLocalFileStore(
    baseRootDir: String,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : VaultLocalFileStore {
    override val isSupported: Boolean = true

    private val dirs =
        VaultStorageDirectories(
            thumbsDir = joinPath(baseRootDir, "thumbs"),
            offlineDir = joinPath(baseRootDir, "offline"),
            previewsDir = joinPath(baseRootDir, "previews"),
            stagingDir = joinPath(baseRootDir, "staging"),
            uploadSpoolDir = joinPath(baseRootDir, "vault_upload_spool"),
        )

    override fun directories(): VaultStorageDirectories {
        ensureDir(dirs.thumbsDir)
        ensureDir(dirs.offlineDir)
        ensureDir(dirs.previewsDir)
        ensureDir(dirs.stagingDir)
        ensureDir(dirs.uploadSpoolDir)
        return dirs
    }

    override fun exists(path: String): Boolean = fileSystem.exists(path.toPath())

    override fun fileSize(path: String): Long = fileSystem.metadata(path.toPath()).size ?: 0L

    override fun fileName(path: String): String = path.toPath().name

    override fun usableSpaceBytes(dirPath: String): Long =
        runCatching {
            val file = java.io.File(dirPath)
            file.mkdirs()
            file.usableSpace.takeIf { it > 0L } ?: Long.MAX_VALUE
        }.getOrDefault(Long.MAX_VALUE)

    override fun readAllBytes(path: String): ByteArray = fileSystem.source(path.toPath()).buffer().use { it.readByteArray() }

    override fun writeBytes(
        path: String,
        bytes: ByteArray,
    ) {
        val okioPath = path.toPath()
        okioPath.parent?.let { fileSystem.createDirectories(it) }
        fileSystem.sink(okioPath).buffer().use { it.write(bytes) }
    }

    override fun openRangeSource(
        path: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource {
        val handle = fileSystem.openReadOnly(path.toPath())
        return BoundedFileHandleSource(handle, offset, byteCount).buffer()
    }

    override fun openSink(path: String): BufferedSink {
        val okioPath = path.toPath()
        okioPath.parent?.let { fileSystem.createDirectories(it) }
        return fileSystem.sink(okioPath).buffer()
    }

    override fun atomicMove(
        sourcePath: String,
        targetPath: String,
    ) {
        val src = sourcePath.toPath()
        val dst = targetPath.toPath()
        dst.parent?.let { fileSystem.createDirectories(it) }
        fileSystem.atomicMove(src, dst)
    }

    override fun deleteIfExists(path: String) {
        fileSystem.delete(path.toPath(), mustExist = false)
    }

    override fun purgeDirectory(dirPath: String) {
        val dir = dirPath.toPath()
        if (!fileSystem.exists(dir)) return
        fileSystem.list(dir).forEach { child ->
            runCatching { fileSystem.deleteRecursively(child, mustExist = false) }
        }
    }

    override fun ensureDir(dirPath: String) {
        fileSystem.createDirectories(dirPath.toPath())
    }

    override fun joinPath(
        parent: String,
        child: String,
    ): String {
        val cleanParent = parent.trimEnd('/', '\\')
        val cleanChild = child.trimStart('/', '\\')
        return "$cleanParent/$cleanChild"
    }

    private class BoundedFileHandleSource(
        private val handle: FileHandle,
        startOffset: Long,
        private val maxBytes: Long,
    ) : Source {
        private val delegate = handle.source(fileOffset = startOffset)
        private var readSoFar = 0L

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            val remaining = maxBytes - readSoFar
            if (remaining <= 0L) return -1L
            val toRead = minOf(byteCount, remaining)
            val n = delegate.read(sink, toRead)
            if (n > 0L) {
                readSoFar += n
            }
            return n
        }

        override fun timeout(): Timeout = delegate.timeout()

        override fun close() {
            runCatching { delegate.close() }
            handle.close()
        }
    }
}