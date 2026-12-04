/**
 * Tests for [SduiValidator]: every document rule (ids, budgets, expression/state-ref legality,
 * pagination ranges, experiments, triggers, tables, shell https/route policy, accessibility)
 * plus [SduiValidator.validatePatch] — structural patch checks and post-state validation with
 * its patch-op path remapping. Together these tests trip every [SduiValidationIssue] value.
 */
package com.streamify.sdui.core.validate

import com.streamify.sdui.contract.*
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SduiValidatorTest {

    private val validator = SduiValidator()

    /** The default shell: https-only with one exact and one prefix deep-link entry. */
    private val shell: ShellConfig = ShellConfig(deepLinkAllowlist = listOf("home", "playlist*"), httpsOnly = true)

    /** A shell that allows plain http targets. */
    private val laxShell: ShellConfig = ShellConfig(deepLinkAllowlist = listOf("home"), httpsOnly = false)

    /** A shell with a closed (empty) deep-link allowlist. */
    private val closedShell: ShellConfig = ShellConfig(deepLinkAllowlist = emptyList(), httpsOnly = true)

    // ============================================================= document rules

    @Test
    fun `golden document passes validation`() {
        val result = validate(goldenDoc())
        assertTrue(result.isValid)
        assertEquals(emptyList(), result.errors)
    }

    @Test
    fun `TOO_MANY_SECTIONS past the section budget`() {
        val tooMany = List(SduiLimits.MAX_SECTIONS + 1) { section(id = "s$it") }
        assertSingleIssue(validate(doc(sections = tooMany)), SduiValidationIssue.TOO_MANY_SECTIONS, "sections")
        assertTrue(validate(doc(sections = List(SduiLimits.MAX_SECTIONS) { section(id = "s$it") })).isValid)
    }

    @Test
    fun `TREE_TOO_DEEP past the nesting budget`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(stackToDepth(SduiLimits.MAX_TREE_DEPTH + 1)))))),
            SduiValidationIssue.TREE_TOO_DEEP,
            "sections[0].children[0]" + ".children[0]".repeat(SduiLimits.MAX_TREE_DEPTH),
        )
        // a tree exactly at the limit (leaf at depth MAX_TREE_DEPTH) is still fine
        assertTrue(validate(doc(sections = listOf(section(children = listOf(stackToDepth(SduiLimits.MAX_TREE_DEPTH)))))).isValid)
    }

    @Test
    fun `TOO_MANY_NODES past the node budget`() {
        val tooMany = List(SduiLimits.MAX_TOTAL_NODES + 1) { Spacer() }
        assertSingleIssue(validate(doc(sections = listOf(section(children = tooMany)))), SduiValidationIssue.TOO_MANY_NODES, "sections")
        assertTrue(validate(doc(sections = listOf(section(children = List(SduiLimits.MAX_TOTAL_NODES) { Spacer() })))).isValid)
    }

    @Test
    fun `PAYLOAD_TOO_LARGE past the byte budget`() {
        assertSingleIssue(
            validate(doc(), payloadBytes = SduiLimits.MAX_PAYLOAD_BYTES + 1),
            SduiValidationIssue.PAYLOAD_TOO_LARGE,
            "payload",
        )
        assertTrue(validate(doc(), payloadBytes = SduiLimits.MAX_PAYLOAD_BYTES).isValid)
    }

    @Test
    fun `EXPR_TOO_DEEP for over-deep visibleWhen expressions`() {
        // the visibleWhen depth budget is checked on the whole PREDICATE, so a depth-6 operand
        // expression (one past MAX_EXPR_DEPTH = 5) inside its Compare wrapper already trips
        val overDeep = nodeMeta(visibleWhen = SduiPredicate.Compare(nestedAdd(5), SduiCompareOp.EQ, SduiExpr.BoolLit(true)))
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(Spacer(meta = overDeep)))))),
            SduiValidationIssue.EXPR_TOO_DEEP,
            "sections[0].children[0].meta.visibleWhen",
        )
        val inBudget = nodeMeta(visibleWhen = SduiPredicate.Compare(nestedAdd(3), SduiCompareOp.EQ, SduiExpr.BoolLit(true)))
        assertTrue(validate(doc(sections = listOf(section(children = listOf(Spacer(meta = inBudget)))))).isValid)
    }

    @Test
    fun `BAD_SCREEN_ID for off-grammar screen ids`() {
        assertSingleIssue(validate(doc(screenId = "Home!")), SduiValidationIssue.BAD_SCREEN_ID, "screenId")
        assertSingleIssue(validate(doc(screenId = "1home")), SduiValidationIssue.BAD_SCREEN_ID, "screenId")
    }

    @Test
    fun `BAD_SECTION_ID for off-grammar section ids`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(id = "hero-section")))),
            SduiValidationIssue.BAD_SECTION_ID,
            "sections[0].sectionId",
        )
    }

    @Test
    fun `DUPLICATE_SECTION_ID for repeated section ids`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(id = "hero"), section(id = "hero")))),
            SduiValidationIssue.DUPLICATE_SECTION_ID,
            "sections[1].sectionId",
        )
    }

    @Test
    fun `BAD_NODE_ID and DUPLICATE_NODE_ID for node ids`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(Spacer(meta = nodeMeta(id = "Bad ID"))))))),
            SduiValidationIssue.BAD_NODE_ID,
            "sections[0].children[0].meta.id",
        )
        val dup = nodeMeta(id = "dup")
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(Spacer(meta = dup), Spacer(meta = dup)))))),
            SduiValidationIssue.DUPLICATE_NODE_ID,
            "sections[0].children[1].meta.id",
        )
        // node ids are unique per DOCUMENT, not per section
        assertSingleIssue(
            validate(
                doc(
                    sections = listOf(
                        section(id = "one", children = listOf(Spacer(meta = dup))),
                        section(id = "two", children = listOf(Spacer(meta = dup))),
                    ),
                ),
            ),
            SduiValidationIssue.DUPLICATE_NODE_ID,
            "sections[1].children[0].meta.id",
        )
    }

    @Test
    fun `BAD_STATE_REF for malformed SetState refs`() {
        val button = TokenButton(
            label = SduiText.Literal("Go"),
            action = SduiAction.SetState(ref = "bad ref!", value = SduiExpr.IntLit(1)),
        )
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(button))))),
            SduiValidationIssue.BAD_STATE_REF,
            "sections[0].children[0].action.ref",
        )
    }

    @Test
    fun `UNDECLARED_STATE_REF for refs missing from document state`() {
        val visible = nodeMeta(
            visibleWhen = SduiPredicate.Compare(SduiExpr.StateRef("filters.genre"), SduiCompareOp.EQ, SduiExpr.StringLit("jazz")),
        )
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(Spacer(meta = visible)))))),
            SduiValidationIssue.UNDECLARED_STATE_REF,
            "sections[0].children[0].meta.visibleWhen",
        )
    }

    @Test
    fun `ITEM_REF_OUTSIDE_ITEM_SCOPE for item refs in a plain section`() {
        val visible = nodeMeta(
            visibleWhen = SduiPredicate.Compare(SduiExpr.StateRef("item.playing"), SduiCompareOp.EQ, SduiExpr.BoolLit(true)),
        )
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(Spacer(meta = visible)))))),
            SduiValidationIssue.ITEM_REF_OUTSIDE_ITEM_SCOPE,
            "sections[0].children[0].meta.visibleWhen",
        )
    }

    @Test
    fun `item refs are legal inside itemTemplate and illegal in sibling trees`() {
        val chip = FilterChip(label = SduiText.Literal("Rock"), selectedRef = "item.selected")
        val inTemplate = LocalDataBoundList(sourceKey = "tracks", itemTemplate = listOf(chip))
        assertTrue(validate(doc(sections = listOf(section(children = listOf(inTemplate))))).isValid)

        // the empty/loading trees render outside per-item scope, so the same ref is illegal there
        val inEmptyTree = LocalDataBoundList(sourceKey = "tracks", emptyContent = listOf(chip))
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(inEmptyTree))))),
            SduiValidationIssue.ITEM_REF_OUTSIDE_ITEM_SCOPE,
            "sections[0].children[0].emptyContent[0].selectedRef",
        )
    }

    @Test
    fun `exp refs are legal without a declaration`() {
        val visible = nodeMeta(
            visibleWhen = SduiPredicate.Compare(SduiExpr.StateRef("exp.home_hero"), SduiCompareOp.EQ, SduiExpr.StringLit("treatment")),
        )
        assertTrue(validate(doc(sections = listOf(section(children = listOf(Spacer(meta = visible)))))).isValid)
    }

    @Test
    fun `plain string refs must be declared too`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(ProgressBar(progressRef = "player.progress")))))),
            SduiValidationIssue.UNDECLARED_STATE_REF,
            "sections[0].children[0].progressRef",
        )
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(FilterChip(label = SduiText.Literal("Rock"), selectedRef = "filters.genre")))))),
            SduiValidationIssue.UNDECLARED_STATE_REF,
            "sections[0].children[0].selectedRef",
        )
    }

    @Test
    fun `duplicate state bindings trip BAD_STATE_REF`() {
        val binding = SduiStateBinding(ref = "player.playing", initial = JsonPrimitive(false))
        assertSingleIssue(
            validate(doc(state = listOf(binding, binding))),
            SduiValidationIssue.BAD_STATE_REF,
            "state[1].ref",
        )
    }

    @Test
    fun `BAD_PAGINATION_SPEC for out-of-range numeric fields`() {
        val broken = listOf(
            SduiPaginationSpec(pageSize = 0),
            SduiPaginationSpec(pageSize = 101),
            SduiPaginationSpec(maxPages = 51),
            SduiPaginationSpec(initialPageCount = 0),
            SduiPaginationSpec(maxPages = 2, initialPageCount = 3),
            SduiPaginationSpec(prefetchDistance = -1),
            SduiPaginationSpec(prefetchDistance = 51),
        )
        for (spec in broken) {
            assertSingleIssue(
                validate(doc(sections = listOf(section(pagination = spec)))),
                SduiValidationIssue.BAD_PAGINATION_SPEC,
                "sections[0].pagination",
            )
        }
        assertTrue(validate(doc(sections = listOf(section(pagination = SduiPaginationSpec())))).isValid)
    }

    @Test
    fun `BAD_PAGINATION_SPEC for malformed source keys`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(pagination = SduiPaginationSpec(sourceKey = "Tracks List"))))),
            SduiValidationIssue.BAD_PAGINATION_SPEC,
            "sections[0].pagination",
        )
        // blank source keys are skipped: the runtime derives them from the owning node
        assertTrue(validate(doc(sections = listOf(section(pagination = SduiPaginationSpec(sourceKey = ""))))).isValid)
    }

    @Test
    fun `BAD_EXPERIMENT for empty variants, negative weights and bad names`() {
        val broken = listOf(
            SduiExperimentSpec(name = "hero", variants = emptyList()),
            SduiExperimentSpec(name = "hero", variants = listOf(SduiExperimentVariant(name = "a", weight = -1))),
            SduiExperimentSpec(name = "hero", variants = listOf(SduiExperimentVariant("a"), SduiExperimentVariant("a"))),
            SduiExperimentSpec(name = "hero", variants = listOf(SduiExperimentVariant(" "))),
        )
        for (experiment in broken) {
            assertSingleIssue(validate(doc(experiments = listOf(experiment))), SduiValidationIssue.BAD_EXPERIMENT, "experiments[0]")
        }
        val good = SduiExperimentSpec(
            name = "hero",
            variants = listOf(SduiExperimentVariant("control"), SduiExperimentVariant("treatment")),
        )
        assertTrue(validate(doc(experiments = listOf(good))).isValid)
    }

    @Test
    fun `BAD_TRIGGER for bad ids, blank events and negative timings`() {
        val broken = listOf(
            SduiTriggerSpec(triggerId = "Bad!", event = "screen_view:home"),
            SduiTriggerSpec(triggerId = "welcome", event = " "),
            SduiTriggerSpec(triggerId = "welcome", event = "screen_view:home", cooldownMs = -1L),
            SduiTriggerSpec(triggerId = "welcome", event = "screen_view:home", maxPerDay = -1),
            SduiTriggerSpec(triggerId = "welcome", event = "screen_view:home", minSessionGapMs = -1L),
        )
        for (trigger in broken) {
            assertSingleIssue(validate(doc(triggers = listOf(trigger))), SduiValidationIssue.BAD_TRIGGER, "triggers[0]")
        }
        assertTrue(validate(doc(triggers = listOf(SduiTriggerSpec(triggerId = "welcome", event = "screen_view:home")))).isValid)
    }

    @Test
    fun `BAD_TABLE_VALUE for non-template table values`() {
        val tables = mapOf("promo" to mapOf("title" to SduiText.ResKey("promo_title")))
        assertSingleIssue(validate(doc(tables = tables)), SduiValidationIssue.BAD_TABLE_VALUE, "tables.promo.title")

        val legal = mapOf(
            "promo" to mapOf(
                "title" to SduiText.LocalizedMap(mapOf("en" to "Listen")),
                "tag" to SduiText.Literal("NEW"),
            ),
        )
        assertTrue(validate(doc(tables = legal)).isValid)
    }

    @Test
    fun `BAD_SLOT_KEY and BAD_SOURCE_KEY for off-grammar data keys`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(LocalSlot(slotKey = "Hero Slot")))))),
            SduiValidationIssue.BAD_SLOT_KEY,
            "sections[0].children[0].slotKey",
        )
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(LocalDataBoundList(sourceKey = "New Releases")))))),
            SduiValidationIssue.BAD_SOURCE_KEY,
            "sections[0].children[0].sourceKey",
        )
    }

    @Test
    fun `NON_HTTPS_URL for http targets under an https-only shell`() {
        val artwork = ArtworkImage(artworkUri = "http://cdn.example.com/a.jpg", decorative = true)
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(artwork))))),
            SduiValidationIssue.NON_HTTPS_URL,
            "sections[0].children[0].artworkUri",
        )
        val openHttp = TokenButton(label = SduiText.Literal("Open"), action = SduiAction.OpenUrl(url = "http://example.com"))
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(openHttp))))),
            SduiValidationIssue.NON_HTTPS_URL,
            "sections[0].children[0].action.url",
        )
    }

    @Test
    fun `http targets pass when the shell is not https-only`() {
        val artwork = ArtworkImage(artworkUri = "http://cdn.example.com/a.jpg", decorative = true)
        val openHttp = TokenButton(label = SduiText.Literal("Open"), action = SduiAction.OpenUrl(url = "http://example.com"))
        assertTrue(validate(doc(sections = listOf(section(children = listOf(artwork, openHttp)))), laxShell).isValid)
    }

    @Test
    fun `ROUTE_NOT_ALLOWED for uncovered routes`() {
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(navigateButton("settings")))))),
            SduiValidationIssue.ROUTE_NOT_ALLOWED,
            "sections[0].children[0].action.route",
        )
        // the allowlist is closed: an empty list permits no route at all
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(navigateButton("home"))))), closedShell),
            SduiValidationIssue.ROUTE_NOT_ALLOWED,
            "sections[0].children[0].action.route",
        )
    }

    @Test
    fun `route allowlist matches exact ids and star prefixes`() {
        for (route in listOf("home", "playlist", "playlist/123", "playlist/123/queue")) {
            assertTrue(
                validate(doc(sections = listOf(section(children = listOf(navigateButton(route)))))).isValid,
                "route '$route' should be covered by [home, playlist*]",
            )
        }
        // a trailing star is a prefix pattern with a segment boundary, not a substring match
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(navigateButton("playlistx")))))),
            SduiValidationIssue.ROUTE_NOT_ALLOWED,
            "sections[0].children[0].action.route",
        )
    }

    @Test
    fun `interactive TokenIcon requires a content description`() {
        val bare = TokenIcon(icon = "share", action = SduiAction.Emit(name = "share_tapped"))
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(bare))))),
            SduiValidationIssue.ICON_WITHOUT_CONTENT_DESCRIPTION,
            "sections[0].children[0]",
        )
        val described = TokenIcon(
            icon = "share",
            action = SduiAction.Emit(name = "share_tapped"),
            meta = nodeMeta(a11y = SduiA11ySpec(contentDescription = SduiText.Literal("Share"))),
        )
        assertTrue(validate(doc(sections = listOf(section(children = listOf(described))))).isValid)
        // non-interactive icons are exempt
        assertTrue(validate(doc(sections = listOf(section(children = listOf(TokenIcon(icon = "share")))))).isValid)
    }

    @Test
    fun `non-decorative ArtworkImage requires a content description`() {
        val bare = ArtworkImage(artworkUri = "https://cdn.example.com/a.jpg")
        assertSingleIssue(
            validate(doc(sections = listOf(section(children = listOf(bare))))),
            SduiValidationIssue.ARTWORK_WITHOUT_CONTENT_DESCRIPTION,
            "sections[0].children[0]",
        )
        val decorative = ArtworkImage(artworkUri = "https://cdn.example.com/a.jpg", decorative = true)
        assertTrue(validate(doc(sections = listOf(section(children = listOf(decorative))))).isValid)
        val described = ArtworkImage(artworkUri = "https://cdn.example.com/a.jpg", contentDescription = SduiText.Literal("Cover art"))
        assertTrue(validate(doc(sections = listOf(section(children = listOf(described))))).isValid)
    }

    // ============================================================= patch rules

    @Test
    fun `patch must target the base screen and revision`() {
        assertSingleIssue(
            validatePatch(patch(patches = emptyList(), baseRevision = 4)),
            SduiValidationIssue.PATCH_REVISION_MISMATCH,
            "baseRevision",
        )
        assertSingleIssue(
            validatePatch(patch(patches = emptyList(), screenId = "other")),
            SduiValidationIssue.PATCH_TARGET_MISSING,
            "screenId",
        )
    }

    @Test
    fun `PATCH_TARGET_MISSING for an unknown insert anchor`() {
        val op = SduiPatch.InsertAfter(afterSectionId = "ghost", sections = listOf(section(id = "fresh")))
        assertSingleIssue(
            validatePatch(patch(listOf(op))),
            SduiValidationIssue.PATCH_TARGET_MISSING,
            "patches[0].afterSectionId",
        )
    }

    @Test
    fun `empty insert anchor appends at the end`() {
        val op = SduiPatch.InsertAfter(afterSectionId = "", sections = listOf(section(id = "tail")))
        assertTrue(validatePatch(patch(listOf(op))).isValid)
    }

    @Test
    fun `PATCH_TOO_MANY_SECTIONS for an oversized single insert`() {
        val op = SduiPatch.InsertAfter(
            afterSectionId = "hero",
            sections = List(SduiLimits.MAX_SECTIONS_PER_PATCH + 1) { section(id = "n$it") },
        )
        val result = validatePatch(patch(listOf(op)))
        // one error for the op itself, one for the document-wide total
        assertEquals(setOf("patches[0].sections", "patches"), result.errors.map { it.path }.toSet())
        assertTrue(result.errors.all { it.issue == SduiValidationIssue.PATCH_TOO_MANY_SECTIONS })
    }

    @Test
    fun `PATCH_TOO_MANY_SECTIONS for the document-wide insert total`() {
        // two ops of 6 sections each are individually inside the budget, 12 in total is not
        val patches = listOf(
            SduiPatch.InsertAfter(afterSectionId = "hero", sections = List(6) { section(id = "a$it") }),
            SduiPatch.InsertAfter(afterSectionId = "hero", sections = List(6) { section(id = "b$it") }),
        )
        assertSingleIssue(validatePatch(patch(patches)), SduiValidationIssue.PATCH_TOO_MANY_SECTIONS, "patches")
    }

    @Test
    fun `PATCH_ID_CONFLICT when an inserted id collides with a survivor`() {
        val op = SduiPatch.InsertAfter(afterSectionId = "hero", sections = listOf(section(id = "tracks")))
        val result = validatePatch(patch(listOf(op)))
        assertTrue(result.errors.any { it.issue == SduiValidationIssue.PATCH_ID_CONFLICT && it.path == "patches[0].sections[0].sectionId" })
        // the post-state (two "tracks" sections) surfaces the duplicate as well
        assertTrue(result.errors.any { it.issue == SduiValidationIssue.DUPLICATE_SECTION_ID })
    }

    @Test
    fun `PATCH_ID_CONFLICT when a replace changes the section id`() {
        val op = SduiPatch.ReplaceSection(sectionId = "hero", section = section(id = "renamed"))
        assertSingleIssue(
            validatePatch(patch(listOf(op))),
            SduiValidationIssue.PATCH_ID_CONFLICT,
            "patches[0].section.sectionId",
        )
    }

    @Test
    fun `PATCH_TARGET_MISSING for unknown or already-removed targets`() {
        assertSingleIssue(
            validatePatch(patch(listOf(SduiPatch.RemoveSection(sectionId = "ghost")))),
            SduiValidationIssue.PATCH_TARGET_MISSING,
            "patches[0].sectionId",
        )
        // targets evolve op by op: once "tracks" is removed it is no longer addressable
        val sequential = listOf(SduiPatch.RemoveSection(sectionId = "tracks"), SduiPatch.RemoveSection(sectionId = "tracks"))
        assertSingleIssue(
            validatePatch(patch(sequential)),
            SduiValidationIssue.PATCH_TARGET_MISSING,
            "patches[1].sectionId",
        )
    }

    @Test
    fun `appending past the node budget surfaces TOO_MANY_NODES`() {
        val base = doc(sections = listOf(section(id = "grid", children = List(SduiLimits.MAX_TOTAL_NODES - 10) { Spacer() })))
        val op = SduiPatch.AppendSectionItems(sectionId = "grid", items = List(11) { Spacer() })
        assertSingleIssue(validatePatch(patch(listOf(op)), base), SduiValidationIssue.TOO_MANY_NODES, "sections")
    }

    @Test
    fun `BAD_STATE_REF for undeclared UpdateState refs`() {
        val op = SduiPatch.UpdateState(updates = mapOf("unknown.ref" to JsonPrimitive(1)))
        assertSingleIssue(
            validatePatch(patch(listOf(op))),
            SduiValidationIssue.BAD_STATE_REF,
            "patches[0].updates.unknown.ref",
        )
        // pinned impl behavior: exp.- AND item.-prefixed refs pass the patch-level declaration
        // check (item-scope writes are only rejected in SetState actions, not in UpdateState)
        val prefixed = SduiPatch.UpdateState(
            updates = mapOf("exp.hero" to JsonPrimitive("treatment"), "item.title" to JsonPrimitive("x")),
        )
        assertTrue(validatePatch(patch(listOf(prefixed))).isValid)
    }

    @Test
    fun `a well-formed patch validates`() {
        val patches = listOf(
            SduiPatch.InsertAfter(
                afterSectionId = "hero",
                sections = listOf(section(id = "fresh", children = listOf(TokenText(text = SduiText.Literal("New"))))),
            ),
            SduiPatch.ReplaceSection(sectionId = "hero", section = section(id = "hero", children = listOf(Spacer()))),
            SduiPatch.UpdateState(updates = mapOf("player.playing" to JsonPrimitive(true))),
            SduiPatch.AppendSectionItems(sectionId = "tracks", items = listOf(Spacer())),
        )
        assertTrue(validatePatch(patch(patches)).isValid)
    }

    @Test
    fun `post-state violations are remapped to the introducing patch op`() {
        val bad = section(
            id = "bad",
            children = listOf(ArtworkImage(artworkUri = "http://cdn.example.com/x.jpg", decorative = true)),
        )
        val op = SduiPatch.InsertAfter(afterSectionId = "hero", sections = listOf(bad))
        assertSingleIssue(
            validatePatch(patch(listOf(op))),
            SduiValidationIssue.NON_HTTPS_URL,
            "patches[0].sections[0].children[0].artworkUri",
        )
    }

    // ============================================================= builders and helpers

    /** A broad but fully valid document exercising most node families and document wiring. */
    private fun goldenDoc(): SduiScreenDocument = doc(
        revision = 3,
        state = listOf(
            SduiStateBinding(ref = "player.playing", initial = JsonPrimitive(false)),
            SduiStateBinding(ref = "player.progress", initial = JsonPrimitive(0.25)),
        ),
        experiments = listOf(
            SduiExperimentSpec(name = "hero", variants = listOf(SduiExperimentVariant("control"), SduiExperimentVariant("treatment"))),
        ),
        triggers = listOf(SduiTriggerSpec(triggerId = "welcome", event = "screen_view:home")),
        tables = mapOf("promo" to mapOf("title" to SduiText.LocalizedMap(mapOf("en" to "Listen")))),
        sections = listOf(
            section(
                id = "hero",
                children = listOf(
                    HeroCollapseHeader(title = SduiText.Literal("Streamify"), artworkUri = "https://cdn.example.com/hero.jpg"),
                    TokenButton(label = SduiText.Literal("Play"), action = SduiAction.Navigate(route = "home")),
                    TokenIcon(
                        icon = "share",
                        action = SduiAction.Emit(name = "share_tapped"),
                        meta = nodeMeta(a11y = SduiA11ySpec(contentDescription = SduiText.Literal("Share"))),
                    ),
                    ProgressBar(progressRef = "player.progress"),
                ),
            ),
            section(
                id = "tracks",
                children = listOf(
                    LocalDataBoundList(
                        sourceKey = "tracks",
                        itemTemplate = listOf(FilterChip(label = SduiText.Literal("Chip"), selectedRef = "item.selected")),
                    ),
                    ArtworkImage(artworkUri = "https://cdn.example.com/a.jpg", contentDescription = SduiText.Literal("Cover art")),
                ),
            ),
        ),
    )

    /** The patch-test base: two sections plus one declared state ref, revision 3. */
    private fun baseDoc(): SduiScreenDocument = doc(
        revision = 3,
        sections = listOf(
            section(id = "hero", children = listOf(Spacer())),
            section(id = "tracks"),
        ),
        state = listOf(SduiStateBinding(ref = "player.playing", initial = JsonPrimitive(false))),
    )

    private fun doc(
        screenId: String = "home",
        revision: Int = 3,
        sections: List<SduiSection> = listOf(section()),
        state: List<SduiStateBinding> = emptyList(),
        experiments: List<SduiExperimentSpec> = emptyList(),
        triggers: List<SduiTriggerSpec> = emptyList(),
        tables: Map<String, Map<String, SduiText>> = emptyMap(),
    ): SduiScreenDocument = SduiScreenDocument(
        schemaVersion = 1,
        screenId = screenId,
        revision = revision,
        state = state,
        experiments = experiments,
        triggers = triggers,
        tables = tables,
        sections = sections,
    )

    private fun section(
        id: String = "hero",
        children: List<SduiNode> = emptyList(),
        pagination: SduiPaginationSpec? = null,
    ): SduiSection = SduiSection(sectionId = id, children = children, pagination = pagination)

    private fun nodeMeta(
        id: String? = null,
        visibleWhen: SduiPredicate? = null,
        a11y: SduiA11ySpec? = null,
    ): SduiNodeMeta = SduiNodeMeta(id = id, a11y = a11y, visibleWhen = visibleWhen)

    private fun navigateButton(route: String): SduiNode =
        TokenButton(label = SduiText.Literal("Go"), action = SduiAction.Navigate(route = route))

    /** A VStack chain whose leaf sits at [leafDepth] (section children are depth 1). */
    private fun stackToDepth(leafDepth: Int): SduiNode {
        var node: SduiNode = Spacer()
        repeat(leafDepth - 1) { node = VStack(children = listOf(node)) }
        return node
    }

    /** Left-nested ADD chain [levels] operator levels deep (structural depth [levels] + 1). */
    private fun nestedAdd(levels: Int): SduiExpr {
        var expr: SduiExpr = SduiExpr.IntLit(1)
        repeat(levels) { expr = SduiExpr.Binary(SduiBinaryOp.ADD, expr, SduiExpr.IntLit(2)) }
        return expr
    }

    private fun validate(
        target: SduiScreenDocument,
        config: ShellConfig = shell,
        payloadBytes: Int = 0,
    ): SduiValidationResult = validator.validateDocument(target, config, payloadBytes)

    private fun patch(
        patches: List<SduiPatch>,
        baseRevision: Int = 3,
        screenId: String = "home",
    ): SduiPatchDocument = SduiPatchDocument(screenId = screenId, baseRevision = baseRevision, patches = patches)

    private fun validatePatch(
        target: SduiPatchDocument,
        base: SduiScreenDocument = baseDoc(),
        config: ShellConfig = shell,
    ): SduiValidationResult = validator.validatePatch(target, base, config)

    /** Asserts the result carries exactly one error, with the expected issue and path. */
    private fun assertSingleIssue(result: SduiValidationResult, issue: SduiValidationIssue, path: String) {
        assertEquals(1, result.errors.size, "expected exactly one error but got: ${result.errors}")
        val error = result.errors.first()
        assertEquals(issue, error.issue, "unexpected issue at '${error.path}': ${error.message}")
        assertEquals(path, error.path, "unexpected path for $issue")
    }

    @Test
    fun `rejects userinfo spoofing, dot-dot traversal, and admin routes`() {
        val spoofed = baseDoc(
            sections = listOf(
                section(
                    children = listOf(
                        TokenButton(
                            label = SduiText.Literal("Go"),
                            action = SduiAction.OpenUrl("https://streamify.app@evil.com/phish"),
                        ),
                    ),
                ),
            ),
        )
        assertSingleIssue(validate(spoofed), SduiValidationIssue.INSECURE_URL, "sections[0].children[0].action.url")

        val traversal = baseDoc(
            sections = listOf(
                section(
                    children = listOf(
                        TokenButton(
                            label = SduiText.Literal("Go"),
                            action = SduiAction.OpenUrl("https://streamify.app/a/../b"),
                        ),
                    ),
                ),
            ),
        )
        assertSingleIssue(validate(traversal), SduiValidationIssue.INSECURE_URL, "sections[0].children[0].action.url")

        val adminRoute = baseDoc(
            sections = listOf(section(children = listOf(navigateButton("admin")))),
        )
        assertSingleIssue(
            validate(adminRoute, shell.copy(deepLinkAllowlist = listOf("admin", "home"))),
            SduiValidationIssue.DISALLOWED_ROUTE,
            "sections[0].children[0].action.route",
        )
    }
}
