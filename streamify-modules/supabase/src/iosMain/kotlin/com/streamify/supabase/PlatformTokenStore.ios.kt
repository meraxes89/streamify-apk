package com.streamify.supabase

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.refTo
import kotlinx.cinterop.usePinned
import kotlinx.serialization.json.Json
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.getBytes
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual object PlatformTokenStore {
    private const val LEGACY_USER_DEFAULTS_KEY = "streamify_stored_auth_session_v2"
    private const val FILE_NAME = "streamify_auth_session.json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun sessionFilePath(): String? {
        val baseDir = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory,
            NSUserDomainMask,
            true,
        ).firstOrNull() as? String ?: return null
        val dir = "$baseDir/Streamify"
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = dir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
        return "$dir/$FILE_NAME"
    }

    actual fun init(context: Any?) {
        // Application Support / Data Protection requires no context.
    }

    actual fun load(): StoredAuthSession? {
        val path = sessionFilePath()
        if (path != null) {
            val data = NSData.dataWithContentsOfFile(path)
            if (data != null && data.length.toInt() > 0) {
                val bytes = ByteArray(data.length.toInt())
                data.getBytes(bytes.refTo(0), data.length)
                val decoded = runCatching { json.decodeFromString<StoredAuthSession>(bytes.decodeToString()) }.getOrNull()
                if (decoded != null) return decoded
            }
        }
        // Migrate legacy NSUserDefaults session into Data-Protection-encrypted Application Support file
        val legacyRaw = NSUserDefaults.standardUserDefaults.stringForKey(LEGACY_USER_DEFAULTS_KEY) ?: return null
        val migrated = runCatching { json.decodeFromString<StoredAuthSession>(legacyRaw) }.getOrNull() ?: return null
        save(migrated)
        return migrated
    }

    actual fun save(session: StoredAuthSession) {
        runCatching {
            val path = sessionFilePath() ?: return
            val bytes = json.encodeToString(StoredAuthSession.serializer(), session).encodeToByteArray()
            val nsData = bytes.usePinned { pinned ->
                NSData.dataWithBytes(pinned.addressOf(0), bytes.size.toULong())
            }
            nsData.writeToFile(
                path = path,
                options = NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication,
                error = null,
            )
            NSURL.fileURLWithPath(path).setResourceValue(
                value = true,
                forKey = NSURLIsExcludedFromBackupKey,
                error = null,
            )
            NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_USER_DEFAULTS_KEY)
        }
    }

    actual fun clear() {
        runCatching {
            sessionFilePath()?.let { path ->
                NSFileManager.defaultManager.removeItemAtPath(path, error = null)
            }
            NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_USER_DEFAULTS_KEY)
        }
    }
}
