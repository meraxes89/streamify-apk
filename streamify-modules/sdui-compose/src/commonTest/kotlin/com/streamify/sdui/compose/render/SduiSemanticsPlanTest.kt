/**
 * Tests for the pure semantics planning in [SduiInteractiveWrapper.kt]:
 *
 * - [semanticsPlan] — the spec-to-semantics mapping (roles, description presence, heading,
 *   live region, merge) that the composable modifier applies after string resolution.
 * - [shouldAutoMirror] — the RTL auto-mirror decision.
 * - `SduiSemanticRole.toSemanticRole()` — the wire-role → platform `androidx.compose.ui.semantics.Role`
 *   table. The Compose jars are on the test classpath, so the mapping is called directly:
 *   the null degradations (TAB/LINK/HEADER/LIST/LIST_ITEM), equality against the platform
 *   [Role] constants (value-class equality on the underlying value), and the announced role
 *   names via [toString].
 */
package com.streamify.sdui.compose.render

import androidx.compose.ui.semantics.Role
import com.streamify.sdui.contract.SduiA11ySpec
import com.streamify.sdui.contract.SduiLiveRegion
import com.streamify.sdui.contract.SduiSemanticRole
import com.streamify.sdui.contract.SduiText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SduiSemanticsPlanTest {

    // ------------------------------------------------------------- semanticsPlan

    @Test
    fun `null spec produces the all-off default plan`() {
        assertEquals(
            SduiSemanticsPlan(
                role = null,
                hasContentDescription = false,
                hasStateDescription = false,
                heading = false,
                liveRegion = null,
                mergeDescendants = false,
            ),
            semanticsPlan(null),
        )
    }

    @Test
    fun `default-constructed spec produces the same all-off plan as null`() {
        assertEquals(semanticsPlan(null), semanticsPlan(SduiA11ySpec()))
    }

    @Test
    fun `fully populated spec maps every field into the plan`() {
        val plan = semanticsPlan(
            SduiA11ySpec(
                role = SduiSemanticRole.BUTTON,
                contentDescription = SduiText.Literal("Play"),
                stateDescription = SduiText.Literal("Paused"),
                heading = true,
                liveRegion = SduiLiveRegion.ASSERTIVE,
                mergeDescendants = true,
            ),
        )

        assertEquals(SduiSemanticRole.BUTTON, plan.role)
        assertTrue(plan.hasContentDescription, "a declared contentDescription must be planned")
        assertTrue(plan.hasStateDescription, "a declared stateDescription must be planned")
        assertTrue(plan.heading, "a heading flag must be planned")
        assertEquals(SduiLiveRegion.ASSERTIVE, plan.liveRegion)
        assertTrue(plan.mergeDescendants, "a merge request must be planned")
    }

    @Test
    fun `every wire role is carried through unchanged`() {
        for (role in SduiSemanticRole.entries) {
            assertEquals(role, semanticsPlan(SduiA11ySpec(role = role)).role, "role $role")
        }
    }

    @Test
    fun `description presence flags track the two description fields independently`() {
        val cdOnly = semanticsPlan(SduiA11ySpec(contentDescription = SduiText.Literal("Play")))
        assertTrue(cdOnly.hasContentDescription)
        assertFalse(cdOnly.hasStateDescription)

        val sdOnly = semanticsPlan(SduiA11ySpec(stateDescription = SduiText.Literal("Selected")))
        assertFalse(sdOnly.hasContentDescription)
        assertTrue(sdOnly.hasStateDescription)

        val both = semanticsPlan(
            SduiA11ySpec(
                contentDescription = SduiText.Literal("Play"),
                stateDescription = SduiText.Literal("Selected"),
            ),
        )
        assertTrue(both.hasContentDescription)
        assertTrue(both.hasStateDescription)
    }

    @Test
    fun `heading flag maps through and defaults to false`() {
        assertTrue(semanticsPlan(SduiA11ySpec(heading = true)).heading)
        assertFalse(semanticsPlan(SduiA11ySpec(heading = false)).heading)
        assertFalse(semanticsPlan(null).heading)
    }

    @Test
    fun `both live region urgencies map through and absence stays null`() {
        assertEquals(
            SduiLiveRegion.POLITE,
            semanticsPlan(SduiA11ySpec(liveRegion = SduiLiveRegion.POLITE)).liveRegion,
        )
        assertEquals(
            SduiLiveRegion.ASSERTIVE,
            semanticsPlan(SduiA11ySpec(liveRegion = SduiLiveRegion.ASSERTIVE)).liveRegion,
        )
        assertNull(semanticsPlan(null).liveRegion)
    }

    @Test
    fun `mergeDescendants maps through and defaults to false`() {
        assertTrue(semanticsPlan(SduiA11ySpec(mergeDescendants = true)).mergeDescendants)
        assertFalse(semanticsPlan(SduiA11ySpec(mergeDescendants = false)).mergeDescendants)
        assertFalse(semanticsPlan(null).mergeDescendants)
    }

    // ------------------------------------------------------------- toSemanticRole

    @Test
    fun `TAB, LINK, HEADER, LIST and LIST_ITEM degrade to null`() {
        for (role in listOf(
            SduiSemanticRole.TAB,
            SduiSemanticRole.LINK,
            SduiSemanticRole.HEADER,
            SduiSemanticRole.LIST,
            SduiSemanticRole.LIST_ITEM,
        )) {
            assertNull(role.toSemanticRole(), "role $role has no platform equivalent and must degrade to null")
        }
    }

    @Test
    fun `mapped roles equal the platform Role constants`() {
        assertEquals(Role.Button, SduiSemanticRole.BUTTON.toSemanticRole())
        assertEquals(Role.Checkbox, SduiSemanticRole.CHECKBOX.toSemanticRole())
        assertEquals(Role.Switch, SduiSemanticRole.SWITCH.toSemanticRole())
        assertEquals(Role.Image, SduiSemanticRole.IMAGE.toSemanticRole())
    }

    @Test
    fun `mapped roles announce their platform names`() {
        assertEquals("Button", SduiSemanticRole.BUTTON.toSemanticRole().toString())
        assertEquals("Checkbox", SduiSemanticRole.CHECKBOX.toSemanticRole().toString())
        assertEquals("Switch", SduiSemanticRole.SWITCH.toSemanticRole().toString())
        assertEquals("Image", SduiSemanticRole.IMAGE.toSemanticRole().toString())
    }

    @Test
    fun `mapped roles are pairwise distinct`() {
        val mapped = listOf(
            SduiSemanticRole.BUTTON,
            SduiSemanticRole.CHECKBOX,
            SduiSemanticRole.SWITCH,
            SduiSemanticRole.IMAGE,
        ).map { it.toSemanticRole() }

        assertEquals(4, mapped.toSet().size, "each mapped wire role must be a distinct platform role")
    }

    @Test
    fun `the role table covers every wire role exactly once`() {
        val mapped = setOf(
            SduiSemanticRole.BUTTON,
            SduiSemanticRole.CHECKBOX,
            SduiSemanticRole.SWITCH,
            SduiSemanticRole.IMAGE,
        )
        val degraded = setOf(
            SduiSemanticRole.TAB,
            SduiSemanticRole.LINK,
            SduiSemanticRole.HEADER,
            SduiSemanticRole.LIST,
            SduiSemanticRole.LIST_ITEM,
        )

        assertEquals(SduiSemanticRole.entries.toSet(), mapped + degraded)
        assertEquals(emptySet(), mapped.intersect(degraded))
    }

    // ------------------------------------------------------------- shouldAutoMirror

    @Test
    fun `auto-mirror fires only for RTL layout on a node that opted in`() {
        assertTrue(shouldAutoMirror(directionIsRtl = true, autoMirror = true))
        assertFalse(shouldAutoMirror(directionIsRtl = true, autoMirror = false), "opt-out wins in RTL")
        assertFalse(shouldAutoMirror(directionIsRtl = false, autoMirror = true), "LTR never mirrors")
        assertFalse(shouldAutoMirror(directionIsRtl = false, autoMirror = false))
    }

    @Test
    fun `auto-mirror decision is the conjunction of both inputs`() {
        for (rtl in listOf(true, false)) {
            for (optIn in listOf(true, false)) {
                assertEquals(rtl && optIn, shouldAutoMirror(rtl, optIn), "rtl=$rtl optIn=$optIn")
            }
        }
    }
}
