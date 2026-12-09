package com.streamify.brain

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.tween
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.simpmusic.ui.theme.resolveMotionSpec
import com.streamify.brain.adapter.HybridCatalogAdapter
import com.streamify.navigation.MotionKind
import com.streamify.navigation.MotionResolver
import com.streamify.navigation.ScreenPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.lang.reflect.Proxy
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * CI-enforced regression guards for PR #402 / issue #425 findings covering CI coverage,
 * localization parity, reduced-motion contracts, UI/a11y invariants, and cancellation propagation.
 */
class HomeBrainRegressionGuardsTest {

    private fun locateRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "composeApp").isDirectory) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate repository root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun ciDesktopRunsHomeBrainJvmTestsAndCiYmlHasNoFeatureBranchTrigger() {
        val root = locateRepoRoot()
        val desktopCi = File(root, ".github/workflows/_ci-desktop.yml").readText()
        assertTrue(
            desktopCi.contains(":streamify-home-brain:jvmTest"),
            "_ci-desktop.yml must run :streamify-home-brain:jvmTest",
        )

        val mainCi = File(root, ".github/workflows/ci.yml").readText()
        assertFalse(
            mainCi.contains("feat/s16-home-brain"),
            "ci.yml must not hardcode feat/s16-home-brain in PR triggers",
        )
    }

    @Test
    fun allLocalesHaveKeyParityForCalibrationAndBrainStrings() {
        val root = locateRepoRoot()
        val resDir = File(root, "composeApp/src/commonMain/composeResources")
        val factory = DocumentBuilderFactory.newInstance()

        fun parseKeys(xmlFile: File): Set<String> {
            val doc = factory.newDocumentBuilder().parse(xmlFile)
            val keys = HashSet<String>()
            val strings = doc.getElementsByTagName("string")
            for (i in 0 until strings.length) {
                val name = strings.item(i).attributes?.getNamedItem("name")?.nodeValue
                if (!name.isNullOrBlank()) keys.add(name)
            }
            val plurals = doc.getElementsByTagName("plurals")
            for (i in 0 until plurals.length) {
                val name = plurals.item(i).attributes?.getNamedItem("name")?.nodeValue
                if (!name.isNullOrBlank()) keys.add(name)
            }
            return keys
        }

        val defaultKeys = parseKeys(File(resDir, "values/strings.xml"))
            .filter { it.startsWith("calibration_") || it.startsWith("brain_") }
            .toSet()
        assertTrue(defaultKeys.isNotEmpty(), "Expected calibration_*/brain_* keys in default strings.xml")

        val localeDirs = resDir.listFiles { f ->
            f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").isFile
        }.orEmpty()
        assertTrue(localeDirs.isNotEmpty(), "Expected locale values-* directories")

        for (dir in localeDirs) {
            val localeKeys = parseKeys(File(dir, "strings.xml"))
            val missing = defaultKeys - localeKeys
            assertTrue(
                missing.isEmpty(),
                "${dir.name}/strings.xml is missing ${missing.size} HomeBrain/calibration keys: $missing",
            )
        }
    }

    @Test
    fun reducedMotionCollapsesTransitionsAndMotionSpecs() {
        val navSpec = MotionResolver.resolve(
            initial = ScreenPolicy(motion = MotionKind.Fade),
            target = ScreenPolicy(motion = MotionKind.SlideVertical),
            pop = false,
            reduceMotion = true,
        )
        assertEquals(EnterTransition.None, MotionResolver.enterTransition(navSpec))
        assertEquals(ExitTransition.None, MotionResolver.exitTransition(navSpec))
        val collapsed = resolveMotionSpec(reduceMotion = true, spec = tween<Float>(durationMillis = 280))
        assertTrue(collapsed is SnapSpec<Float>, "Reduced motion must collapse tween specs to SnapSpec")
    }

    @Test
    fun homeBrainShelvesUsesDerivedStateForImpressionsAndStableLazyKeys() {
        val root = locateRepoRoot()
        val shelvesSource = File(
            root,
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/HomeBrainShelves.kt",
        ).readText()

        assertTrue(
            shelvesSource.contains("TrackGridImpressions") &&
                shelvesSource.contains("snapshotFlow {"),
            "HomeBrainShelves must track impressions at parent level via TrackGridImpressions + snapshotFlow",
        )
        assertFalse(
            shelvesSource.contains("findRootCoordinates()"),
            "HomeBrainShelves must not call per-item findRootCoordinates() during layout/scroll",
        )
        val indexKeyRegex = Regex("key\\s*=\\s*\\{[^}]*_\\\$idx")
        assertFalse(
            indexKeyRegex.containsMatchIn(shelvesSource),
            "Lazy keys in HomeBrainShelves.kt must not embed _\$idx",
        )
    }

    @Test
    fun accessibilityAndDialogHierarchyInvariantsHold() {
        val root = locateRepoRoot()
        val sheet = File(
            root,
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ModalBottomSheet.kt",
        ).readText()
        assertTrue(sheet.contains("if (!enable) disabled()"))

        val calibrationScreen = File(
            root,
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/TasteCalibrationScreen.kt",
        ).readText()
        assertTrue(calibrationScreen.contains("traversalIndex = 0f"))
        assertTrue(calibrationScreen.contains("traversalIndex = 1f"))
        assertTrue(calibrationScreen.contains("traversalIndex = 2f"))

        val settings = File(
            root,
            "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/SettingScreen.kt",
        ).readText()
        assertTrue(settings.contains("Modifier.heightIn(min = 48.dp)"))
        assertTrue(settings.contains("Res.string.brain_refine_taste_title"))
        assertTrue(settings.contains("Res.string.brain_restore"))
    }

    @Test
    fun hybridCatalogAdapterRethrowsCancellationExceptionFromProviders() = runBlocking {
        val dataStore = Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, _, _ -> null } as DataStoreManager
        val artistRepo = Proxy.newProxyInstance(
            ArtistRepository::class.java.classLoader,
            arrayOf(ArtistRepository::class.java),
        ) { _, _, _ -> null } as ArtistRepository
        val songRepo = Proxy.newProxyInstance(
            SongRepository::class.java.classLoader,
            arrayOf(SongRepository::class.java),
        ) { _, _, _ -> null } as SongRepository
        val homeRepo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, _ ->
            if (method.name == "getNewRelease") {
                flow<Any> { throw CancellationException("cancelled during test") }
            } else {
                null
            }
        } as HomeRepository
        val searchRepo = Proxy.newProxyInstance(
            SearchRepository::class.java.classLoader,
            arrayOf(SearchRepository::class.java),
        ) { _, _, _ -> null } as SearchRepository
        val playlistRepo = Proxy.newProxyInstance(
            PlaylistRepository::class.java.classLoader,
            arrayOf(PlaylistRepository::class.java),
        ) { _, _, _ -> null } as PlaylistRepository

        val adapter = HybridCatalogAdapter(
            dataStoreManager = dataStore,
            artistRepository = artistRepo,
            songRepository = songRepo,
            homeRepository = homeRepo,
            searchRepository = searchRepo,
            playlistRepository = playlistRepo,
        )

        val thrown = runCatching {
            adapter.fetchNewReleases(artistFilter = null, artistNameFilter = null, limit = 10)
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException, "Expected CancellationException to propagate, got $thrown")
    }
}
