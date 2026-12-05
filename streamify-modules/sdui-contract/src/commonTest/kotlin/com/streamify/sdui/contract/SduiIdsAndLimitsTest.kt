package com.streamify.sdui.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Table tests for the six [SduiIds] identifier grammars (valid and invalid samples plus
 * length boundaries) and the [SduiLimits] wire-format constants.
 */
class SduiIdsAndLimitsTest {

    /** Samples legal for every id grammar: lowercase letter first, then [a-z0-9_], 1..64 chars. */
    private val validIds = listOf(
        "a",
        "ab",
        "home",
        "home_screen",
        "a1b2_c3",
        "playlist_detail_v2",
        "a" + "b".repeat(63), // exactly 64 chars: the upper boundary
    )

    /** Samples illegal for every id grammar. */
    private val invalidIds = listOf(
        "",
        "A",
        "Home",
        "1abc",
        "_home",
        "home-screen",
        "home screen",
        "a.b",
        "a" + "b".repeat(64), // 65 chars: one past the boundary
    )

    @Test
    fun screenIdAcceptsValidIdentifiers() {
        for (sample in validIds) {
            assertTrue(SduiIds.SCREEN_ID.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun screenIdRejectsInvalidIdentifiers() {
        for (sample in invalidIds) {
            assertFalse(SduiIds.SCREEN_ID.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun sectionIdAcceptsValidIdentifiers() {
        for (sample in validIds) {
            assertTrue(SduiIds.SECTION_ID.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun sectionIdRejectsInvalidIdentifiers() {
        for (sample in invalidIds) {
            assertFalse(SduiIds.SECTION_ID.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun nodeIdAcceptsValidIdentifiers() {
        for (sample in validIds) {
            assertTrue(SduiIds.NODE_ID.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun nodeIdRejectsInvalidIdentifiers() {
        for (sample in invalidIds) {
            assertFalse(SduiIds.NODE_ID.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun slotKeyAcceptsValidIdentifiers() {
        for (sample in validIds) {
            assertTrue(SduiIds.SLOT_KEY.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun slotKeyRejectsInvalidIdentifiers() {
        for (sample in invalidIds) {
            assertFalse(SduiIds.SLOT_KEY.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun sourceKeyAcceptsValidIdentifiers() {
        for (sample in validIds) {
            assertTrue(SduiIds.SOURCE_KEY.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun sourceKeyRejectsInvalidIdentifiers() {
        for (sample in invalidIds) {
            assertFalse(SduiIds.SOURCE_KEY.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun stateRefAcceptsDottedPaths() {
        val validRefs = listOf(
            "a",
            "A",
            "a1",
            "a_1",
            "filters",
            "filters.genre",
            "item.title_2",
            "exp.home_hero",
            "player1.position",
            "a.b.c.d.e",
        )
        for (sample in validRefs) {
            assertTrue(SduiIds.STATE_REF.matches(sample), "expected valid: \"$sample\"")
        }
    }

    @Test
    fun stateRefRejectsMalformedPaths() {
        val invalidRefs = listOf(
            "",
            "a.",
            ".a",
            "a..b",
            "1a",
            "a.1b",
            "a.b.c.",
            "a b",
            "a-b",
            "filters..genre",
        )
        for (sample in invalidRefs) {
            assertFalse(SduiIds.STATE_REF.matches(sample), "expected invalid: \"$sample\"")
        }
    }

    @Test
    fun allFlatIdGrammarsShareOnePattern() {
        assertEquals(SduiIds.SCREEN_ID.pattern, SduiIds.SECTION_ID.pattern)
        assertEquals(SduiIds.SCREEN_ID.pattern, SduiIds.NODE_ID.pattern)
        assertEquals(SduiIds.SCREEN_ID.pattern, SduiIds.SLOT_KEY.pattern)
        assertEquals(SduiIds.SCREEN_ID.pattern, SduiIds.SOURCE_KEY.pattern)
    }

    @Test
    fun idLengthBoundariesAreInclusiveAt64AndExclusiveAt65() {
        val exactly64 = "a" + "b".repeat(63)
        val exactly65 = "a" + "b".repeat(64)
        assertTrue(SduiIds.SCREEN_ID.matches(exactly64))
        assertFalse(SduiIds.SCREEN_ID.matches(exactly65))
    }

    @Test
    fun limitsHoldTheDocumentedValues() {
        assertEquals(60, SduiLimits.MAX_SECTIONS)
        assertEquals(8, SduiLimits.MAX_TREE_DEPTH)
        assertEquals(600, SduiLimits.MAX_TOTAL_NODES)
        assertEquals(256 * 1024, SduiLimits.MAX_PAYLOAD_BYTES)
        assertEquals(262_144, SduiLimits.MAX_PAYLOAD_BYTES)
        assertEquals(5, SduiLimits.MAX_EXPR_DEPTH)
        assertEquals(10, SduiLimits.MAX_SECTIONS_PER_PATCH)
    }
}
