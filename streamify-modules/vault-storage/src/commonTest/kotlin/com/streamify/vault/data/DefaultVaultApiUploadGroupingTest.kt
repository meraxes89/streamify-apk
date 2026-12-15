package com.streamify.vault.data

import com.streamify.vault.api.VaultInputSource
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultVaultApiUploadGroupingTest {
    private fun source(
        name: String,
        relativePath: String? = null,
    ) = VaultInputSource(
        platformHandle = "handle-$name",
        displayName = name,
        relativePath = relativePath,
    )

    @Test
    fun relativeDirExtractsFolderChain() {
        assertEquals("", vaultRelativeDir(source("file.txt")))
        assertEquals("", vaultRelativeDir(source("file.txt", "file.txt")))
        assertEquals("", vaultRelativeDir(source("file.txt", null)))
        assertEquals("sub", vaultRelativeDir(source("file.txt", "sub/file.txt")))
        assertEquals("a/b", vaultRelativeDir(source("c.txt", "a/b/c.txt")))
        assertEquals("a/b", vaultRelativeDir(source("c.txt", "a\\b\\c.txt")))
        assertEquals("a/b", vaultRelativeDir(source("c.txt", "/a/./b/../c.txt")))
    }

    @Test
    fun dedupeRenamesCollisionsAgainstExistingAndBatch() {
        val sources =
            listOf(
                source("clip.mp4", "clip.mp4"),
                source("clip.mp4", "clip.mp4"),
                source("notes.txt", "notes.txt"),
            )

        val deduped = dedupeVaultUploadNames(sources, existingNames = setOf("clip.mp4"))

        assertEquals(
            listOf("clip (1).mp4", "clip (2).mp4", "notes.txt"),
            deduped.map { it.displayName },
        )
    }

    @Test
    fun dedupeHandlesExtensionlessAndLongNames() {
        val longName = "a".repeat(250) + ".txt"
        val deduped =
            dedupeVaultUploadNames(
                sources = listOf(source("LICENSE"), source(longName)),
                existingNames = setOf("LICENSE", longName),
            )

        assertEquals("LICENSE (1)", deduped[0].displayName)
        assertEquals(255, deduped[1].displayName?.length)
        assertEquals(true, deduped[1].displayName?.endsWith(" (1).txt"))
    }

    @Test
    fun dedupeLeavesUniqueNamesUntouched() {
        val sources = listOf(source("a.txt"), source("b.txt"))

        val deduped = dedupeVaultUploadNames(sources, existingNames = setOf("c.txt"))

        assertEquals(sources, deduped)
    }
}