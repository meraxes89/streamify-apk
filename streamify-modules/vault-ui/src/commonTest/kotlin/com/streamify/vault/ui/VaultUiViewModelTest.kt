package com.streamify.vault.ui

import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.fake.FakeVaultUiRepository
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultUiViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initialStateLoadsFilesSectionQuotaAndSyncLabel() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)

            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isLoading)
            assertEquals(VaultUiSection.FILES, state.section)
            assertTrue(state.items.isNotEmpty())
            assertTrue(state.items.first().isFolder)
            assertEquals(100_000_000_000L, state.quota?.totalBytes)
            assertEquals("Synced 12:58", state.syncLabel)
            vm.onCleared()
        }

    @Test
    fun selectSectionSwapsItems() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            vm.selectSection(VaultUiSection.STARRED)
            advanceUntilIdle()

            val items = vm.uiState.value.items
            assertEquals(VaultUiSection.STARRED, vm.uiState.value.section)
            assertEquals(listOf("file-beach"), items.map { it.id })
            assertTrue(items.single().isStarred)
            vm.onCleared()
        }

    @Test
    fun toggleStarredDelegatesAndUpdatesState() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            val beach =
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
            vm.toggleStarred(beach)
            advanceUntilIdle()

            assertEquals(listOf(Triple("file-beach", false, false)), repo.setStarredCalls)
            assertFalse(
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
                    .isStarred,
            )
            vm.onCleared()
        }

    @Test
    fun searchAndCategoryFilterItems() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            vm.setSearchText("beach")
            advanceUntilIdle()
            val beachIds =
                vm.uiState.value.items
                    .map { it.id }
            assertEquals(listOf("file-beach"), beachIds)

            vm.setSearchText("")
            vm.setCategory(com.streamify.vault.api.MediaCategory.VIDEO)
            advanceUntilIdle()
            val videoIds =
                vm.uiState.value.items
                    .map { it.id }
                    .toSet()
            assertEquals(
                setOf("folder-trip", "file-beach", "file-road"),
                videoIds,
            )
            vm.onCleared()
        }

    @Test
    fun gridModeZoomAndFolderNavigation() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isGridMode)
            vm.toggleGridMode()
            assertFalse(vm.uiState.value.isGridMode)

            assertEquals(2, vm.uiState.value.zoomIndex)
            vm.zoomIn()
            assertEquals(3, vm.uiState.value.zoomIndex)
            repeat(5) { vm.zoomIn() }
            assertEquals(4, vm.uiState.value.zoomIndex)
            repeat(9) { vm.zoomOut() }
            assertEquals(0, vm.uiState.value.zoomIndex)

            val folder =
                vm.uiState.value.items
                    .single { it.isFolder }
            vm.openFolder(folder)
            advanceUntilIdle()
            assertEquals("folder-trip", vm.uiState.value.folderId)
            assertEquals("Trip 2026", vm.uiState.value.folderName)

            vm.navigateToRoot()
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.folderId)
            assertEquals(null, vm.uiState.value.folderName)
            vm.onCleared()
        }

    @Test
    fun selectionTogglesRangesAndClearsOnSectionChange() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            val beach =
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
            val road =
                vm.uiState.value.items
                    .single { it.id == "file-road" }

            vm.toggleSelection(beach)
            var selection = vm.uiState.value.selection
            assertEquals(setOf("file-beach"), selection.fileIds)
            assertEquals("file-beach", selection.anchorId)

            vm.selectRangeTo(road)
            selection = vm.uiState.value.selection
            assertEquals(setOf("file-beach", "file-road"), selection.fileIds)

            vm.selectSection(VaultUiSection.RECENT)
            advanceUntilIdle()
            selection = vm.uiState.value.selection
            assertTrue(selection.fileIds.isEmpty())

            vm.toggleSelection(road)
            vm.clearSelection()
            selection = vm.uiState.value.selection
            assertTrue(selection.fileIds.isEmpty())
            assertEquals(null, selection.anchorId)
            vm.onCleared()
        }

    @Test
    fun eachSectionLoadsItsItems() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            fun ids(): List<String> =
                vm.uiState.value.items
                    .map { it.id }

            vm.selectSection(VaultUiSection.RECENT)
            advanceUntilIdle()
            // RECENT keeps engine (recency) order — the user sort applies in FILES only.
            assertEquals(listOf("file-song", "file-beach", "file-road", "file-notes"), ids())

            vm.selectSection(VaultUiSection.OFFLINE_READY)
            advanceUntilIdle()
            assertEquals(listOf("file-road", "file-song"), ids())

            vm.selectSection(VaultUiSection.TRASH)
            advanceUntilIdle()
            assertEquals(listOf("file-old"), ids())
            val trashed =
                vm.uiState.value.items
                    .single()
            assertTrue(trashed.isTrashed)
            vm.onCleared()
        }

    @Test
    fun sortReordersItems() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            vm.setSort(VaultUiSort.SIZE_DESC)
            advanceUntilIdle()

            // Folders-first is a stable partition over the sort in every
            // section (production adapter parity): the folder leads, then
            // the largest file.
            val first =
                vm.uiState.value.items
                    .first()
            assertTrue(first.isFolder)
            assertEquals(
                "file-archive",
                vm.uiState.value.items[1]
                    .id,
            )
            vm.onCleared()
        }

    @Test
    fun transfersLoadAndControlsDelegate() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            assertEquals(3, vm.uiState.value.transfers.size)

            vm.setScreen(VaultUiScreen.TRANSFERS)
            assertEquals(VaultUiScreen.TRANSFERS, vm.uiState.value.screen)

            vm.pauseTransfer("t-upload")
            advanceUntilIdle()
            assertEquals(listOf("pause:t-upload"), repo.transferControlCalls)
            val paused =
                vm.uiState.value.transfers
                    .single { it.transferId == "t-upload" }
            assertEquals(com.streamify.vault.ui.model.VaultUiTransferStatus.PAUSED, paused.status)
            vm.onCleared()
        }

    @Test
    fun droppedFilesImportIntoCurrentFolder() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            val folder =
                vm.uiState.value.items
                    .single { it.isFolder }
            vm.openFolder(folder)
            advanceUntilIdle()

            val sources = listOf(VaultInputSource(platformHandle = "/tmp/dropped.bin"))
            vm.importDroppedSources(sources)
            advanceUntilIdle()

            assertEquals(listOf<Pair<List<VaultInputSource>, String?>>(sources to "folder-trip"), repo.importedSources)
            vm.onCleared()
        }

    @Test
    fun railCollapsedToggles() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)

            assertFalse(vm.uiState.value.railCollapsed)
            vm.toggleRailCollapsed()
            assertTrue(vm.uiState.value.railCollapsed)
            vm.setRailCollapsed(false)
            assertFalse(vm.uiState.value.railCollapsed)
            vm.onCleared()
        }

    @Test
    fun searchAndCategoryChangesClearSelection() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()

            val beach =
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
            vm.toggleSelection(beach)
            assertEquals(setOf("file-beach"), vm.uiState.value.selection.fileIds)

            // Phantom-id guard: typing a search must drop the selection at once.
            vm.setSearchText("beach")
            assertTrue(
                vm.uiState.value.selection.fileIds
                    .isEmpty(),
            )
            advanceUntilIdle()
            assertEquals(
                listOf("file-beach"),
                vm.uiState.value.items
                    .map { it.id },
            )

            vm.toggleSelection(
                vm.uiState.value.items
                    .single(),
            )
            vm.setCategory(com.streamify.vault.api.MediaCategory.AUDIO)
            assertTrue(
                vm.uiState.value.selection.fileIds
                    .isEmpty(),
            )
            vm.onCleared()
        }

    @Test
    fun openFolderClearsSearchAndForcesFilesSection() =
        runTest(testDispatcher) {
            val vm = VaultUiViewModel(FakeVaultUiRepository(), testDispatcher)
            advanceUntilIdle()
            val trip =
                vm.uiState.value.items
                    .single { it.isFolder }

            vm.selectSection(VaultUiSection.STARRED)
            advanceUntilIdle()
            vm.setSearchText("beach")
            advanceUntilIdle()

            vm.openFolder(trip)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(VaultUiSection.FILES, state.section)
            assertEquals("", state.searchText)
            assertEquals(null, state.category)
            assertEquals("folder-trip", state.folderId)
            assertEquals(1, state.folderPath.size)
            vm.onCleared()
        }

    @Test
    fun lockClearsBrowseStateAndUnlockReloads() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.items
                    .isNotEmpty(),
            )

            repo.unlockStateFlow.value = VaultUnlockState.LOCKED
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isLocked)
            assertTrue(
                vm.uiState.value.items
                    .isEmpty(),
            )

            repo.unlockStateFlow.value = VaultUnlockState.UNLOCKED
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isLocked)
            assertTrue(
                vm.uiState.value.items
                    .isNotEmpty(),
            )
            vm.onCleared()
        }

    @Test
    fun bulkGuardDropsConcurrentSecondCall() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            val beach =
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
            vm.toggleSelection(beach)

            vm.starSelection()
            // Second call lands while the first is queued in flight: dropped.
            vm.starSelection()
            advanceUntilIdle()

            assertEquals(1, repo.setStarredCalls.size)
            assertFalse(vm.uiState.value.bulkInFlight)
            vm.onCleared()
        }

    @Test
    fun downloadFolderIsNoop() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            val folder =
                vm.uiState.value.items
                    .single { it.isFolder }
            vm.downloadItem(folder)
            advanceUntilIdle()

            assertTrue(repo.downloadCalls.isEmpty())
            vm.onCleared()
        }

    @Test
    fun createRenameAndEmptyTrashDelegate() =
        runTest(testDispatcher) {
            val repo = FakeVaultUiRepository()
            val vm = VaultUiViewModel(repo, testDispatcher)
            advanceUntilIdle()

            val folder =
                vm.uiState.value.items
                    .single { it.isFolder }
            vm.openFolder(folder)
            advanceUntilIdle()

            vm.createFolder("  Inner  ")
            advanceUntilIdle()
            assertEquals(listOf<Pair<String, String?>>("Inner" to "folder-trip"), repo.createdFolderCalls)

            val beach =
                vm.uiState.value.items
                    .single { it.id == "file-beach" }
            vm.renameItem(beach, "renamed.mp4")
            advanceUntilIdle()
            assertEquals(listOf(Triple("file-beach", false, "renamed.mp4")), repo.renamedCalls)

            vm.emptyTrash()
            advanceUntilIdle()
            assertEquals(1, repo.emptyTrashCalls)
            vm.onCleared()
        }
}