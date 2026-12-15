package com.streamify.vault.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.ResolvedVaultInput
import com.streamify.vault.spi.VaultLocalFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID

/**
 * Zero-duplication Android source resolver:
 * - For SAF `content://` URIs, probes `DISPLAY_NAME`/`SIZE`, takes persistable read permission,
 *   and opens [ParcelFileDescriptor] + [FileChannel] slices directly (< 2 MiB RAM, 0 B duplicated).
 * - If an OEM picker rejects persistable grants ([SecurityException]), falls back to streaming
 *   into `vault_upload_spool/` after verifying `freeDiskBytes > sizeBytes * 1.15`.
 */
class AndroidRandomAccessSource(
    private val context: Context,
    private val fileStore: VaultLocalFileStore,
) : PlatformRandomAccessSource {
    override val isSupported: Boolean = true

    override suspend fun resolveAndPrepare(source: VaultInputSource): Result<ResolvedVaultInput> =
        withContext(Dispatchers.IO) {
            val handle = source.platformHandle
            if (!handle.startsWith("content://")) {
                val localPath = if (handle.startsWith("file://")) Uri.parse(handle).path ?: handle else handle
                if (!fileStore.exists(localPath)) {
                    return@withContext Result.failure(VaultError.Network("Source file not found: $localPath"))
                }
                val size = source.sizeBytes?.takeIf { it >= 0L } ?: fileStore.fileSize(localPath)
                val name = source.displayName?.takeIf { it.isNotBlank() } ?: fileStore.fileName(localPath)
                return@withContext Result.success(
                    ResolvedVaultInput(
                        platformHandle = localPath,
                        displayName = name,
                        mimeType = source.mimeType,
                        sizeBytes = size,
                        isSpooled = false,
                    ),
                )
            }

            val uri = Uri.parse(handle)
            val resolver = context.contentResolver
            val probed = queryContentMeta(uri)
            val resolvedName =
                source.displayName?.takeIf { it.isNotBlank() }
                    ?: probed.first?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?: "vault_upload_${UUID.randomUUID().toString().take(8)}"
            val resolvedMime = source.mimeType ?: resolver.getType(uri)
            val resolvedSize =
                source.sizeBytes?.takeIf { it >= 0L }
                    ?: probed.second
                    ?: probeFdSize(uri)
                    ?: -1L

            val persistableGranted =
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    true
                } catch (_: SecurityException) {
                    false
                } catch (_: UnsupportedOperationException) {
                    false
                }

            if (persistableGranted) {
                return@withContext Result.success(
                    ResolvedVaultInput(
                        platformHandle = handle,
                        displayName = resolvedName,
                        mimeType = resolvedMime,
                        sizeBytes = resolvedSize.coerceAtLeast(0L),
                        isSpooled = false,
                    ),
                )
            }

            // Transient OEM URI fallback: check freeSpace > fileSize * 1.15, then stream once into vault_upload_spool/
            val dirs = fileStore.directories()
            val requiredBytes =
                if (resolvedSize > 0L) {
                    (resolvedSize.toDouble() * SPOOL_FREE_SPACE_MULTIPLIER).toLong()
                } else {
                    MIN_UNKNOWN_SIZE_SPOOL_HEADROOM_BYTES
                }
            val freeDisk = fileStore.usableSpaceBytes(dirs.uploadSpoolDir)
            if (freeDisk <= requiredBytes) {
                return@withContext Result.failure(
                    VaultError.InsufficientLocalSpace(
                        "Need at least ${requiredBytes / (1024 * 1024)} MiB free space to stage transient upload",
                    ),
                )
            }

            val safeName = resolvedName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            val spoolPath = fileStore.joinPath(dirs.uploadSpoolDir, "${UUID.randomUUID()}_$safeName")
            return@withContext try {
                val input =
                    resolver.openInputStream(uri)
                        ?: return@withContext Result.failure(VaultError.Network("Cannot open transient URI: $handle"))
                var totalCopied = 0L
                input.use { stream ->
                    fileStore.openSink(spoolPath).use { sink ->
                        val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            sink.write(buffer, 0, read)
                            totalCopied += read
                        }
                        sink.flush()
                    }
                }
                Result.success(
                    ResolvedVaultInput(
                        platformHandle = spoolPath,
                        displayName = resolvedName,
                        mimeType = resolvedMime,
                        sizeBytes = if (resolvedSize >= 0L) resolvedSize else totalCopied,
                        isSpooled = true,
                    ),
                )
            } catch (t: Throwable) {
                fileStore.deleteIfExists(spoolPath)
                Result.failure(VaultError.Network(t.message ?: "Failed to spool transient upload", t))
            }
        }

    override fun exists(platformHandle: String): Boolean {
        if (!platformHandle.startsWith("content://")) {
            return fileStore.exists(platformHandle)
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(platformHandle), "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    override fun fileSize(platformHandle: String): Long {
        if (!platformHandle.startsWith("content://")) {
            return fileStore.fileSize(platformHandle)
        }
        val uri = Uri.parse(platformHandle)
        return queryContentMeta(uri).second ?: probeFdSize(uri) ?: 0L
    }

    override fun openRangeSource(
        platformHandle: String,
        offset: Long,
        byteCount: Long,
    ): BufferedSource {
        if (!platformHandle.startsWith("content://")) {
            return fileStore.openRangeSource(platformHandle, offset, byteCount)
        }
        val uri = Uri.parse(platformHandle)
        val pfd =
            context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw VaultError.Network("Cannot open content URI descriptor: $platformHandle")
        return ParcelFdRangeSource(pfd, offset, byteCount).buffer()
    }

    override fun cleanupIfSpooled(platformHandle: String) {
        val spoolDir = fileStore.directories().uploadSpoolDir
        if (platformHandle.startsWith(spoolDir)) {
            fileStore.deleteIfExists(platformHandle)
        }
    }

    private fun queryContentMeta(uri: Uri): Pair<String?, Long?> =
        runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null to null
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                    name to size
                } ?: (null to null)
        }.getOrDefault(null to null)

    private fun probeFdSize(uri: Uri): Long? =
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                pfd.statSize.takeIf { it >= 0L }
            }
        }.getOrNull()

    private class ParcelFdRangeSource(
        private val pfd: ParcelFileDescriptor,
        private val startOffset: Long,
        private val maxBytes: Long,
    ) : Source {
        private val fis = FileInputStream(pfd.fileDescriptor)
        private val channel: FileChannel = fis.channel
        private var currentOffset = startOffset
        private var readSoFar = 0L

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            val remaining = maxBytes - readSoFar
            if (remaining <= 0L) return -1L
            val toRead = minOf(byteCount, remaining, MAX_SLICE_READ_BYTES.toLong()).toInt()
            val scratch = ByteArray(toRead)
            val byteBuf = ByteBuffer.wrap(scratch)
            val n = channel.read(byteBuf, currentOffset)
            if (n <= 0) return -1L
            sink.write(scratch, 0, n)
            currentOffset += n
            readSoFar += n
            return n.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            runCatching { channel.close() }
            runCatching { fis.close() }
            runCatching { pfd.close() }
        }
    }

    private companion object {
        const val SPOOL_FREE_SPACE_MULTIPLIER = 1.15
        const val MIN_UNKNOWN_SIZE_SPOOL_HEADROOM_BYTES = 16L * 1024L * 1024L
        const val STREAM_COPY_BUFFER_BYTES = 64 * 1024
        const val MAX_SLICE_READ_BYTES = 256 * 1024
    }
}