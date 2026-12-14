package com.streamify.vault.data.local

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultQuotaBreakdown
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.data.remote.parseMediaCategory
import com.streamify.vault.data.remote.parseVaultState
import com.streamify.vault.db.Local_files
import com.streamify.vault.db.Local_folders
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.VaultAuthTokenPort
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Local reactive repository reading the SQLDelight + FTS5 catalog mirror.
 * Powers 0 ms offline folder browsing, category/trash views, and FTS5 search.
 */
class VaultCatalogRepositoryImpl(
    private val database: VaultDatabase?,
    private val authTokenPort: VaultAuthTokenPort,
    private val queryDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    fun observeFolder(
        folderId: String?,
        sort: VaultSort = VaultSort.NAME_ASC,
    ): Flow<List<VaultItem>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        val queries = db.vaultDatabaseQueries

        val foldersFlow =
            if (folderId == null) {
                queries.observeRootFolders(userId).asFlow().mapToList(queryDispatcher)
            } else {
                queries.observeChildFolders(userId, folderId).asFlow().mapToList(queryDispatcher)
            }

        val filesFlow =
            if (folderId == null) {
                queries.observeRootFiles(userId).asFlow().mapToList(queryDispatcher)
            } else {
                queries.observeChildFiles(userId, folderId).asFlow().mapToList(queryDispatcher)
            }

        return combine(foldersFlow, filesFlow) { folders, files ->
            val mappedFolders = folders.map { VaultItem.Folder(it.toDomain()) }
            val mappedFiles = files.map { VaultItem.File(it.toDomain()) }
            sortItems(mappedFolders, sort) + sortItems(mappedFiles, sort)
        }
    }

    fun observeRecent(limit: Int = 50): Flow<List<VaultFile>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        return db.vaultDatabaseQueries
            .observeRecentFiles(userId, limit.coerceAtLeast(1).toLong())
            .asFlow()
            .mapToList(queryDispatcher)
            .map { rows -> rows.map { it.toDomain() } }
    }

    fun observeStarred(): Flow<List<VaultItem>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        val queries = db.vaultDatabaseQueries

        val foldersFlow = queries.observeStarredFolders(userId).asFlow().mapToList(queryDispatcher)
        val filesFlow = queries.observeStarredFiles(userId).asFlow().mapToList(queryDispatcher)

        return combine(foldersFlow, filesFlow) { folders, files ->
            folders.map { VaultItem.Folder(it.toDomain()) } + files.map { VaultItem.File(it.toDomain()) }
        }
    }

    fun observeTrash(): Flow<List<VaultItem>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        val queries = db.vaultDatabaseQueries

        val foldersFlow = queries.observeTrashedFolders(userId).asFlow().mapToList(queryDispatcher)
        val filesFlow = queries.observeTrashedFiles(userId).asFlow().mapToList(queryDispatcher)

        return combine(foldersFlow, filesFlow) { folders, files ->
            val trashedFolderIds = folders.map { it.folder_id }.toSet()
            val topFolders =
                folders.filter { row ->
                    val root = row.trash_root_id
                    root == null || root == row.folder_id || root !in trashedFolderIds
                }
            val topFiles =
                files.filter { row ->
                    val root = row.trash_root_id
                    root == null || root !in trashedFolderIds
                }
            topFolders.map { VaultItem.Folder(it.toDomain()) } + topFiles.map { VaultItem.File(it.toDomain()) }
        }
    }

    fun search(
        query: String,
        category: MediaCategory? = null,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): Flow<List<VaultFile>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        val cleanLimit = limit.coerceIn(1, MAX_SEARCH_LIMIT).toLong()
        val queries = db.vaultDatabaseQueries

        if (query.isBlank()) {
            return observeRecent(cleanLimit.toInt()).map { files ->
                if (category == null) files else files.filter { it.mediaCategory == category }
            }
        }

        val ftsExpr = toFts5MatchQuery(query)
        if (ftsExpr != null) {
            val ftsResult =
                runCatching {
                    val sqlQuery =
                        if (category == null) {
                            queries.searchActiveFilesFts(ftsExpr, userId, cleanLimit)
                        } else {
                            queries.searchActiveFilesFtsByCategory(ftsExpr, userId, category.name, cleanLimit)
                        }
                    sqlQuery.asFlow().mapToList(queryDispatcher).map { rows -> rows.map { it.toDomain() } }
                }
            if (ftsResult.isSuccess) {
                return ftsResult.getOrThrow()
            }
        }

        val likePattern = "%${query.trim()}%"
        val fallbackQuery =
            if (category == null) {
                queries.searchActiveFilesLike(userId, likePattern, likePattern, cleanLimit)
            } else {
                queries.searchActiveFilesLikeByCategory(userId, category.name, likePattern, likePattern, cleanLimit)
            }
        return fallbackQuery.asFlow().mapToList(queryDispatcher).map { rows -> rows.map { it.toDomain() } }
    }

    fun observeQuota(): Flow<VaultQuotaBreakdown> {
        val db = database ?: return flowOf(EMPTY_QUOTA)
        val userId = authTokenPort.currentUserId() ?: return flowOf(EMPTY_QUOTA)
        val queries = db.vaultDatabaseQueries

        val quotaFlow = queries.observeQuota(userId).asFlow().mapToOneOrNull(queryDispatcher)
        val categoriesFlow = queries.observeCategoryBytes(userId).asFlow().mapToList(queryDispatcher)

        return combine(quotaFlow, categoriesFlow) { quota, categories ->
            val byCategory =
                categories.associate { row ->
                    parseMediaCategory(row.media_category) to row.total_bytes
                }
            if (quota == null) {
                EMPTY_QUOTA.copy(byCategoryBytes = byCategory)
            } else {
                VaultQuotaBreakdown(
                    usedBytes = quota.used_bytes,
                    inFlightBytes = quota.in_flight_bytes,
                    trashBytes = quota.trash_bytes,
                    quotaBytes = quota.quota_bytes,
                    fileCount = quota.file_count.toInt(),
                    byCategoryBytes = byCategory,
                )
            }
        }
    }

    fun observeFolderQuotaBreakdown(folderId: String? = null): Flow<VaultQuotaSnapshot> {
        val db = database ?: return flowOf(VaultQuotaSnapshot(folderId = folderId))
        val userId = authTokenPort.currentUserId() ?: return flowOf(VaultQuotaSnapshot(folderId = folderId))
        val queries = db.vaultDatabaseQueries

        val quotaFlow = queries.observeQuota(userId).asFlow().mapToOneOrNull(queryDispatcher)
        val offlineFlow = queries.observeOfflineCachedBytes(userId).asFlow().mapToOneOrNull(queryDispatcher)
        val foldersFlow = queries.observeAllUserActiveFolders(userId).asFlow().mapToList(queryDispatcher)
        val filesFlow = queries.observeAllUserActiveFiles(userId).asFlow().mapToList(queryDispatcher)

        return combine(quotaFlow, offlineFlow, foldersFlow, filesFlow) { quota, offlineBytes, folders, files ->
            val scopedFiles =
                if (folderId == null) {
                    files
                } else {
                    val subtreeFolderIds = collectDescendantFolderIds(folderId, folders)
                    files.filter { it.folder_id in subtreeFolderIds }
                }

            val byCategory = mutableMapOf<MediaCategory, Long>()
            var folderActiveBytes = 0L
            for (file in scopedFiles) {
                val category = parseMediaCategory(file.media_category)
                byCategory[category] = (byCategory[category] ?: 0L) + file.size_bytes
                folderActiveBytes += file.size_bytes
            }

            val q = quota
            val usedBytes = q?.used_bytes ?: 0L
            val inFlightBytes = q?.in_flight_bytes ?: 0L
            val trashBytes = q?.trash_bytes ?: 0L
            val quotaBytes = q?.quota_bytes ?: EMPTY_QUOTA.quotaBytes
            val freeBytes = (quotaBytes - usedBytes - inFlightBytes).coerceAtLeast(0L)

            VaultQuotaSnapshot(
                folderId = folderId,
                folderActiveBytes = folderActiveBytes,
                activeByCategoryBytes = byCategory,
                usedBytes = usedBytes,
                inFlightBytes = inFlightBytes,
                trashedBytes = trashBytes,
                freeBytes = freeBytes,
                quotaBytes = quotaBytes,
                fileCount = if (folderId == null) (q?.file_count?.toInt() ?: files.size) else scopedFiles.size,
                offlineCachedBytes = offlineBytes ?: 0L,
            )
        }
    }

    internal fun getFolderSnapshot(folderId: String): VaultFolder? =
        database
            ?.vaultDatabaseQueries
            ?.getFolderById(folderId)
            ?.executeAsOneOrNull()
            ?.toDomain()

    internal fun getFileSnapshot(fileId: String): VaultFile? =
        database
            ?.vaultDatabaseQueries
            ?.getFileById(fileId)
            ?.executeAsOneOrNull()
            ?.toDomain()

    internal fun resolveBreadcrumbPath(
        parentFolderId: String?,
        leafName: String,
    ): String {
        val db = database ?: return leafName
        val segments = ArrayDeque<String>()
        var cursorId = parentFolderId
        val visited = mutableSetOf<String>()
        while (!cursorId.isNullOrBlank() && visited.add(cursorId)) {
            val folder = db.vaultDatabaseQueries.getFolderById(cursorId).executeAsOneOrNull() ?: break
            segments.addFirst(folder.name)
            cursorId = folder.parent_id
        }
        segments.addLast(leafName)
        return segments.joinToString("/")
    }

    internal fun getTrashedLocalPathsSnapshot(): List<Pair<String?, String?>> {
        val db = database ?: return emptyList()
        val userId = authTokenPort.currentUserId() ?: return emptyList()
        return db.vaultDatabaseQueries
            .getTrashedFilesForUserSnapshot(userId)
            .executeAsList()
            .map { row -> row.local_offline_path to row.local_thumb_path }
    }

    internal fun loadAutoLockPolicy(userId: String?): VaultAutoLockPolicy {
        val db = database ?: return VaultAutoLockPolicy.FIVE_MINUTES
        val key = autoLockPrefKey(userId)
        val stored = db.vaultDatabaseQueries.getPreference(key).executeAsOneOrNull() ?: return VaultAutoLockPolicy.FIVE_MINUTES
        return VaultAutoLockPolicy.entries.firstOrNull { it.name == stored } ?: VaultAutoLockPolicy.FIVE_MINUTES
    }

    internal fun saveAutoLockPolicy(
        userId: String?,
        policy: VaultAutoLockPolicy,
    ) {
        val db = database ?: return
        db.vaultDatabaseQueries.upsertPreference(autoLockPrefKey(userId), policy.name)
    }

    private fun autoLockPrefKey(userId: String?): String = if (userId.isNullOrBlank()) "auto_lock_policy_default" else "auto_lock_policy_$userId"

    private fun collectDescendantFolderIds(
        rootFolderId: String,
        folders: List<Local_folders>,
    ): Set<String> {
        val childrenByParent = folders.groupBy { it.parent_id }
        val result = linkedSetOf(rootFolderId)
        val queue = ArrayDeque<String>().apply { add(rootFolderId) }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            childrenByParent[current].orEmpty().forEach { child ->
                if (result.add(child.folder_id)) {
                    queue.addLast(child.folder_id)
                }
            }
        }
        return result
    }

    private fun <T : VaultItem> sortItems(
        items: List<T>,
        sort: VaultSort,
    ): List<T> =
        when (sort) {
            VaultSort.NAME_ASC -> {
                items.sortedBy { it.name.lowercase() }
            }
            VaultSort.NAME_DESC -> {
                items.sortedByDescending { it.name.lowercase() }
            }
            VaultSort.MODIFIED_DESC -> {
                items.sortedWith(
                    compareByDescending<T> { it.updatedAtEpochMs }.thenBy { it.name.lowercase() },
                )
            }

            VaultSort.SIZE_DESC -> {
                items.sortedWith(
                    compareByDescending<T> { (it as? VaultItem.File)?.file?.sizeBytes ?: -1L }
                        .thenBy { it.name.lowercase() },
                )
            }
        }

    companion object {
        private const val DEFAULT_SEARCH_LIMIT = 100
        private const val MAX_SEARCH_LIMIT = 250

        private val EMPTY_QUOTA =
            VaultQuotaBreakdown(
                usedBytes = 0L,
                inFlightBytes = 0L,
                trashBytes = 0L,
                quotaBytes = 107_374_182_400L,
                fileCount = 0,
            )

        /**
         * Converts arbitrary user text (including `.`, `-`, `@`, paths) into a safe
         * SQLite FTS5 prefix expression so punctuation never causes syntax errors.
         */
        internal fun toFts5MatchQuery(rawQuery: String): String? {
            val tokens = mutableListOf<String>()
            val current = StringBuilder()
            for (ch in rawQuery) {
                if (ch.isLetterOrDigit() || ch == '_') {
                    current.append(ch)
                } else if (current.isNotEmpty()) {
                    tokens += current.toString()
                    current.setLength(0)
                }
            }
            if (current.isNotEmpty()) {
                tokens += current.toString()
            }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(separator = " ") { token ->
                val escaped = token.replace("\"", "\"\"")
                "\"$escaped\"*"
            }
        }
    }
}

internal fun Local_folders.toDomain(): VaultFolder =
    VaultFolder(
        folderId = folder_id,
        parentId = parent_id,
        name = name,
        colorHex = color_hex,
        isStarred = is_starred != 0L,
        state = parseVaultState(state),
        trashedAtEpochMs = trashed_at_ms,
        createdAtEpochMs = created_at_ms,
        updatedAtEpochMs = updated_at_ms,
    )

internal fun Local_files.toDomain(): VaultFile =
    VaultFile(
        fileId = file_id,
        folderId = folder_id,
        name = name,
        version = version.toInt(),
        sizeBytes = size_bytes,
        mimeType = mime_type,
        mediaCategory = parseMediaCategory(media_category),
        cryptoVersion = crypto_version.toInt(),
        chunkSize = chunk_size.toInt(),
        chunkCount = chunk_count.toInt(),
        frameSize = frame_size.toInt(),
        blake3Hex = blake3_hex,
        isStarred = is_starred != 0L,
        state = parseVaultState(state),
        hasThumbnail = thumb_asset_id != null && (thumb_stored_size ?: 0L) > 0L,
        localThumbPath = local_thumb_path,
        localOfflinePath = local_offline_path,
        isOfflineCached = is_offline_cached != 0L,
        lastOpenedAtEpochMs = last_opened_at_ms,
        trashedAtEpochMs = trashed_at_ms,
        createdAtEpochMs = created_at_ms,
        updatedAtEpochMs = updated_at_ms,
    )