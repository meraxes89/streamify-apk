package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure helper invariants for collaborative playlist and Blend UI polish (Phase 1).
 */
class PlaylistCollabUiHelpersTest {
    @Test
    fun avatarInitialTrimsUppercasesAndFallsBackSafely() {
        assertEquals("S", avatarInitial("Sireen Yadav"))
        assertEquals("A", avatarInitial("  alice"))
        assertEquals("?", avatarInitial(null))
        assertEquals("?", avatarInitial(""))
        assertEquals("?", avatarInitial("   "))
    }

    @Test
    fun collabHeaderA11yLabelStartsWithVisibleRoleLabel() {
        val withMembers = buildCollabHeaderA11yLabel("Editor", 2, "Manage collaborators")
        assertTrue(withMembers.startsWith("Editor"), "WCAG 2.5.3: accessible name must start with visible label")
        assertEquals("Editor, 2. Manage collaborators", withMembers)

        val noMembers = buildCollabHeaderA11yLabel("Owner", 0, "Manage collaborators")
        assertTrue(noMembers.startsWith("Owner"))
        assertEquals("Owner. Manage collaborators", noMembers)
    }
}
