package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.AutoEqEntryEntity
import com.maxrave.domain.data.model.autoeq.AutoEqCurve
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AutoEqRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.lang.reflect.Proxy

/**
 * AutoEqViewModel state machine (#619): debounce-free search wiring, the
 * onOpen cache-first flow (cached list shown at once, DOWNLOADING while the
 * first download runs, UNAVAILABLE when it fails with nothing cached), and
 * the apply() write order — preamp *before* bands, then the label+curve pair,
 * exactly once — with the cached-path mark moving after a first pick.
 *
 * DataStoreManager is a 229-member interface the app has one real
 * implementation of; a dynamic proxy stubs every member with the JVM's
 * default answer (null / false / 0), and the handful of members this
 * ViewModel actually calls are intercepted and recorded below.
 *
 * Runs on the desktop test lane (`:composeApp:jvmTest`) like the other
 * ViewModel suites that need JVM-only tools (see BackupExposureFlushTest).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoEqViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Records every equalizer write the ViewModel issues, in order. */
    private class EqualizerWrites {
        val log = mutableListOf<String>()
        var preamp: Float? = null
        var bands: List<Float>? = null
        var profile: String? = null
    }

    /** A scripted AutoEqRepository: what the picker reads. */
    private class FakeAutoEqRepository(
        var entries: List<AutoEqEntryEntity> = emptyList(),
        var cachedCount: Int = 0,
        var refreshReturns: Boolean = false,
        var curve: AutoEqCurve? = null,
    ) : AutoEqRepository {
        val searches = mutableListOf<String>()
        override suspend fun search(query: String, limit: Int): List<AutoEqEntryEntity> {
            searches += query
            return entries.filter { it.name.contains(query, ignoreCase = true) }
        }

        override suspend fun cachedCount(): Int = cachedCount

        override suspend fun refreshIndex(force: Boolean): Boolean {
            if (refreshSuspendsMs != null) delay(refreshSuspendsMs!!)
            return refreshReturns
        }

        /** When set, refreshIndex suspends this long (virtual time). */
        var refreshSuspendsMs: Long? = null

        override suspend fun cachedCurvePaths(): Set<String> =
            entries.filter { it.path in cachedPaths }.map { it.path }.toSet()

        var cachedPaths: MutableSet<String> = mutableSetOf()

        /** Loading a curve persists it, the way the real repository's `autoeq_curve` table does. */
        override suspend fun loadCurve(entry: AutoEqEntryEntity): AutoEqCurve? {
            curve ?: return null
            cachedPaths += entry.path
            return curve
        }
    }

    private fun entry(
        path: String,
        name: String,
    ) = AutoEqEntryEntity(path = path, name = name, source = "AutoEq", rig = null)

    private fun dataStore(writes: EqualizerWrites): DataStoreManager =
        Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "setEqualizerPreamp" -> {
                    writes.preamp = args[0] as Float
                    writes.log += "preamp:${args[0]}"
                    null
                }
                "setEqualizerBands" -> {
                    @Suppress("UNCHECKED_CAST")
                    writes.bands = args[0] as List<Float>
                    writes.log += "bands"
                    null
                }
                "setEqualizerAutoEqProfile" -> {
                    writes.profile = args[0] as String
                    @Suppress("UNCHECKED_CAST")
                    writes.log += "profile:${args[0]}:${(args[1] as List<Float>).joinToString(",")}"
                    null
                }
                else -> {
                    // Every other member: the JVM default for its return type.
                    when (method.returnType.name) {
                        "boolean" -> false
                        "int" -> 0
                        "long" -> 0L
                        "float" -> 0f
                        "double" -> 0.0
                        "java.util.List", "java.util.Set" -> java.util.Collections.emptyList<Any>()
                        "kotlinx.coroutines.flow.Flow" -> MutableStateFlow("")
                        else -> null
                    }
                }
            }
        } as DataStoreManager

    private fun viewModel(
        repo: FakeAutoEqRepository,
        writes: EqualizerWrites,
    ): AutoEqViewModel = AutoEqViewModel(
        autoEqRepository = repo,
        dataStoreManager = dataStore(writes),
    )

    @Test
    fun onQueryChangeSearchesWithTheNewTermAfterTheDebounce() = runTest(testDispatcher) {
        val repo =
            FakeAutoEqRepository(
                entries = listOf(entry("hd650", "Sennheiser HD 650"), entry("dt1990", "Beyerdynamic DT 1990")),
            )
        val vm = viewModel(repo, EqualizerWrites())
        advanceUntilIdle()

        vm.onQueryChange("hd")
        advanceUntilIdle()
        assertEquals("hd", repo.searches.last())
        assertEquals(1, vm.results.value.size, "search must filter by name")
        assertEquals("Sennheiser HD 650", vm.results.value.single().name)

        vm.onQueryChange("dt")
        advanceUntilIdle()
        assertEquals("dt", repo.searches.last())
        assertEquals("Beyerdynamic DT 1990", vm.results.value.single().name)
    }

    @Test
    fun onOpenWithNoCacheRunsDownloadingThenUnavailableWhenTheIndexCannotFillIt() = runTest(testDispatcher) {
        val repo = FakeAutoEqRepository(cachedCount = 0, refreshReturns = false, entries = emptyList())
        // The in-flight refresh suspends so the intermediate state is
        // observable rather than a blur.
        repo.refreshSuspendsMs = 1_000
        val vm = viewModel(repo, EqualizerWrites())
        advanceUntilIdle()

        vm.onOpen()
        runCurrent()
        // While the first download is in flight and nothing is cached,
        // the picker says DOWNLOADING — not an empty list pretending to
        // be ready.
        assertEquals(AutoEqStatus.DOWNLOADING, vm.status.value)
        advanceUntilIdle()

        // Refresh happened but the cache is still empty: the picker must
        // say UNAVAILABLE, not look forever busy.
        assertEquals(AutoEqStatus.UNAVAILABLE, vm.status.value)
    }

    @Test
    fun onOpenWithCacheIsReadyImmediatelyAndRefreshOnlyRefetchesWhenChanged() = runTest(testDispatcher) {
        val repo =
            FakeAutoEqRepository(
                entries = listOf(entry("hd650", "Sennheiser HD 650")),
                cachedCount = 1,
                refreshReturns = false,
            )
        val vm = viewModel(repo, EqualizerWrites())
        // The init block's collectLatest debounces the empty query once.
        advanceUntilIdle()
        val initSearches = repo.searches.size

        vm.onOpen()
        runCurrent()
        // The cached list appears without waiting on the network: the first
        // search already ran off the cache and the status stayed READY.
        assertEquals(AutoEqStatus.READY, vm.status.value)
        assertEquals(1, vm.results.value.size)
        advanceUntilIdle()
        assertEquals(AutoEqStatus.READY, vm.status.value)
        // onOpen ran exactly one more search off the cache, and a
        // not-changed index did not run a third.
        assertEquals(initSearches + 1, repo.searches.size)
    }

    @Test
    fun applyWritesPreampBeforeBandsThenTheLabelAndReturnsTrue() = runTest(testDispatcher) {
        val target = entry("hd650", "Sennheiser HD 650")
        val repo = FakeAutoEqRepository(entries = listOf(target))
        val curve = AutoEqCurve(bandsDb = List(10) { 0.5f * it }, preampDb = -3.5f)
        repo.curve = curve
        val writes = EqualizerWrites()
        val vm = viewModel(repo, writes)
        advanceUntilIdle()

        var applied = false
        vm.apply(target) { applied = it }
        advanceUntilIdle()

        assertTrue(applied)
        // Preamp first — the new headroom goes under the old curve — then
        // bands, then the label+gains pair, each exactly once.
        assertEquals(listOf("preamp:-3.5", "bands", "profile:Sennheiser HD 650 · AutoEq:0.0,0.5,1.0,1.5,2.0,2.5,3.0,3.5,4.0,4.5"), writes.log)
        assertEquals(-3.5f, writes.preamp)
        assertEquals(curve.bandsDb, writes.bands)
        assertEquals("Sennheiser HD 650 · AutoEq", writes.profile)
        // The picker returns to READY after an apply.
        assertEquals(AutoEqStatus.READY, vm.status.value)
    }

    @Test
    fun applyFailureReturnsFalseWritesNoCurveAndStaysReady() = runTest(testDispatcher) {
        val target = entry("gone", "Nothing")
        val repo = FakeAutoEqRepository(entries = listOf(target), curve = null)
        val writes = EqualizerWrites()
        val vm = viewModel(repo, writes)
        advanceUntilIdle()

        var applied = true
        vm.apply(target) { applied = it }
        advanceUntilIdle()

        assertTrue(!applied)
        // No partial state: nothing was written to the equalizer.
        assertTrue(writes.log.isEmpty(), "no equalizer writes on a failed load, was: ${writes.log}")
        assertNull(writes.preamp)
        assertEquals(AutoEqStatus.READY, vm.status.value)
    }

    @Test
    fun applyMarksTheFirstPickAsCachedForNextOpen() = runTest(testDispatcher) {
        val target = entry("hd650", "Sennheiser HD 650")
        val repo = FakeAutoEqRepository(entries = listOf(target))
        repo.curve = AutoEqCurve(bandsDb = List(10) { 0f }, preampDb = 0f)
        // Before: the curve is not on disk.
        assertTrue(repo.cachedCurvePaths().isEmpty())

        val vm = viewModel(repo, EqualizerWrites())
        advanceUntilIdle()
        vm.apply(target) { }
        advanceUntilIdle()

        // After the pick, the path is in the cached set the list marks.
        assertEquals(setOf("hd650"), repo.cachedCurvePaths())
        assertTrue(vm.cachedPaths.value.contains("hd650"))
    }

    @Test
    fun labelForNamesTheSourceBecauseTheSameHeadphoneHasSeveral() {
        val labelled = AutoEqViewModel.labelFor(entry("hd650", "Sennheiser HD 650"))
        assertEquals("Sennheiser HD 650 · AutoEq", labelled)
        assertNotNull(labelled)
    }
}
