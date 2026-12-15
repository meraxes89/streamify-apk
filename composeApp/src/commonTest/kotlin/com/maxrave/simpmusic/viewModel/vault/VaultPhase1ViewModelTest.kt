package com.maxrave.simpmusic.viewModel.vault

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.maxrave.simpmusic.ui.navigation.AppScreenPolicies
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.screen.vault.VaultPreviewKind
import com.maxrave.simpmusic.ui.screen.vault.classifyVaultPreviewKind
import com.maxrave.simpmusic.ui.screen.vault.formatVaultBytes
import com.maxrave.simpmusic.ui.screen.vault.formatVaultDate
import com.maxrave.simpmusic.ui.screen.vault.highlightVaultMatch
import com.maxrave.simpmusic.ui.screen.vault.parseVaultColorHex
import com.maxrave.simpmusic.ui.screen.vault.relativeVaultAge
import com.maxrave.simpmusic.ui.screen.vault.summarizeTransfers
import com.maxrave.simpmusic.ui.screen.vault.vaultFolderIconTint
import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.RestoreOutcome
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.api.VaultLockEvent
import com.streamify.vault.api.VaultQuotaBreakdown
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultPhase1ViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        VaultUiFeatureFlags.updateFlags(
            uiEntryEnabled = true,
            glassChromeEnabled = true,
            thumbHydrationEnabled = true,
        )
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        VaultUiFeatureFlags.updateFlags(
            uiEntryEnabled = true,
            glassChromeEnabled = true,
            thumbHydrationEnabled = true,
        )
    }

    private class FakeVaultApi : VaultApi {
        val unlockFlow = MutableStateFlow(VaultUnlockState.NOT_INITIALIZED)
        val autoLockFlow = MutableStateFlow(VaultAutoLockPolicy.FIVE_MINUTES)
        val lockEventsFlow = MutableSharedFlow<VaultLockEvent>(extraBufferCapacity = 8)
        val hydratedBatches = mutableListOf<List<String>>()
        val closedPreviewIds = mutableListOf<String>()
        var evictResult: Result<Int> = Result.success(1)
        var restoreResult: Result<List<RestoreOutcome>> = Result.success(emptyList())
        var syncResult: Result<Unit> = Result.success(Unit)
        var moveResult: Result<Unit> = Result.success(Unit)
        var exportResult: Result<Unit> = Result.success(Unit)
        val exportedFiles = mutableListOf<Pair<String, String>>()
        val movedBatches = mutableListOf<Triple<List<String>, List<String>, String?>>()
        var folderItems: List<VaultItem> = emptyList()
        val searchQueries = mutableListOf<String>()
        var setupThrows = false

        override fun capabilities() =
            VaultCapabilities(
                supported = true,
                features = VaultFeature.entries.toSet(),
            )

        override val autoLockTimeout: StateFlow<VaultAutoLockPolicy> = autoLockFlow.asStateFlow()
        override val lockEvents: SharedFlow<VaultLockEvent> = lockEventsFlow.asSharedFlow()

        override fun observeUnlockState(): StateFlow<VaultUnlockState> = unlockFlow

        override suspend fun setAutoLockPolicy(policy: VaultAutoLockPolicy) {
            autoLockFlow.value = policy
        }

        override fun notifyAppBackgrounded() = Unit

        override fun notifyAppForegrounded() = Unit

        override suspend fun hasCachedDeviceCredential(): Boolean = true

        override suspend fun unlockWithDeviceCredential(): Result<Unit> {
            unlockFlow.value = VaultUnlockState.UNLOCKED
            return Result.success(Unit)
        }

        override suspend fun setupVaultPassphrase(passphrase: String): Result<String> {
            if (setupThrows) throw RuntimeException("keystore exploded")
            unlockFlow.value = VaultUnlockState.UNLOCKED
            return Result.success("word1 word2 word3 word4")
        }

        override suspend fun unlockVault(passphrase: String): Result<Unit> {
            unlockFlow.value = VaultUnlockState.UNLOCKED
            return Result.success(Unit)
        }

        override suspend fun unlockWithRecoveryKey(recoveryPhrase: String): Result<Unit> {
            unlockFlow.value = VaultUnlockState.UNLOCKED
            return Result.success(Unit)
        }

        override suspend fun lockVault() {
            unlockFlow.value = VaultUnlockState.LOCKED
        }

        override fun observeFolder(
            folderId: String?,
            sort: VaultSort,
        ): Flow<List<VaultItem>> = flowOf(folderItems)

        override fun observeRecent(limit: Int): Flow<List<VaultFile>> = flowOf(emptyList())

        override fun observeStarred(): Flow<List<VaultItem>> = flowOf(emptyList())

        override fun observeTrash(): Flow<List<VaultItem>> = flowOf(emptyList())

        override fun search(
            query: String,
            category: MediaCategory?,
        ): Flow<List<VaultFile>> {
            searchQueries += query
            return flowOf(emptyList())
        }

        override fun observeQuota(): Flow<VaultQuotaBreakdown> = flowOf(VaultQuotaBreakdown(0L, 0L, 0L, 1000L, 0))

        override fun observeFolderQuotaBreakdown(folderId: String?): Flow<VaultQuotaSnapshot> = flowOf(VaultQuotaSnapshot(folderId = folderId))

        override suspend fun createFolder(
            parentId: String?,
            name: String,
            colorHex: String?,
        ): Result<VaultFolder> =
            Result.success(
                VaultFolder("f1", parentId, name, colorHex, createdAtEpochMs = 1L, updatedAtEpochMs = 1L),
            )

        override suspend fun renameItem(
            id: String,
            isFolder: Boolean,
            newName: String,
        ) = Result.success(Unit)

        override suspend fun moveItems(
            folderIds: List<String>,
            fileIds: List<String>,
            targetFolderId: String?,
        ): Result<Unit> {
            movedBatches += Triple(folderIds, fileIds, targetFolderId)
            return moveResult
        }

        override suspend fun setStarred(
            id: String,
            isFolder: Boolean,
            starred: Boolean,
        ) = Result.success(Unit)

        override suspend fun moveToTrash(
            folderIds: List<String>,
            fileIds: List<String>,
        ) = Result.success(Unit)

        override suspend fun restoreFromTrash(
            folderIds: List<String>,
            fileIds: List<String>,
        ): Result<List<RestoreOutcome>> = restoreResult

        override suspend fun emptyTrash(): Result<Long> = Result.success(0L)

        override suspend fun enqueueSourceUploads(
            sources: List<VaultInputSource>,
            targetFolderId: String?,
        ) = Result.success(emptyList<String>())

        override suspend fun enqueueDownloads(fileIds: List<String>) = Result.success(emptyList<String>())

        override suspend fun evictOfflineCopy(fileIds: List<String>): Result<Int> = evictResult

        override suspend fun exportFile(
            fileId: String,
            destination: String,
        ): Result<Unit> {
            exportedFiles += fileId to destination
            return exportResult
        }

        override suspend fun pauseTransfer(transferId: String) = Unit

        override suspend fun resumeTransfer(transferId: String) = Unit

        override suspend fun cancelTransfer(transferId: String) = Unit

        override fun observeTransfers(): Flow<List<TransferState>> = flowOf(emptyList())

        override suspend fun hydrateThumbnails(fileIds: List<String>): Result<Unit> {
            hydratedBatches += fileIds
            return Result.success(Unit)
        }

        override suspend fun prepareInlinePreview(fileId: String): Result<InlinePreviewHandle> =
            Result.success(InlinePreviewHandle(fileId, "image/png", "/tmp/$fileId.preview"))

        override suspend fun closePreview(fileId: String) {
            closedPreviewIds += fileId
        }

        override suspend fun acquirePlaybackLease(fileId: String) = Unit

        override suspend fun releasePlaybackLease(fileId: String) = Unit

        override fun observeSyncStatus(): Flow<VaultSyncStatus> = flowOf(VaultSyncStatus.Idle)

        override suspend fun triggerSync() = syncResult
    }

    @Test
    fun gateViewModelValidatesPassphraseSetupAndRecoveryConfirmation() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultGateViewModel(api)

            vm.setupPassphrase("short")
            assertTrue(vm.errorMessage.value?.contains("8") == true)

            vm.setupPassphrase("correct-horse-battery")
            advanceUntilIdle()
            assertEquals("word1 word2 word3 word4", vm.recoveryPhraseToConfirm.value)
            assertEquals(VaultUnlockState.UNLOCKED, api.observeUnlockState().first())

            vm.confirmRecoverySaved()
            assertNull(vm.recoveryPhraseToConfirm.value)
        }

    @Test
    fun passphraseStrengthAndRecoverySpotCheckBehaveDeterministically() =
        runTest(testDispatcher) {
            assertEquals(PassphraseStrength.TOO_SHORT, VaultGateViewModel.evaluatePassphraseStrength("abc"))
            assertEquals(PassphraseStrength.WEAK, VaultGateViewModel.evaluatePassphraseStrength("abcdefgh"))
            assertEquals(PassphraseStrength.FAIR, VaultGateViewModel.evaluatePassphraseStrength("Abcdefgh1"))
            assertEquals(PassphraseStrength.STRONG, VaultGateViewModel.evaluatePassphraseStrength("Abcdefghijkl1"))
            assertEquals(PassphraseStrength.VERY_STRONG, VaultGateViewModel.evaluatePassphraseStrength("Correct-Horse-99!"))

            val api = FakeVaultApi()
            val vm = VaultGateViewModel(api)
            vm.setupPassphrase("Correct-Horse-99!")
            advanceUntilIdle()

            assertFalse(vm.verifyAndConfirmRecovery(0, "wrong", 3, "word4"))
            assertTrue(vm.errorMessage.value?.contains("does not match") == true)
            assertTrue(vm.verifyAndConfirmRecovery(0, "WORD1", 3, "word4"))
            assertNull(vm.recoveryPhraseToConfirm.value)
            assertNull(vm.errorMessage.value)

            vm.unlockWithDeviceCredential()
            advanceUntilIdle()
            assertEquals(VaultUnlockState.UNLOCKED, api.observeUnlockState().first())
        }

    @Test
    fun workspaceViewModelDebouncesAndCapsThumbnailHydrationAndFormatsRestoreToasts() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)
            val messages = mutableListOf<String>()
            val msgJob = launch { vm.statusMessages.collect { messages += it } }

            // Fast scroll cancels stale batch; settled batch caps at 24 IDs
            vm.onVisibleFileIdsSettled(listOf("stale-1", "stale-2"))
            advanceTimeBy(60L)
            val thirtyIds = (1..30).map { "file-$it" }
            vm.onVisibleFileIdsSettled(thirtyIds)
            advanceTimeBy(130L)
            advanceUntilIdle()

            assertEquals(1, api.hydratedBatches.size)
            assertEquals(24, api.hydratedBatches.single().size)

            // Disabled flag suppresses hydration
            VaultUiFeatureFlags.updateFlags(thumbHydrationEnabled = false)
            vm.onVisibleFileIdsSettled(listOf("file-99"))
            advanceTimeBy(150L)
            advanceUntilIdle()
            assertEquals(1, api.hydratedBatches.size)

            // RehomedToRoot toast
            api.restoreResult =
                Result.success(
                    listOf(
                        RestoreOutcome.RehomedToRoot(
                            itemId = "f1",
                            isFolder = false,
                            originalPath = "Season 1/episode1.mkv",
                            finalPath = "episode1.mkv",
                            finalName = "episode1.mkv",
                        ),
                    ),
                )
            vm.restoreFromTrash(emptyList(), listOf("f1"))
            advanceUntilIdle()
            assertEquals("Restored to Vault Home as episode1.mkv", messages.last())

            // ResourceInUse eviction failure toast
            api.evictResult = Result.failure(VaultError.ResourceInUse("Open in player"))
            vm.evictOfflineCopy(listOf("f1"))
            advanceUntilIdle()
            assertEquals("Open in player", messages.last())

            msgJob.cancel()
        }

    @Test
    fun workspaceSyncFailureSurfacesAsPersistentStatusMessage() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)

            // Success leaves no message behind.
            vm.triggerSync()
            advanceUntilIdle()
            assertNull(vm.lastStatusMessage.value)

            // Failure is surfaced (not discarded) and persists until the UI clears it,
            // so it survives not being collected in the moment it was emitted.
            api.syncResult = Result.failure(VaultError.Network("offline"))
            vm.triggerSync()
            advanceUntilIdle()
            assertEquals("offline", vm.lastStatusMessage.value)

            vm.clearStatusMessage()
            assertNull(vm.lastStatusMessage.value)
        }

    @Test
    fun workspaceExportDelegatesToApiAndReportsStatus() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)
            val file =
                VaultFile(
                    fileId = "file-1",
                    folderId = null,
                    name = "notes.zip",
                    sizeBytes = 10L,
                    mimeType = "application/zip",
                    mediaCategory = MediaCategory.ARCHIVE,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )

            vm.exportFile(file, "content://dest/notes.zip")
            advanceUntilIdle()
            assertEquals(listOf("file-1" to "content://dest/notes.zip"), api.exportedFiles)
            assertEquals("Exported notes.zip", vm.lastStatusMessage.value)

            api.exportResult = Result.failure(VaultError.Network("disk full"))
            vm.exportFile(file, "content://dest/notes.zip")
            advanceUntilIdle()
            assertEquals("disk full", vm.lastStatusMessage.value)
        }

    @Test
    fun workspaceItemsAndQuotaStartNullWhileLoading() =
        runTest(testDispatcher) {
            val vm = VaultWorkspaceViewModel(FakeVaultApi())

            // Null (not empty/zero) is the loading signal the UI skeletons against (#642).
            assertNull(vm.items.value)
            assertNull(vm.quotaSnapshot.value)

            val itemsJob = launch { vm.items.collect { } }
            val quotaJob = launch { vm.quotaSnapshot.collect { } }
            advanceUntilIdle()
            assertEquals(emptyList(), vm.items.value)
            assertNotNull(vm.quotaSnapshot.value)
            itemsJob.cancel()
            quotaJob.cancel()
        }

    @Test
    fun workspaceMoveSelectionDelegatesAndClearsOnSuccess() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)
            val folder = VaultFolder("f-a", null, "Movies", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L)
            val file =
                VaultFile(
                    fileId = "file-1",
                    folderId = null,
                    name = "clip.mp4",
                    sizeBytes = 10L,
                    mimeType = "video/mp4",
                    mediaCategory = MediaCategory.VIDEO,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    state = VaultItemState.ACTIVE,
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )

            vm.toggleSelection(VaultItem.Folder(folder))
            vm.toggleSelection(VaultItem.File(file))
            vm.moveSelectionTo("target-folder")
            advanceUntilIdle()

            assertEquals(
                listOf(Triple<List<String>, List<String>, String?>(listOf("f-a"), listOf("file-1"), "target-folder")),
                api.movedBatches,
            )
            assertTrue(vm.selectedFolderIds.value.isEmpty())
            assertTrue(vm.selectedFileIds.value.isEmpty())

            // Failure keeps the selection so the user can retry, and surfaces the error.
            api.moveResult = Result.failure(VaultError.NameConflict("Name taken"))
            vm.toggleSelection(VaultItem.File(file))
            vm.moveSelectionTo(null)
            advanceUntilIdle()
            assertEquals(setOf("file-1"), vm.selectedFileIds.value)
            assertEquals("Name taken", vm.lastStatusMessage.value)
        }

    @Test
    fun workspaceSelectionClearsOnCategoryChangeRestoreAndEmptyTrash() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)
            val folder = VaultFolder("f-a", null, "Movies", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L)
            val file =
                VaultFile(
                    fileId = "file-1",
                    folderId = null,
                    name = "clip.mp4",
                    sizeBytes = 10L,
                    mimeType = "video/mp4",
                    mediaCategory = MediaCategory.VIDEO,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    state = VaultItemState.ACTIVE,
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )

            // Category chips stay visible during selection; switching must not strand phantom ids.
            vm.toggleSelection(VaultItem.File(file))
            vm.setCategory(MediaCategory.AUDIO)
            assertTrue(vm.selectedFileIds.value.isEmpty())

            // Successful restore clears (previously the bar survived with a stale count).
            vm.toggleSelection(VaultItem.File(file))
            vm.restoreFromTrash(emptyList(), listOf("file-1"))
            advanceUntilIdle()
            assertTrue(vm.selectedFileIds.value.isEmpty())

            vm.toggleSelection(VaultItem.Folder(folder))
            vm.emptyTrash()
            advanceUntilIdle()
            assertTrue(vm.selectedFolderIds.value.isEmpty())
        }

    @Test
    fun workspaceSelectAllVisibleSelectsFoldersAndFiles() =
        runTest(testDispatcher) {
            val vm = VaultWorkspaceViewModel(FakeVaultApi())
            val folder = VaultFolder("f-a", null, "Movies", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L)
            val file =
                VaultFile(
                    fileId = "file-1",
                    folderId = null,
                    name = "clip.mp4",
                    sizeBytes = 10L,
                    mimeType = "video/mp4",
                    mediaCategory = MediaCategory.VIDEO,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    state = VaultItemState.ACTIVE,
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )

            vm.selectAllVisible(listOf(VaultItem.Folder(folder), VaultItem.File(file)))

            assertEquals(setOf("f-a"), vm.selectedFolderIds.value)
            assertEquals(setOf("file-1"), vm.selectedFileIds.value)
        }

    @Test
    fun workspaceSelectRangeUsesAnchorAndFallsBackToToggle() =
        runTest(testDispatcher) {
            val vm = VaultWorkspaceViewModel(FakeVaultApi())

            fun file(id: String) =
                VaultFile(
                    fileId = id,
                    folderId = null,
                    name = "$id.mp4",
                    sizeBytes = 10L,
                    mimeType = "video/mp4",
                    mediaCategory = MediaCategory.VIDEO,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )

            val a = VaultItem.File(file("a"))
            val b = VaultItem.File(file("b"))
            val c = VaultItem.File(file("c"))
            val folder = VaultItem.Folder(VaultFolder("f-1", null, "Docs", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
            val items = listOf(a, b, folder, c)

            // No anchor yet: range selection falls back to a plain toggle of the target.
            vm.selectRange(c, items)
            assertEquals(setOf("c"), vm.selectedFileIds.value)

            // Plain toggle sets the anchor; shift-range to c selects the whole span.
            vm.clearSelection()
            vm.toggleSelection(a)
            vm.selectRange(c, items)
            assertEquals(setOf("a", "b", "c"), vm.selectedFileIds.value)
            assertEquals(setOf("f-1"), vm.selectedFolderIds.value)

            // Anchor is unchanged by ranging: a shorter backwards range unions in.
            vm.selectRange(b, items)
            assertEquals(setOf("a", "b", "c"), vm.selectedFileIds.value)
        }

    @Test
    fun workspaceFoldersInReturnsOnlyFolders() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val folder = VaultFolder("f-a", null, "Movies", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L)
            val file =
                VaultFile(
                    fileId = "file-1",
                    folderId = null,
                    name = "clip.mp4",
                    sizeBytes = 10L,
                    mimeType = "video/mp4",
                    mediaCategory = MediaCategory.VIDEO,
                    chunkCount = 1,
                    blake3Hex = "abc123",
                    state = VaultItemState.ACTIVE,
                    createdAtEpochMs = 1L,
                    updatedAtEpochMs = 1L,
                )
            api.folderItems = listOf(VaultItem.Folder(folder), VaultItem.File(file))

            val vm = VaultWorkspaceViewModel(api)
            assertEquals(listOf(folder), vm.foldersIn(null).first())
        }

    @Test
    fun spotCheckIndicesAreDistinctAndInRange() {
        // Deterministic seeds: every seed must yield two distinct in-range indices (#642).
        for (seed in 0..50) {
            val (a, b) = VaultGateViewModel.pickSpotCheckIndices(24, kotlin.random.Random(seed))
            assertTrue(a in 0..23, "index A out of range for seed $seed: $a")
            assertTrue(b in 0..23, "index B out of range for seed $seed: $b")
            assertTrue(a != b, "indices collided for seed $seed: $a")
        }
        assertEquals(0 to 0, VaultGateViewModel.pickSpotCheckIndices(1))
        assertEquals(0 to 0, VaultGateViewModel.pickSpotCheckIndices(0))
    }

    @Test
    fun workspaceSearchIsDebounced() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)
            val itemsJob = launch { vm.items.collect { } }

            advanceTimeBy(100L)
            assertTrue(api.searchQueries.isEmpty())

            // Keystrokes inside the 200 ms window must never reach the catalog.
            vm.setSearchQuery("a")
            advanceTimeBy(100L)
            vm.setSearchQuery("ab")
            advanceTimeBy(199L)
            assertTrue(api.searchQueries.isEmpty())

            advanceTimeBy(1L)
            advanceUntilIdle()
            assertEquals(listOf("ab"), api.searchQueries.filter { it.isNotEmpty() })
            itemsJob.cancel()
        }

    @Test
    fun gateBusyResetsWhenApiThrows() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            api.setupThrows = true
            val vm = VaultGateViewModel(api)

            vm.setupPassphrase("correct horse battery staple")
            advanceUntilIdle()

            // finally{} resets busy even when the API throws instead of returning failure,
            // and the exception is surfaced as an error instead of crashing the scope.
            assertFalse(vm.isBusy.value)
            assertEquals("keystore exploded", vm.errorMessage.value)
        }

    @Test
    fun previewStaleCloseDoesNotKillFreshLease() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultPreviewViewModel(api)

            vm.openPreview("doc-1")
            advanceUntilIdle()
            assertEquals("doc-1", vm.previewHandle.value?.fileId)

            // Switch files, then a late close for the previous file arrives (double-dispose).
            vm.openPreview("doc-2")
            advanceUntilIdle()
            vm.closePreview("doc-1")
            advanceUntilIdle()

            assertEquals("doc-2", vm.previewHandle.value?.fileId)
            assertTrue(api.closedPreviewIds.isEmpty())

            vm.closePreview("doc-2")
            advanceUntilIdle()
            assertNull(vm.previewHandle.value)
            assertEquals(listOf("doc-2"), api.closedPreviewIds)
        }

    @Test
    fun vaultFormattersDateAgeHighlightAndTint() {
        val noonUtc = Instant.parse("2026-03-12T12:00:00Z").toEpochMilliseconds()
        assertEquals("12 Mar 2026", formatVaultDate(noonUtc, TimeZone.UTC))

        val now = Instant.parse("2026-03-15T12:00:00Z").toEpochMilliseconds()
        assertEquals("today", relativeVaultAge(now, now))
        assertEquals("1d ago", relativeVaultAge(now - 86_400_000L, now))
        assertEquals("12d ago", relativeVaultAge(now - 12 * 86_400_000L, now))

        val highlighted = highlightVaultMatch("Holiday Photo.jpg", "photo")
        assertEquals("Holiday Photo.jpg", highlighted.text)
        assertEquals(1, highlighted.spanStyles.size)
        assertEquals(8, highlighted.spanStyles.single().start)
        assertEquals(13, highlighted.spanStyles.single().end)
        assertTrue(highlightVaultMatch("plain", "zzz").spanStyles.isEmpty())
        assertTrue(highlightVaultMatch("plain", "").spanStyles.isEmpty())

        // Pale yellow darkens, near-black lightens, mid-luminance blue is untouched (#642).
        assertTrue(vaultFolderIconTint("#FBBC04", Color.White).luminance() < Color(0xFFFBBC04).luminance())
        assertTrue(vaultFolderIconTint("#111111", Color.White).luminance() > Color(0xFF111111).luminance())
        assertEquals(Color(0xFF4F86F7), vaultFolderIconTint("#4F86F7", Color.White))
    }

    @Test
    fun previewViewModelOpensAndClosesLeaseCleanly() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultPreviewViewModel(api)

            vm.openPreview("doc-1")
            advanceUntilIdle()
            assertEquals("image/png", vm.previewHandle.value?.mimeType)

            vm.closePreview("doc-1")
            advanceUntilIdle()
            assertNull(vm.previewHandle.value)
            assertEquals(listOf("doc-1"), api.closedPreviewIds)
        }

    @Test
    fun screenPoliciesMapVaultRoutesCorrectly() {
        val gatePolicy = AppScreenPolicies.routes[AppScreenPolicies.routeKey<VaultGateDestination>()]!!
        assertFalse(gatePolicy.chrome.showNavBar)
        assertFalse(gatePolicy.chrome.showMiniPlayer)
        assertFalse(gatePolicy.chrome.showRailOnExpanded)

        val previewPolicy = AppScreenPolicies.routes[AppScreenPolicies.routeKey<VaultPreviewDestination>()]!!
        assertFalse(previewPolicy.chrome.showNavBar)
        assertFalse(previewPolicy.chrome.showMiniPlayer)

        val workspacePolicy = AppScreenPolicies.routes[AppScreenPolicies.routeKey<VaultWorkspaceDestination>()]!!
        assertFalse(workspacePolicy.chrome.showNavBar)
        assertTrue(workspacePolicy.chrome.showMiniPlayer)
        assertTrue(workspacePolicy.chrome.showRailOnExpanded)

        val settingsPolicy = AppScreenPolicies.routes[AppScreenPolicies.routeKey<VaultStorageSettingsDestination>()]!!
        assertTrue(settingsPolicy.chrome.showMiniPlayer)
        assertTrue(settingsPolicy.chrome.showRailOnExpanded)
    }

    @Test
    fun workspaceBreadcrumbsSelectionAndFormattersWorkCleanly() =
        runTest(testDispatcher) {
            val api = FakeVaultApi()
            val vm = VaultWorkspaceViewModel(api)

            val folderA = VaultFolder("f-a", null, "Movies", "#4F86F7", createdAtEpochMs = 1L, updatedAtEpochMs = 1L)
            val folderB = VaultFolder("f-b", "f-a", "Sci-Fi", null, createdAtEpochMs = 1L, updatedAtEpochMs = 1L)

            vm.openFolder(folderA)
            vm.openFolder(folderB)
            assertEquals(listOf("My Vault", "Movies", "Sci-Fi"), vm.breadcrumbs.value.map { it.label })
            assertEquals("f-b", vm.currentFolderId.value)

            vm.navigateToBreadcrumb("f-a")
            assertEquals(listOf("My Vault", "Movies"), vm.breadcrumbs.value.map { it.label })
            assertEquals("f-a", vm.currentFolderId.value)

            vm.toggleGridMode()
            assertFalse(vm.isGridMode.value)

            vm.toggleSelection(VaultItem.Folder(folderA))
            assertEquals(setOf("f-a"), vm.selectedFolderIds.value)
            vm.clearSelection()
            assertTrue(vm.selectedFolderIds.value.isEmpty())

            assertEquals("512 B", formatVaultBytes(512L))
            assertEquals("2 KB", formatVaultBytes(2_048L))
            assertEquals("1.5 MB", formatVaultBytes(1_572_864L))
            assertEquals("1.00 GB", formatVaultBytes(1_073_741_824L))
            assertEquals(
                androidx.compose.ui.graphics
                    .Color(0xFF4F86F7),
                parseVaultColorHex("#4F86F7", androidx.compose.ui.graphics.Color.Black),
            )
        }

    @Test
    fun transferSummaryAggregatesActiveAndFailedStatesCleanly() {
        assertNull(summarizeTransfers(emptyList()))

        val completedOnly =
            listOf(
                TransferState(
                    transferId = "t1",
                    fileId = "f1",
                    fileName = "done.zip",
                    direction = TransferDirection.UPLOAD,
                    status = TransferStatus.COMPLETED,
                    bytesTransferred = 1_000L,
                    totalBytes = 1_000L,
                    completedChunks = 1,
                    totalChunks = 1,
                ),
            )
        assertNull(summarizeTransfers(completedOnly))

        val runningMultiChunk =
            listOf(
                TransferState(
                    transferId = "t2",
                    fileId = "f2",
                    fileName = "movie.mkv",
                    direction = TransferDirection.UPLOAD,
                    status = TransferStatus.RUNNING,
                    bytesTransferred = 134_217_728L,
                    totalBytes = 536_870_912L,
                    completedChunks = 2,
                    totalChunks = 8,
                ),
            )
        val summary = summarizeTransfers(runningMultiChunk)!!
        assertEquals(1, summary.activeCount)
        assertEquals(0, summary.failedCount)
        assertEquals("Uploading · Chunk 2/8", summary.headline)
        assertTrue(summary.overallProgress in 0.24f..0.26f)
    }

    @Test
    fun classifyVaultPreviewKindMapsMimeTypesCorrectly() {
        assertEquals(VaultPreviewKind.IMAGE, classifyVaultPreviewKind("image/webp"))
        assertEquals(VaultPreviewKind.PDF, classifyVaultPreviewKind("application/pdf"))
        assertEquals(VaultPreviewKind.TEXT, classifyVaultPreviewKind("text/markdown"))
        assertEquals(VaultPreviewKind.TEXT, classifyVaultPreviewKind("application/json"))
        assertEquals(VaultPreviewKind.OTHER, classifyVaultPreviewKind("application/zip"))
    }
}