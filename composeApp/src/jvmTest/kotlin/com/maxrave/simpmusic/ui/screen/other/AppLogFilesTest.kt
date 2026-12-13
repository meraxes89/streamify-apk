package com.maxrave.simpmusic.ui.screen.other

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLogFilesTest {
    private fun withTempDir(block: (File) -> Unit) {
        val dir = createTempDirectory("app-log-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearLogFilesDeletesBackupsAndTruncatesLiveFile() =
        withTempDir { dir ->
            val backup = File(dir, "app-1.log").apply { writeText("old backup\n") }
            val live = File(dir, "app.log").apply { writeText("2026-12-13T00:00:00Z I/Test: hello\n") }

            clearLogFiles(mapOf("app" to listOf(backup, live)))

            assertFalse(backup.exists())
            assertTrue(live.exists())
            assertEquals(0L, live.length())
        }

    @Test
    fun logTailDetectsRolloverEvenWhenNewFileGrowsPastOldOffset() =
        withTempDir { dir ->
            val live = File(dir, "app.log")
            live.writeText("2026-12-13T00:00:01Z I/Tag: first-generation-entry\n")
            val tail = LogTail("app", keep = 10, filesProvider = { listOf(live) })

            assertTrue(tail.poll())
            assertEquals(listOf("first-generation-entry"), tail.lines.map { it.message })

            // Simulate rollover + new file growing larger than previous offset with different head bytes.
            live.writeText(
                "2026-12-13T00:05:00Z I/Tag: second-generation-line-one-very-long\n" +
                    "2026-12-13T00:05:01Z I/Tag: second-generation-line-two\n",
            )

            assertTrue(tail.poll())
            assertEquals(
                listOf("second-generation-line-one-very-long", "second-generation-line-two"),
                tail.lines.map { it.message },
            )
        }

    @Test
    fun logTailKeepsLeadingContinuationWhenRolloverStartsMidTrace() =
        withTempDir { dir ->
            val live = File(dir, "error.log")
            live.writeText(
                "\tat com.example.Crash.boom(Crash.kt:42)\n" +
                    "2026-12-13T00:10:00Z E/Tag: next error\n",
            )
            val tail = LogTail("error", keep = 10, filesProvider = { listOf(live) })

            assertTrue(tail.poll())
            assertEquals(2, tail.lines.size)
            assertTrue(tail.lines[0].detail.contains("Crash.kt:42"))
            assertEquals("next error", tail.lines[1].message)
        }

    @Test
    fun logLineMatchesSearchesDetailStackTrace() {
        val line =
            LogLine(
                id = 1L,
                epochMillis = 1_000L,
                level = 'E',
                tag = "Stream",
                message = "Failed",
                detail = "java.net.SocketTimeoutException: read timed out",
            )
        assertTrue(line.matches("sockettimeout"))
        assertFalse(line.matches("NullPointerException"))
    }

    @Test
    fun redactSecretsCoversJsonTokensPasswordsAndHeaders() {
        val sample =
            """{"access_token":"abc123","refresh_token":"xyz789","password":"secret"} Authorization: Bearer tok123"""
        val redacted = redactSecrets(sample)
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("xyz789"))
        assertFalse(redacted.contains("secret"))
        assertFalse(redacted.contains("tok123"))
        assertTrue(redacted.contains("[redacted]"))
    }

    @Test
    fun errorTailCapIsBounded() {
        assertTrue(MAX_SHOWN_ERRORS in 1..1_000)
    }
}
