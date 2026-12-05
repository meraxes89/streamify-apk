package com.streamify.sdui

import com.maxrave.domain.manager.DataStoreManager
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.ports.SduiStoragePort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * [SduiStoragePort] backed by [DataStoreManager] with an in-memory fallback when no manager
 * is injected (e.g., unit tests). Maintains per-scope and blob key indexes so [clear] and
 * [clearBlobs] cleanly remove persisted entries across all targets.
 */
class DataStoreSduiStorageAdapter(
    private val dataStoreManager: DataStoreManager? = null,
) : SduiStoragePort {
    private val mutex = Mutex()
    private val memory = mutableMapOf<String, String>()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(scope: SduiStateScope, key: String): String? = mutex.withLock {
        readRawLocked(scopedStorageKey(scope, key))
    }

    override suspend fun write(scope: SduiStateScope, key: String, value: String) {
        require(value.encodeToByteArray().size <= MAX_SCOPED_VALUE_BYTES) {
            "SDUI scoped value for '$key' exceeds $MAX_SCOPED_VALUE_BYTES bytes"
        }
        mutex.withLock {
            val storageKey = scopedStorageKey(scope, key)
            writeRawLocked(storageKey, value)
            updateIndexLocked(scopeIndexKey(scope)) { it + key }
        }
    }

    override suspend fun delete(scope: SduiStateScope, key: String) {
        mutex.withLock {
            deleteRawLocked(scopedStorageKey(scope, key))
            updateIndexLocked(scopeIndexKey(scope)) { it - key }
        }
    }

    override suspend fun clear(scope: SduiStateScope) {
        mutex.withLock {
            val indexKey = scopeIndexKey(scope)
            val keys = readIndexLocked(indexKey)
            for (key in keys) {
                deleteRawLocked(scopedStorageKey(scope, key))
            }
            deleteRawLocked(indexKey)
        }
    }

    override suspend fun readBlob(key: String): String? = mutex.withLock {
        readRawLocked(blobStorageKey(key))
    }

    override suspend fun writeBlob(key: String, value: String) {
        require(value.encodeToByteArray().size <= MAX_BLOB_VALUE_BYTES) {
            "SDUI blob '$key' exceeds $MAX_BLOB_VALUE_BYTES bytes"
        }
        mutex.withLock {
            writeRawLocked(blobStorageKey(key), value)
            updateIndexLocked(BLOB_INDEX_KEY) { it + key }
        }
    }

    override suspend fun deleteBlob(key: String) {
        mutex.withLock {
            deleteRawLocked(blobStorageKey(key))
            updateIndexLocked(BLOB_INDEX_KEY) { it - key }
        }
    }

    override suspend fun clearBlobs(prefix: String) {
        mutex.withLock {
            val keys = readIndexLocked(BLOB_INDEX_KEY)
            val remaining = mutableSetOf<String>()
            for (key in keys) {
                if (key.startsWith(prefix)) {
                    deleteRawLocked(blobStorageKey(key))
                } else {
                    remaining += key
                }
            }
            writeIndexLocked(BLOB_INDEX_KEY, remaining)
        }
    }

    private suspend fun readRawLocked(storageKey: String): String? {
        val raw = dataStoreManager?.getString(storageKey)?.first() ?: memory[storageKey]
        return raw?.takeIf { it.isNotEmpty() }
    }

    private suspend fun writeRawLocked(storageKey: String, value: String) {
        if (dataStoreManager != null) {
            dataStoreManager.putString(storageKey, value)
        } else {
            memory[storageKey] = value
        }
    }

    private suspend fun deleteRawLocked(storageKey: String) {
        if (dataStoreManager != null) {
            dataStoreManager.putString(storageKey, "")
        } else {
            memory.remove(storageKey)
        }
    }

    private suspend fun readIndexLocked(indexKey: String): Set<String> {
        val raw = readRawLocked(indexKey) ?: return emptySet()
        return runCatching { json.decodeFromString<Set<String>>(raw) }.getOrDefault(emptySet())
    }

    private suspend fun writeIndexLocked(indexKey: String, keys: Set<String>) {
        if (keys.isEmpty()) {
            deleteRawLocked(indexKey)
        } else {
            writeRawLocked(indexKey, json.encodeToString(keys))
        }
    }

    private suspend inline fun updateIndexLocked(
        indexKey: String,
        transform: (Set<String>) -> Set<String>,
    ) {
        val current = readIndexLocked(indexKey)
        val updated = transform(current)
        if (updated != current) {
            writeIndexLocked(indexKey, updated)
        }
    }

    private companion object {
        const val BLOB_INDEX_KEY = "sdui_v1_blob_index"
        const val MAX_SCOPED_VALUE_BYTES = 64 * 1024
        const val MAX_BLOB_VALUE_BYTES = 512 * 1024

        fun scopedStorageKey(scope: SduiStateScope, key: String): String =
            "sdui_v1_${scope.name.lowercase()}_$key"

        fun scopeIndexKey(scope: SduiStateScope): String =
            "sdui_v1_index_${scope.name.lowercase()}"

        fun blobStorageKey(key: String): String = "sdui_v1_blob_$key"
    }
}
