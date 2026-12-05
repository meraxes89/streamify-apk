/**
 * Tests for [SduiPatchEngine]: every patch op's structural semantics (InsertAfter in the
 * middle and at the end via an empty anchor, ReplaceSection, RemoveSection,
 * AppendSectionItems, and store-routed UpdateState), sequential op application against the
 * evolving document, validation rejections (revision mismatch, missing targets) with errors
 * preserved, post-state rejection (TOO_MANY_NODES) leaving the immutable base untouched,
 * empty patches and base-revision retention.
 */
package com.streamify.sdui.core.patch

import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiNode
import com.streamify.sdui.contract.SduiPatch
import com.streamify.sdui.contract.SduiPatchDocument
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.validate.SduiValidationIssue
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SduiPatchEngineTest {

    private val engine = SduiPatchEngine(SduiValidator())
    private val shell = ShellConfig()

    private fun doc(
        sections: List<SduiSection>,
        revision: Int = 7,
        state: List<SduiStateBinding> = emptyList(),
    ): SduiScreenDocument = SduiScreenDocument(
        schemaVersion = 1,
        screenId = "home",
        revision = revision,
        state = state,
        sections = sections,
    )

    private fun section(id: String, children: List<SduiNode> = emptyList()): SduiSection =
        SduiSection(sectionId = id, children = children)

    private fun text(value: String): TokenText = TokenText(text = SduiText.Literal(value))

    private fun patch(patches: List<SduiPatch>, baseRevision: Int = 7): SduiPatchDocument =
        SduiPatchDocument(screenId = "home", baseRevision = baseRevision, patches = patches)

    private fun base(): SduiScreenDocument = doc(
        listOf(
            section("s1", listOf(text("one"))),
            section("s2", listOf(text("two"))),
            section("s3", listOf(text("three"))),
        ),
    )

    // ------------------------------------------------------------- individual ops

    @Test
    fun `InsertAfter inserts sections at the middle position`() {
        val outcome = engine.apply(base(), patch(listOf(SduiPatch.InsertAfter("s2", listOf(section("s4", listOf(text("four"))))))), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        val expected = doc(
            listOf(
                section("s1", listOf(text("one"))),
                section("s2", listOf(text("two"))),
                section("s4", listOf(text("four"))),
                section("s3", listOf(text("three"))),
            ),
        )
        assertEquals(expected, applied.document)
    }

    @Test
    fun `InsertAfter with an empty anchor appends at the end`() {
        val outcome = engine.apply(base(), patch(listOf(SduiPatch.InsertAfter("", listOf(section("s5"))))), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(listOf("s1", "s2", "s3", "s5"), applied.document.sections.map { it.sectionId })
    }

    @Test
    fun `ReplaceSection swaps the section in place`() {
        val outcome = engine.apply(base(), patch(listOf(SduiPatch.ReplaceSection("s2", section("s2", listOf(text("replaced")))))), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(listOf("s1", "s2", "s3"), applied.document.sections.map { it.sectionId }, "position is preserved")
        assertEquals(listOf(text("replaced")), applied.document.sections[1].children)
    }

    @Test
    fun `RemoveSection drops the section`() {
        val outcome = engine.apply(base(), patch(listOf(SduiPatch.RemoveSection("s2"))), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(listOf("s1", "s3"), applied.document.sections.map { it.sectionId })
    }

    @Test
    fun `AppendSectionItems appends nodes to the section children`() {
        val outcome = engine.apply(
            base(),
            patch(listOf(SduiPatch.AppendSectionItems("s1", listOf(text("extra-a"), text("extra-b"))))),
            shell,
        )

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(listOf(text("one"), text("extra-a"), text("extra-b")), applied.document.sections[0].children)
        assertEquals(listOf(text("two")), applied.document.sections[1].children, "other sections are untouched")
    }

    @Test
    fun `UpdateState is applied bookkeeping without structural change`() {
        val base = doc(
            listOf(section("s1", listOf(text("one")))),
            state = listOf(SduiStateBinding(ref = "count", initial = JsonPrimitive(0))),
        )
        val update = SduiPatch.UpdateState(mapOf("count" to JsonPrimitive(5)))

        val outcome = engine.apply(base, patch(listOf(update)), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(base, applied.document, "UpdateState rewrites no section structure")
        assertEquals(listOf(update), applied.applied, "UpdateState entries ride along for the runtime store routing")
    }

    // ------------------------------------------------------------- sequential ops & revisions

    @Test
    fun `sequential ops apply in order against the evolving document`() {
        val patches = listOf(
            SduiPatch.InsertAfter("s2", listOf(section("s4"))),
            SduiPatch.AppendSectionItems("s4", listOf(text("appended"))),
        )

        val outcome = engine.apply(base(), patch(patches), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(listOf("s1", "s2", "s4", "s3"), applied.document.sections.map { it.sectionId })
        assertEquals(listOf(text("appended")), applied.document.sections[2].children, "the append targets the section the insert just added")
        assertEquals(patches, applied.applied)
    }

    @Test
    fun `the applied document keeps the base revision`() {
        val outcome = engine.apply(base(), patch(listOf(SduiPatch.RemoveSection("s3"))), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(7, applied.document.revision, "the server bumps the revision in the next full bundle, not the patch")
    }

    @Test
    fun `an empty patch document applies to an identical document`() {
        val base = base()

        val outcome = engine.apply(base, patch(emptyList()), shell)

        val applied = outcome as? SduiPatchEngine.SduiPatchOutcome.Applied
        assertNotNull(applied)
        assertEquals(base, applied.document)
        assertEquals(emptyList(), applied.applied)
    }

    // ------------------------------------------------------------- rejections

    @Test
    fun `revision mismatch and missing targets are rejected with preserved errors`() {
        val base = base()

        val stale = engine.apply(base, patch(listOf(SduiPatch.RemoveSection("s1")), baseRevision = 6), shell)
        val staleRejected = stale as? SduiPatchEngine.SduiPatchOutcome.Rejected
        assertNotNull(staleRejected, "a stale baseRevision is rejected")
        assertEquals(1, staleRejected.errors.size)
        val mismatch = staleRejected.errors.single()
        assertEquals(SduiValidationIssue.PATCH_REVISION_MISMATCH, mismatch.issue)
        assertEquals("baseRevision", mismatch.path)

        val missingTargets = engine.apply(
            base,
            patch(listOf(SduiPatch.InsertAfter("nope", listOf(section("s9"))), SduiPatch.RemoveSection("also-nope"))),
            shell,
        )
        val rejected = missingTargets as? SduiPatchEngine.SduiPatchOutcome.Rejected
        assertNotNull(rejected)
        assertEquals(2, rejected.errors.size, "every violation is preserved")
        assertTrue(rejected.errors.any { it.issue == SduiValidationIssue.PATCH_TARGET_MISSING && it.path == "patches[0].afterSectionId" })
        assertTrue(rejected.errors.any { it.issue == SduiValidationIssue.PATCH_TARGET_MISSING && it.path == "patches[1].sectionId" })
    }

    @Test
    fun `a post-state TOO_MANY_NODES rejection leaves the base document untouched`() {
        val base = doc(listOf(section("s1")))
        val overflow = SduiPatch.AppendSectionItems("s1", items = List(SduiLimits.MAX_TOTAL_NODES + 1) { Spacer() })

        val outcome = engine.apply(base, patch(listOf(overflow)), shell)

        val rejected = outcome as? SduiPatchEngine.SduiPatchOutcome.Rejected
        assertNotNull(rejected, "the post-state document exceeds the node budget")
        assertTrue(rejected.errors.any { it.issue == SduiValidationIssue.TOO_MANY_NODES })
        assertEquals(0, base.sections[0].children.size, "the immutable base is never mutated by a rejected patch")
    }
}
