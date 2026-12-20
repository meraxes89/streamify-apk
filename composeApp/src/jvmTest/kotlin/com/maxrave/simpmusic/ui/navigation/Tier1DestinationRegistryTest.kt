package com.maxrave.simpmusic.ui.navigation

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Anti-rot guard for the emulator suites: every destination registered in the
 * real NavHost graph must have a Tier1Destinations registry entry (and vice
 * versa), so a new screen cannot ship without emulator smoke coverage.
 * Runs on the PR fast gate (Tier 0), so drift fails before merge — the
 * emulator tiers themselves are nightly-only.
 */
class Tier1DestinationRegistryTest {
    private fun repoFile(relativePath: String): String {
        val candidates =
            listOf(
                File(relativePath),
                File("..", relativePath),
            )
        val file =
            candidates.firstOrNull { it.isFile }
                ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private val graphFiles =
        listOf(
            "ui/navigation/graph/AppNavigationGraph.kt",
            "ui/navigation/graph/HomeScreenGraph.kt",
            "ui/navigation/graph/LibraryScreenGraph.kt",
            "ui/navigation/graph/ListScreenGraph.kt",
            "ui/navigation/graph/LoginScreenGraph.kt",
            "ui/navigation/graph/VaultScreenGraph.kt",
        ).map { "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/$it" }

    private fun graphDestinations(): Set<String> {
        val names = mutableSetOf<String>()
        for (path in graphFiles) {
            val source = repoFile(path)
            names += Regex("""streamifyComposable<([A-Za-z0-9_]+)>""").findAll(source).map { it.groupValues[1] }.toSet()
        }
        return names
    }

    private fun registryDestinations(): Set<String> {
        val source = repoFile("androidApp/src/androidTest/java/com/maxrave/simpmusic/tier1/Tier1Destinations.kt")
        return Regex("""Tier1Destination\(\s*"([A-Za-z0-9_]+)"""").findAll(source).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun everyGraphDestinationHasARegistryEntry() {
        val graph = graphDestinations()
        val registry = registryDestinations()
        assertTrue(
            graph.isNotEmpty(),
            "graph destination parse returned empty — check graphFiles paths/regex",
        )
        assertEquals(
            graph,
            registry,
            "Tier1Destinations out of sync with AppNavigationGraph: " +
                "missingFromRegistry=${graph - registry}, staleInRegistry=${registry - graph}",
        )
    }
}