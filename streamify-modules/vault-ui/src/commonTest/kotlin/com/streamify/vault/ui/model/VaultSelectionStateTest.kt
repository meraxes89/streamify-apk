package com.streamify.vault.ui.model

import com.streamify.vault.api.MediaCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VaultSelectionStateTest {
    private fun file(id: String) = VaultUiItem(id, "$id.mp4", false, MediaCategory.VIDEO, sizeBytes = 10L)

    private fun folder(id: String) = VaultUiItem(id, id, true, MediaCategory.OTHER, sizeBytes = 0L)

    @Test
    fun toggleAddsRemovesAndSetsAnchorOnlyWhenSelecting() {
        val a = file("a")

        val selected = VaultSelectionState().toggled(a)
        assertEquals(setOf("a"), selected.fileIds)
        assertEquals("a", selected.anchorId)
        assertTrue(selected.isActive)
        assertTrue(selected.isSelected(a))

        val unselected = selected.toggled(a)
        assertTrue(unselected.fileIds.isEmpty())
        assertFalse(unselected.isActive)
        // Anchor survives deselect (matches old UI: next shift-click still ranges from it).
        assertEquals("a", unselected.anchorId)
    }

    @Test
    fun rangeUnionsSpanBothDirections() {
        val items = listOf(file("a"), file("b"), folder("f"), file("c"))

        val forward = VaultSelectionState().toggled(items[0]).ranged(items[3], items)
        assertEquals(setOf("a", "b", "c"), forward.fileIds)
        assertEquals(setOf("f"), forward.folderIds)

        val backward = VaultSelectionState().toggled(items[3]).ranged(items[0], items)
        assertEquals(setOf("a", "b", "c"), backward.fileIds)
        assertEquals("c", backward.anchorId)
    }

    @Test
    fun rangeFallsBackToToggleWithoutVisibleAnchor() {
        val items = listOf(file("a"), file("b"))

        val result = VaultSelectionState(anchorId = "missing").ranged(items[1], items)

        assertEquals(setOf("b"), result.fileIds)
    }

    @Test
    fun selectAllAndClearResetAnchor() {
        val items = listOf(file("a"), folder("f"))

        val all = VaultSelectionState().selectedAll(items)
        assertEquals(setOf("f"), all.folderIds)
        assertEquals(setOf("a"), all.fileIds)
        assertEquals("a", all.anchorId)

        val cleared = all.cleared()
        assertFalse(cleared.isActive)
        assertEquals(null, cleared.anchorId)
    }

    @Test
    fun clickRoutingCoversModifiers() {
        assertEquals(VaultClickAction.INSPECT_OR_OPEN, vaultClickAction(selectionActive = false, shiftHeld = false, ctrlHeld = false))
        assertEquals(VaultClickAction.INSPECT_OR_OPEN, vaultClickAction(selectionActive = false, shiftHeld = true, ctrlHeld = false))
        assertEquals(VaultClickAction.TOGGLE_SELECTION, vaultClickAction(selectionActive = false, shiftHeld = false, ctrlHeld = true))
        assertEquals(VaultClickAction.TOGGLE_SELECTION, vaultClickAction(selectionActive = true, shiftHeld = false, ctrlHeld = false))
        assertEquals(VaultClickAction.RANGE_SELECT, vaultClickAction(selectionActive = true, shiftHeld = true, ctrlHeld = false))
        assertEquals(VaultClickAction.RANGE_SELECT, vaultClickAction(selectionActive = true, shiftHeld = true, ctrlHeld = true))
    }

    @Test
    fun selectedBytesSumsSelectedFilesOnly() {
        val items = listOf(file("a"), file("b"), folder("f"))
        val state = VaultSelectionState().toggled(items[0]).toggled(items[2])

        assertEquals(10L, state.selectedBytes(items))
    }

    @Test
    fun prunedToDropsVanishedIdsAndStaleAnchor() {
        val items = listOf(file("a"), folder("f"))
        val state =
            VaultSelectionState(
                folderIds = setOf("f", "gone-folder"),
                fileIds = setOf("a", "gone-file"),
                anchorId = "gone-file",
            )

        val pruned = state.prunedTo(items)

        assertEquals(setOf("f"), pruned.folderIds)
        assertEquals(setOf("a"), pruned.fileIds)
        assertEquals(null, pruned.anchorId)
    }
}