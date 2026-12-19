package com.maxrave.simpmusic.ui.component

import com.streamify.supabase.v5.PlaneGActivityEntryDto
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    @Test
    fun resolveActivitySubtitlePrefersSnapshotsAndHidesRawIds() {
        val trackWithTitle =
            PlaneGActivityEntryDto(
                seq = 1L,
                opKind = "track_added",
                targetKey = "DOGP2dYUGE0",
                payload = buildJsonObject { put("track_title_snapshot", "RED") },
            )
        assertEquals("RED", resolveActivitySubtitle(trackWithTitle))

        val trackWithoutTitle =
            PlaneGActivityEntryDto(
                seq = 2L,
                opKind = "track_added",
                targetKey = "DOGP2dYUGE0",
                payload = buildJsonObject { put("track_title_snapshot", "  ") },
            )
        assertNull(resolveActivitySubtitle(trackWithoutTitle), "Raw video ID must never leak into activity history")

        val rebalanced =
            PlaneGActivityEntryDto(
                seq = 3L,
                opKind = "order_rebalanced",
                targetKey = "2da1eee1-9018-48bd-a1aa-e14238608da2",
            )
        assertNull(resolveActivitySubtitle(rebalanced), "Playlist UUID must never leak into activity history")

        val metaRenamed =
            PlaneGActivityEntryDto(
                seq = 4L,
                opKind = "meta_updated",
                targetKey = "2da1eee1-9018-48bd-a1aa-e14238608da2",
                payload = buildJsonObject { put("name", "Road Trip") },
            )
        assertEquals("Road Trip", resolveActivitySubtitle(metaRenamed))
    }
}
