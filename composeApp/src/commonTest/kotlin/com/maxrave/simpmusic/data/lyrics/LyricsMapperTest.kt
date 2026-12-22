package com.maxrave.simpmusic.data.lyrics

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins the ladder→domain mapping and the persisted ladder settings. */
class LyricsMapperTest {
    @Test
    fun wordSyncedLinesBecomeRichSyncedWithSyllableTags() {
        val result =
            LyricsRepository.Result(
                source = LyricsSource.BINI_LYRICS,
                lines =
                    listOf(
                        LyricLine(
                            timeMs = 10_000L,
                            text = "I been calling",
                            words =
                                listOf(
                                    LyricWord(10_000L, 10_400L, "I"),
                                    LyricWord(10_500L, 11_000L, "been"),
                                    LyricWord(
                                        11_100L,
                                        12_000L,
                                        "calling",
                                        syllables =
                                            listOf(
                                                LyricSyllable(11_100L, 11_500L, 0, 4),
                                                LyricSyllable(11_500L, 12_000L, 4, 7),
                                            ),
                                    ),
                                ),
                        ),
                    ),
            )
        val domain = LyricsMapper.toDomain(result)
        assertEquals("RICH_SYNCED", domain.syncType)
        assertEquals(1, domain.lines?.size)
        val line = domain.lines!!.single()
        assertEquals("10000", line.startTimeMs)
        assertEquals("12000", line.endTimeMs)
        assertEquals("<00:10.00>I <00:10.50>been <00:11.10>call<00:11.50>ing", line.words)
    }

    @Test
    fun lineOnlyLinesStayLineSyncedWithPlainText() {
        val result =
            LyricsRepository.Result(
                source = LyricsSource.LRCLIB,
                lines =
                    listOf(
                        LyricLine(timeMs = 5_000L, text = "First line", sungUntilMs = 9_000L),
                        LyricLine(timeMs = 12_000L, text = "Second line"),
                    ),
            )
        val domain = LyricsMapper.toDomain(result)
        assertEquals("LINE_SYNCED", domain.syncType)
        val lines = domain.lines!!
        assertEquals(listOf("First line", "Second line"), lines.map { it.words })
        assertEquals("9000", lines[0].endTimeMs)
        // No stated end and no next line: the mapper's fallback span.
        assertEquals("16000", lines[1].endTimeMs)
    }

    @Test
    fun untimedLinesBecomeUnsynced() {
        val result =
            LyricsRepository.Result(
                source = LyricsSource.GENIUS,
                lines = listOf(LyricLine(timeMs = 0L, text = "Just words"), LyricLine(timeMs = 0L, text = "More words")),
            )
        val domain = LyricsMapper.toDomain(result)
        assertEquals("UNSYNCED", domain.syncType)
        assertTrue(domain.lines!!.all { it.startTimeMs == "0" })
    }

    @Test
    fun simpMusicResultCarriesItsRecordForVoting() {
        val result =
            LyricsRepository.Result(
                source = LyricsSource.SIMP_MUSIC,
                lines = listOf(LyricLine(timeMs = 1_000L, text = "Words")),
                externalId = "record-42",
                externalVote = 7,
            )
        val domain = LyricsMapper.toDomain(result)
        assertEquals("record-42", domain.simpMusicLyrics?.id)
        assertEquals(7, domain.simpMusicLyrics?.vote)
    }

    @Test
    fun backgroundVocalBecomesItsOwnDomainLine() {
        val result =
            LyricsRepository.Result(
                source = LyricsSource.BINI_LYRICS,
                lines =
                    listOf(
                        LyricLine(
                            timeMs = 10_000L,
                            text = "Lead",
                            words = listOf(LyricWord(10_000L, 11_000L, "Lead")),
                            background = LyricLine(timeMs = 10_500L, text = "(echo)", words = listOf(LyricWord(10_500L, 11_200L, "(echo)"))),
                        ),
                    ),
            )
        val domain = LyricsMapper.toDomain(result)
        assertEquals(listOf("10000", "10500"), domain.lines!!.map { it.startTimeMs })
    }
}

class LyricsLadderSettingsTest {
    @Test
    fun settingsSurviveAcrossInstances() =
        runTest {
            val writer = FakeSegmentWriter()
            val first = LyricsLadderSettingsStore(writer)
            first.save(
                LyricsLadderSettings(
                    enabledSources = setOf(LyricsSource.LRCLIB, LyricsSource.LRC_RED),
                    order = listOf(LyricsSource.LRCLIB, LyricsSource.LRC_RED),
                    prioritizeSyllableSync = false,
                ),
            )

            val relaunched = LyricsLadderSettingsStore(writer)
            relaunched.ensureLoaded()
            val loaded = relaunched.settings.value
            assertEquals(setOf(LyricsSource.LRCLIB, LyricsSource.LRC_RED), loaded.enabledSources)
            assertEquals(listOf(LyricsSource.LRCLIB, LyricsSource.LRC_RED), loaded.sequence)
            assertFalse(loaded.prioritizeSyllableSync)
        }

    @Test
    fun corruptSettingsFallBackToDefaults() =
        runTest {
            val writer =
                FakeSegmentWriter().apply {
                    snapshots[LyricsLadderSettingsStore.SEGMENT_SETTINGS] = "not json{"
                }
            val store = LyricsLadderSettingsStore(writer)
            store.ensureLoaded()
            assertEquals(LyricsLadderSettings.Default, store.settings.value)
            assertTrue(writer.snapshots.containsKey("${LyricsLadderSettingsStore.SEGMENT_SETTINGS}_corrupt"))
        }

    @Test
    fun absentSettingsAreTheDefaults() =
        runTest {
            val store = LyricsLadderSettingsStore(FakeSegmentWriter())
            store.ensureLoaded()
            assertEquals(LyricsLadderSettings.Default, store.settings.value)
            assertEquals(LyricsSource.offered, store.settings.value.sequence)
        }

    @Test
    fun v1SettingsMigrateToV2EnablingNewSourcesOnce() =
        runTest {
            val writer =
                FakeSegmentWriter().apply {
                    snapshots[LyricsLadderSettingsStore.SEGMENT_SETTINGS] =
                        """{"version":1,"enabled":["LRC_RED","GENIUS"],"order":["GENIUS","LRC_RED","LRCLIB"],"prioritizeSyllableSync":false}"""
                }
            val store = LyricsLadderSettingsStore(writer)
            store.ensureLoaded()
            val migrated = store.settings.value
            // LRCLIB was explicitly disabled in v1 and stays disabled.
            assertFalse(LyricsSource.LRCLIB in migrated.enabledSources)
            // Newly added offered sources are enabled on upgrade and appended.
            assertTrue(LyricsSource.LRC_CX in migrated.enabledSources)
            assertTrue(LyricsSource.PAXSENIX in migrated.enabledSources)
            assertTrue(LyricsSource.LRC_RED in migrated.enabledSources)
            assertTrue(LyricsSource.GENIUS in migrated.enabledSources)
            assertFalse(migrated.prioritizeSyllableSync)
            assertEquals(LyricsSource.GENIUS, migrated.order.first())
            // Migration persists immediately as v2 so subsequent user disables stick.
            val persisted = writer.snapshots[LyricsLadderSettingsStore.SEGMENT_SETTINGS] ?: ""
            assertTrue(persisted.contains("\"version\":2"))

            store.save(migrated.copy(enabledSources = migrated.enabledSources - LyricsSource.LRC_CX))
            val relaunched = LyricsLadderSettingsStore(writer)
            relaunched.ensureLoaded()
            assertFalse(LyricsSource.LRC_CX in relaunched.settings.value.enabledSources)
        }
}

/** In-memory [BrainSegmentWriter]: snapshots and logs kept in plain maps. */
private class FakeSegmentWriter : BrainSegmentWriter {
    val snapshots = mutableMapOf<String, String>()
    private val logs = mutableMapOf<String, MutableList<String>>()

    override suspend fun appendLine(
        segment: String,
        line: String,
    ): Long {
        val lines = logs.getOrPut(segment) { mutableListOf() }
        lines += line
        return lines.size.toLong()
    }

    override suspend fun writeSnapshot(
        segment: String,
        json: String,
    ) {
        snapshots[segment] = json
    }

    override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

    override suspend fun readLines(segment: String): List<String> = logs[segment].orEmpty()

    override suspend fun clearSegment(segment: String) {
        snapshots.remove(segment)
        logs.remove(segment)
    }

    override suspend fun truncateLog(segment: String) {
        logs[segment]?.clear()
    }
}