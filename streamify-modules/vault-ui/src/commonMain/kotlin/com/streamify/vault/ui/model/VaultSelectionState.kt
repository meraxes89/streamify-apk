package com.streamify.vault.ui.model

/**
 * Shared selection model for every vault-ui screen (the TeleDrive codebase copies
 * this logic per-screen; we keep exactly one implementation). Pure values only —
 * the ViewModel owns the [kotlinx.coroutines.flow.StateFlow] and the mutations
 * below return new states, so range/anchor behavior is unit-testable without UI.
 */
data class VaultSelectionState(
    val folderIds: Set<String> = emptySet(),
    val fileIds: Set<String> = emptySet(),
    /** Last plain-selected item id; shift-range extends from here. */
    val anchorId: String? = null,
) {
    val count: Int get() = folderIds.size + fileIds.size

    val isActive: Boolean get() = count > 0

    fun isSelected(item: VaultUiItem): Boolean =
        if (item.isFolder) {
            item.id in folderIds
        } else {
            item.id in fileIds
        }

    fun toggled(item: VaultUiItem): VaultSelectionState {
        val (folders, files) =
            if (item.isFolder) {
                (if (item.id in folderIds) folderIds - item.id else folderIds + item.id) to fileIds
            } else {
                folderIds to (if (item.id in fileIds) fileIds - item.id else fileIds + item.id)
            }
        val nowSelected =
            if (item.isFolder) {
                item.id in folders
            } else {
                item.id in files
            }
        return copy(
            folderIds = folders,
            fileIds = files,
            anchorId = if (nowSelected) item.id else anchorId,
        )
    }

    /** Shift-click: union the visible span anchor→target; plain toggle when anchor is off-screen. */
    fun ranged(
        target: VaultUiItem,
        visibleItems: List<VaultUiItem>,
    ): VaultSelectionState {
        val anchorIndex = visibleItems.indexOfFirst { it.id == anchorId }
        val targetIndex = visibleItems.indexOfFirst { it.id == target.id }
        if (anchorIndex < 0 || targetIndex < 0) {
            return toggled(target)
        }
        val from = minOf(anchorIndex, targetIndex)
        val to = maxOf(anchorIndex, targetIndex)
        val range = visibleItems.subList(from, to + 1)
        return copy(
            folderIds = folderIds + range.filter { it.isFolder }.map { it.id },
            fileIds = fileIds + range.filter { !it.isFolder }.map { it.id },
        )
    }

    fun selectedAll(items: List<VaultUiItem>): VaultSelectionState =
        copy(
            folderIds = items.filter { it.isFolder }.map { it.id }.toSet(),
            fileIds = items.filter { !it.isFolder }.map { it.id }.toSet(),
            anchorId = items.firstOrNull()?.id,
        )

    fun cleared(): VaultSelectionState = VaultSelectionState()

    /**
     * Drops ids no longer present in [items] (and a stale anchor). Applied on
     * every catalog emission so bulk actions can never target phantom ids a
     * search/category/folder change filtered out of view.
     */
    fun prunedTo(items: List<VaultUiItem>): VaultSelectionState {
        if (!isActive) return this
        val presentFolders = items.filter { it.isFolder }.map { it.id }.toSet()
        val presentFiles = items.filter { !it.isFolder }.map { it.id }.toSet()
        val keptFolders = folderIds.filterTo(mutableSetOf()) { it in presentFolders }
        val keptFiles = fileIds.filterTo(mutableSetOf()) { it in presentFiles }
        if (keptFolders.size == folderIds.size && keptFiles.size == fileIds.size) return this
        return copy(
            folderIds = keptFolders,
            fileIds = keptFiles,
            anchorId = anchorId?.takeIf { it in keptFolders || it in keptFiles },
        )
    }

    /** Total bytes of selected files present in [items] (folders carry no size in this model). */
    fun selectedBytes(items: List<VaultUiItem>): Long =
        items
            .filter { !it.isFolder && it.id in fileIds }
            .sumOf { it.sizeBytes }
}