/**
 * Tests for the schema diff: every severity rule (downgrade BREAKING, jump WARNING, removed
 * section/state ref/variant/table key WARNINGs, added section/trigger/discriminator/node growth
 * INFOs), the undecodable-payload BREAKINGs, and the identical-documents clean case.
 */
package com.streamify.sdui.studio.diff

import com.streamify.sdui.studio.canonical.CanonicalJson
import com.streamify.sdui.studio.dsl.GoldenScreens
import com.streamify.sdui.studio.dsl.SduiScreenBuilder
import com.streamify.sdui.studio.dsl.lit
import com.streamify.sdui.studio.dsl.sduiScreen
// (section/state/table/experiment/variant/trigger/entry/tokenText/mediaCard are builder
// members, not top-level functions — no import needed)
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaDiffTest {

    /** Encodes a screen document at [version] with default wiring; the diff fixtures' shell. */
    private fun jsonOf(version: Int = 4, block: SduiScreenBuilder.() -> Unit = {}): String =
        CanonicalJson.encode(sduiScreen("screen", schemaVersion = version, block = block))

    private fun codes(report: SduiSchemaDiffReport): Set<String> = report.findings.map { it.code }.toSet()

    // --------------------------------------------------------------------- version discipline

    @Test
    fun `a schemaVersion downgrade is BREAKING`() {
        val oldJson = jsonOf(version = 4)
        val newJson = jsonOf(version = 2)
        val report = SchemaDiff.diff(oldJson, newJson)
        assertTrue(report.hasBreaking)
        // the old document is v4, the new one v2 (the downgrade direction the message pins)
        assertEquals(4, report.oldVersion)
        assertEquals(2, report.newVersion)
        val finding = report.findings.first { it.code == "version-downgrade" }
        assertEquals(SduiDiffSeverity.BREAKING, finding.severity)
        assertTrue(finding.message.contains("v4 -> v2"))
    }

    @Test
    fun `a version jump of more than one is a WARNING`() {
        val report = SchemaDiff.diff(jsonOf(version = 3), jsonOf(version = 5))
        assertTrue("version-jump" in codes(report))
        val finding = report.findings.first { it.code == "version-jump" }
        assertEquals(SduiDiffSeverity.WARNING, finding.severity)
        assertFalse(report.hasBreaking)
        // a single-step bump produces no version finding at all
        assertTrue(SchemaDiff.diff(jsonOf(version = 3), jsonOf(version = 4)).findings.isEmpty())
        // staying put produces nothing either
        assertTrue(SchemaDiff.diff(jsonOf(version = 3), jsonOf(version = 3)).findings.isEmpty())
    }

    // --------------------------------------------------------------------- structural rules

    @Test
    fun `a removed section is a WARNING naming the id`() {
        val oldJson = jsonOf {
            section("hero") {}
            section("shelf") {}
        }
        val newJson = jsonOf {
            section("hero") {}
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "section-removed" }
        assertEquals(SduiDiffSeverity.WARNING, finding.severity)
        assertTrue(finding.message.contains("'shelf'"))
    }

    @Test
    fun `an added section is INFO`() {
        val oldJson = jsonOf { section("hero") {} }
        val newJson = jsonOf {
            section("hero") {}
            section("fresh") {}
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "section-added" }
        assertEquals(SduiDiffSeverity.INFO, finding.severity)
        assertTrue(finding.message.contains("'fresh'"))
    }

    @Test
    fun `a removed state ref is a WARNING`() {
        val oldJson = jsonOf {
            state("filters.genre")
            state("track_count")
        }
        val newJson = jsonOf {
            state("track_count")
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "state-ref-removed" }
        assertEquals(SduiDiffSeverity.WARNING, finding.severity)
        assertTrue(finding.message.contains("'filters.genre'"))
    }

    @Test
    fun `removed and zeroed experiment variants are WARNINGs`() {
        val oldJson = jsonOf {
            experiment("home_hero") {
                variant("control")
                variant("gone")
                variant("dim", weight = 2)
            }
        }
        val newJson = jsonOf {
            experiment("home_hero") {
                variant("control")
                variant("dim", weight = 0)
            }
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val removed = report.findings.first { it.code == "experiment-variant-removed" }
        assertEquals(SduiDiffSeverity.WARNING, removed.severity)
        assertTrue(removed.message.contains("'gone'"))
        val zeroed = report.findings.first { it.code == "experiment-variant-zeroed" }
        assertEquals(SduiDiffSeverity.WARNING, zeroed.severity)
        assertTrue(zeroed.message.contains("'dim'"))
    }

    @Test
    fun `a removed trigger is INFO`() {
        val oldJson = jsonOf { trigger("refresh_prompt", "screen_view:home") {} }
        val newJson = jsonOf { }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "trigger-removed" }
        assertEquals(SduiDiffSeverity.INFO, finding.severity)
        assertTrue(finding.message.contains("'refresh_prompt'"))
    }

    @Test
    fun `a removed table key is a WARNING`() {
        val oldJson = jsonOf {
            table("cta") {
                entry("upgrade", lit("Upgrade"))
                entry("tag", lit("NEW"))
            }
        }
        val newJson = jsonOf {
            table("cta") {
                entry("upgrade", lit("Upgrade"))
            }
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "table-key-removed" }
        assertEquals(SduiDiffSeverity.WARNING, finding.severity)
        assertTrue(finding.message.contains("'cta' key 'tag'"))
    }

    @Test
    fun `a newly introduced node discriminator is INFO`() {
        val oldJson = jsonOf { section("s") { tokenText(lit("a")) } }
        val newJson = jsonOf {
            section("s") {
                tokenText(lit("a"))
                mediaCard("m")
            }
        }
        val report = SchemaDiff.diff(oldJson, newJson)
        val finding = report.findings.first { it.code == "discriminator-introduced" }
        assertEquals(SduiDiffSeverity.INFO, finding.severity)
        assertTrue(finding.message.contains("'media_card'"))
    }

    @Test
    fun `node growth beyond 50 percent is INFO`() {
        val twoNodes = jsonOf {
            section("s") {
                tokenText(lit("a"))
                tokenText(lit("b"))
            }
        }
        val fourNodes = jsonOf {
            section("s") {
                tokenText(lit("a"))
                tokenText(lit("b"))
                tokenText(lit("c"))
                tokenText(lit("d"))
            }
        }
        val threeNodes = jsonOf {
            section("s") {
                tokenText(lit("a"))
                tokenText(lit("b"))
                tokenText(lit("c"))
            }
        }
        val report = SchemaDiff.diff(twoNodes, fourNodes)
        val finding = report.findings.first { it.code == "node-growth" }
        assertEquals(SduiDiffSeverity.INFO, finding.severity)
        assertTrue(finding.message.contains("from 2 to 4"))
        // exactly +50% (2 -> 3) stays at the threshold, not above it
        assertFalse(SchemaDiff.diff(twoNodes, threeNodes).findings.any { it.code == "node-growth" })
    }

    // --------------------------------------------------------------------- undecodable payloads

    @Test
    fun `an undecodable old payload is BREAKING`() {
        val report = SchemaDiff.diff("{not json", jsonOf())
        assertTrue(report.hasBreaking)
        assertEquals(-1, report.oldVersion)
        assertEquals(4, report.newVersion)
        val finding = report.findings.first { it.code == "old-payload-undecodable" }
        assertEquals(SduiDiffSeverity.BREAKING, finding.severity)
        assertTrue(report.summary().contains("1 breaking"))
    }

    @Test
    fun `an undecodable new payload is BREAKING`() {
        val report = SchemaDiff.diff(jsonOf(), "{not json")
        assertTrue(report.hasBreaking)
        assertEquals(
            SduiDiffSeverity.BREAKING,
            report.findings.first { it.code == "new-payload-undecodable" }.severity,
        )
    }

    // --------------------------------------------------------------------- clean cases

    @Test
    fun `identical documents produce no findings`() {
        val json = CanonicalJson.encode(GoldenScreens.homeScreen())
        val report = SchemaDiff.diff(json, json)
        assertTrue(report.findings.isEmpty())
        assertFalse(report.hasBreaking)
        assertEquals("v3 -> v3: compatible (no findings)", report.summary())
    }

    @Test
    fun `diffDocuments applies the same rules without decoding`() {
        val old = GoldenScreens.homeScreen()
        val new = GoldenScreens.homeScreen().copy(schemaVersion = 2)
        val report = SchemaDiff.diffDocuments(old, new)
        assertTrue(report.hasBreaking)
        assertTrue("version-downgrade" in codes(report))
        assertEquals(3, report.oldVersion)
        assertEquals(2, report.newVersion)
    }
}
