package com.maxrave.simpmusic.di

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Deterministic source-level architecture audit for `@Composable` Koin lookups.
 *
 * Standard `Module.verify()` checks constructor dependencies inside `module { ... }`
 * blocks, but has zero visibility into ad-hoc `koinInject<T>()` calls inside
 * Composable bodies — including conditional branches such as `if (showSheet)`.
 *
 * Enforces two hard invariants without adding new test dependencies:
 * 1. No `koinInject<T>()` (or inferred `: T = koinInject()`) targets a Kotlin
 *    `object` / `expect object` / `actual object`, and every target type has a
 *    declaration inside the repository's Koin DI modules.
 * 2. No net-new `org.koin.compose` / `koinInject` / `koinViewModel` references
 *    are introduced under `ui/component/` beyond the frozen legacy allowlist.
 *
 * Existing debt (`CreateSheet.kt` requesting `StreamifyAuthManager`) is pinned
 * by exact file + type so CI blocks any new violation while Phase 0 hoists the
 * state out of the leaf component.
 */
class KoinComposeBindingAuditTest {
    private val repoRoot: File by lazy { locateRepoRoot() }

    @Test
    fun koinInjectTargetsAreNeverObjectDeclarations() {
        val objectDeclarations = collectObjectDeclarationNames(repoRoot)
        val usages = collectKoinInjectUsages(repoRoot)
        assertTrue(usages.isNotEmpty(), "Expected to find koinInject usages in composeApp/src")

        val unexpected =
            usages.filter { usage ->
                val simpleName = usage.typeName.substringAfterLast('.')
                simpleName in objectDeclarations &&
                    Pair(usage.relativePath, simpleName) !in knownObjectInjectionDebt
            }

        assertTrue(
            unexpected.isEmpty(),
            buildString {
                appendLine("Found koinInject target(s) declared as Kotlin object / expect object:")
                unexpected.forEach { usage ->
                    appendLine("  - ${usage.relativePath}:${usage.line}: ${usage.typeName}")
                }
                appendLine("Access object singletons directly (or hoist state to the screen/ViewModel), never via koinInject.")
            },
        )
    }

    @Test
    fun koinInjectTargetsHaveKoinModuleDefinitions() {
        val diTexts = collectDiModuleTexts(repoRoot)
        val usages = collectKoinInjectUsages(repoRoot)
        assertTrue(usages.isNotEmpty(), "Expected to find koinInject usages in composeApp/src")

        val missing =
            usages.filter { usage ->
                val simpleName = usage.typeName.substringAfterLast('.')
                if (Pair(usage.relativePath, simpleName) in knownObjectInjectionDebt) {
                    false
                } else {
                    !isRegisteredInDiModules(simpleName, diTexts)
                }
            }

        assertTrue(
            missing.isEmpty(),
            buildString {
                appendLine("Found koinInject target(s) with no matching Koin module definition:")
                missing.forEach { usage ->
                    appendLine("  - ${usage.relativePath}:${usage.line}: ${usage.typeName}")
                }
                appendLine("Register the type in the appropriate Koin module across all targets or stop injecting it.")
            },
        )
    }

    @Test
    fun uiComponentsDoNotAddNewKoinComposeReferences() {
        val composeSrc = File(repoRoot, "composeApp/src")
        val offending = mutableListOf<String>()

        composeSrc
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                !isTestSourcePath(rel) && "/ui/component/" in rel
            }.sortedBy { it.relativeTo(repoRoot).invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                if (rel in legacyUiComponentKoinAllowlist) {
                    return@forEach
                }
                file.readLines().forEachIndexed { index, rawLine ->
                    val line = rawLine.trim()
                    if (!line.startsWith("//") && !line.startsWith("*") && koinComposeCallRegex.containsMatchIn(line)) {
                        offending += "$rel:${index + 1}: ${line.take(120)}"
                    }
                }
            }

        assertTrue(
            offending.isEmpty(),
            buildString {
                appendLine("New Koin Compose reference(s) found inside ui/component/ (must stay pure: data in, callbacks out):")
                offending.forEach { appendLine("  - $it") }
                appendLine("Hoist state/ViewModels to ui/screen/ instead of calling koinInject/koinViewModel in ui/component/.")
            },
        )
    }

    private data class KoinInjectUsage(
        val relativePath: String,
        val line: Int,
        val typeName: String,
    )

    private fun locateRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "composeApp").isDirectory) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate repository root from user.dir=${System.getProperty("user.dir")}")
    }

    private fun isTestSourcePath(relativePath: String): Boolean {
        val afterSrc = relativePath.substringAfter("/src/", "")
        val sourceSet = afterSrc.substringBefore('/', "")
        return sourceSet.contains("Test")
    }

    private fun collectKoinInjectUsages(root: File): List<KoinInjectUsage> {
        val composeSrc = File(root, "composeApp/src")
        val usages = mutableListOf<KoinInjectUsage>()

        composeSrc
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> !isTestSourcePath(file.relativeTo(root).invariantSeparatorsPath) }
            .forEach { file ->
                val rel = file.relativeTo(root).invariantSeparatorsPath
                file.readLines().forEachIndexed { index, rawLine ->
                    val line = rawLine.trim()
                    if (line.startsWith("//") || line.startsWith("*")) return@forEachIndexed
                    explicitKoinInjectRegex.findAll(line).forEach { match ->
                        usages += KoinInjectUsage(rel, index + 1, match.groupValues[1])
                    }
                    inferredKoinInjectRegex.findAll(line).forEach { match ->
                        usages += KoinInjectUsage(rel, index + 1, match.groupValues[1])
                    }
                }
            }

        return usages
    }

    private fun collectObjectDeclarationNames(root: File): Set<String> {
        val names = mutableSetOf<String>()
        sourceRoots.forEach { relRoot ->
            val dir = File(root, relRoot)
            if (!dir.isDirectory) return@forEach
            dir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { file -> !isTestSourcePath(file.relativeTo(root).invariantSeparatorsPath) }
                .forEach { file ->
                    objectDeclarationRegex.findAll(file.readText()).forEach { match ->
                        names += match.groupValues[1]
                    }
                }
        }
        return names
    }

    private fun collectDiModuleTexts(root: File): List<String> {
        val texts = mutableListOf<String>()
        sourceRoots.forEach { relRoot ->
            val dir = File(root, relRoot)
            if (!dir.isDirectory) return@forEach
            dir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { file ->
                    val rel = file.relativeTo(root).invariantSeparatorsPath
                    !isTestSourcePath(rel) &&
                        (
                            "/di/" in rel ||
                                file.name.contains("Module", ignoreCase = true) ||
                                file.name == "DesktopApp.kt" ||
                                file.name == "SimpMusicApplication.kt"
                        )
                }.forEach { file ->
                    texts += file.readText()
                }
        }
        return texts
    }

    private fun isRegisteredInDiModules(
        simpleName: String,
        diTexts: List<String>,
    ): Boolean {
        val escaped = Regex.escape(simpleName)
        val directBinding =
            Regex("""\b(?:single|factory|viewModel|scoped|singleOf|factoryOf|viewModelOf|bind|binds)\b[^;\n]*\b$escaped\b""")
        val moduleCtorOrClass = Regex("""\b$escaped\s*(?:\(|::class)""")
        return diTexts.any { text ->
            directBinding.containsMatchIn(text) ||
                ((text.contains("module {") || text.contains("module{")) && moduleCtorOrClass.containsMatchIn(text))
        }
    }

    private companion object {
        val sourceRoots =
            listOf(
                "composeApp/src",
                "streamify-modules",
                "core",
                "androidApp",
                "vivoAndroidApp",
                "desktopApp",
            )

        val explicitKoinInjectRegex = Regex("""\bkoinInject\s*<\s*([A-Za-z0-9_.]+)\s*>""")
        val inferredKoinInjectRegex = Regex(""":\s*([A-Za-z0-9_.]+)\s*=\s*(?:org\.koin\.compose\.)?koinInject\s*\(""")
        val objectDeclarationRegex =
            Regex("""^\s*(?:expect\s+|actual\s+|internal\s+|private\s+|public\s+)*object\s+([A-Za-z0-9_]+)\b""", RegexOption.MULTILINE)
        val koinComposeCallRegex = Regex("""\borg\.koin\.compose\b|\bkoinInject\b|\bkoinViewModel\b""")

        /**
         * Frozen legacy violation pending Phase 0 state hoist out of CreateSheet.kt.
         * Keyed by (relativePath, simpleTypeName) so any new occurrence of the same
         * type in another file fails CI immediately. Remove this entry in Phase 0.
         */
        val knownObjectInjectionDebt: Set<Pair<String, String>> =
            setOf(
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CreateSheet.kt" to "StreamifyAuthManager",
            )

        /**
         * Frozen baseline of ui/component/ files with pre-existing Koin Compose usage.
         * Zero net-new entries allowed; remove files as they are hoisted.
         */
        val legacyUiComponentKoinAllowlist: Set<String> =
            setOf(
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdapterItems.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AppBottomNavigationBar.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CommentsBottomSheet.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ConnectDeviceSheet.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CreateSheet.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/DesktopSidebar.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/FullWidthItems.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/LibraryItem.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ListenTogetherIconButton.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/LyricsPromoLine.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/LyricsView.kt",
                "composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ModalBottomSheet.kt",
            )
    }
}