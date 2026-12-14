package com.maxrave.simpmusic.viewModel

import com.eygraber.uri.Uri
import com.maxrave.domain.repository.ImportRepository
import com.maxrave.domain.data.model.importdata.ImportResult
import com.maxrave.domain.repository.ImportProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave C: ImportViewModel — the import dialog's state
 * machine: Preparing on entry, the repository's progress relayed verbatim,
 * unreadable file → Error, and dismiss() → idle (null).
 *
 * File reads go through the real JVM `readPickedFile` (File(path)), so the
 * fixtures are real temp files — the same convention as
 * BackupExposureFlushTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = kotlin.io.path.createTempDirectory("import_vm_test").toFile()
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args ->
        handler(method.name, args)
    } as T

    private class ImportScript {
        var lastJson: String? = null
        var lastInvalidFileMessage: String? = null
        var result: Flow<ImportProgress> = flowOf(ImportProgress.Success(result = ImportResult(playlistsCreated = 0, songsImported = 0, skippedEntries = 0)))
    }

    private fun ImportScript.repo(): ImportRepository = Proxy.newProxyInstance(
        ImportRepository::class.java.classLoader,
        arrayOf(ImportRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "import" -> {
                lastJson = args?.get(0) as String
                lastInvalidFileMessage = args?.get(1) as String
                result
            }
            else -> flowOf<Any?>(null)
        }
    } as ImportRepository

    private fun TestScope.awaitImportLeavingPreparing(vm: ImportViewModel) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            val state = vm.importState.value
            if (state != null && state !is ImportProgress.Preparing) return
            Thread.sleep(10)
        }
    }

    @Test
    fun happyImportRelaysProgressAndDone() = runTest(testDispatcher) {
        val file = File(tempDir, "library.json").apply {
            writeText("""{"songs":[],"playlists":[]}""")
        }
        val script = ImportScript().apply {
            result = flow {
                emit(ImportProgress.Importing(processed = 100, total = 300))
                emit(ImportProgress.Importing(processed = 300, total = 300))
                emit(ImportProgress.Success(result = ImportResult(playlistsCreated = 2, songsImported = 300, skippedEntries = 0)))
            }
        }
        val vm = ImportViewModel(script.repo())

        assertEquals(null, vm.importState.value, "importState must start null (idle)")
        vm.import(Uri.parse(file.absolutePath))
        awaitImportLeavingPreparing(vm)
        advanceUntilIdle()

        assertTrue(vm.importState.value is ImportProgress.Success, "the final Success must be the shown state, got ${vm.importState.value}")
        assertEquals("""{"songs":[],"playlists":[]}""", script.lastJson, "the picked file's bytes must reach the repository")
    }

    @Test
    fun missingFileSurfacesErrorAndKeepsItUntilDismissed() = runTest(testDispatcher) {
        // No file is created: readPickedFile throws, import never runs.
        val script = ImportScript()
        val vm = ImportViewModel(script.repo())

        vm.import(Uri.parse(File(tempDir, "nope.json").absolutePath))
        awaitImportLeavingPreparing(vm)
        advanceUntilIdle()

        val state = vm.importState.value
        assertTrue(state is ImportProgress.Error, "an unreadable file must surface ImportProgress.Error, got $state")

        vm.dismiss()
        assertNull(vm.importState.value, "dismiss() must clear the dialog state back to idle")
    }

    @Test
    fun dismissCancelsAnInflightImport() = runTest(testDispatcher) {
        val file = File(tempDir, "slow.json").apply { writeText("{}") }
        val script = ImportScript().apply {
            result = flow {
                emit(ImportProgress.Importing(processed = 1, total = 10_000))
                kotlinx.coroutines.delay(60_000)
                emit(ImportProgress.Success(result = ImportResult(playlistsCreated = 0, songsImported = 10_000, skippedEntries = 0)))
            }
        }
        val vm = ImportViewModel(script.repo())

        vm.import(Uri.parse(file.absolutePath))
        awaitImportLeavingPreparing(vm) // processes the first emission, then parks on delay
        assertEquals(ImportProgress.Importing(1, 10_000), vm.importState.value)

        vm.dismiss()
        advanceUntilIdle()
        assertNull(vm.importState.value, "dismiss() must cancel the inflight import job")
    }
}
