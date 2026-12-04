/**
 * Tests for the type-safe DSL: a full realistic screen compiled through the DSL equals the
 * same document hand-built with the contract constructors (field-for-field deep equality),
 * nested container accumulation, every compiler rule throwing [SduiDslException] with precise
 * messages, the expr/predicate/action/text factories, and the scope-type guarantee that
 * container blocks cannot declare document-level content.
 *
 * [GoldenScreens] at the bottom is shared by the other studio test suites (canonical JSON,
 * validator runner, schema diff, envelope signer) as the one golden payload.
 */
package com.streamify.sdui.studio.dsl

import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ArtworkShapeToken
import com.streamify.sdui.contract.BadgePill
import com.streamify.sdui.contract.BoxOverlay
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.ElevationToken
import com.streamify.sdui.contract.FilterChip
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.GradientBanner
import com.streamify.sdui.contract.Grid
import com.streamify.sdui.contract.HStack
import com.streamify.sdui.contract.HeroCollapseHeader
import com.streamify.sdui.contract.HorizontalCarousel
import com.streamify.sdui.contract.LocalDataBoundList
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.ProgressBar
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiA11ySpec
import com.streamify.sdui.contract.SduiAlignment
import com.streamify.sdui.contract.SduiBinaryOp
import com.streamify.sdui.contract.SduiButtonStyle
import com.streamify.sdui.contract.SduiChromeSpec
import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiContentScale
import com.streamify.sdui.contract.SduiEdgeInsets
import com.streamify.sdui.contract.SduiEntryMode
import com.streamify.sdui.contract.SduiExperimentSpec
import com.streamify.sdui.contract.SduiExperimentVariant
import com.streamify.sdui.contract.SduiGradientDirection
import com.streamify.sdui.contract.SduiLiveRegion
import com.streamify.sdui.contract.SduiMediaCardVariant
import com.streamify.sdui.contract.SduiMotionTier
import com.streamify.sdui.contract.SduiNodeMeta
import com.streamify.sdui.contract.SduiOverlayDetent
import com.streamify.sdui.contract.SduiOverlayPresentation
import com.streamify.sdui.contract.SduiOverlaySpec
import com.streamify.sdui.contract.SduiPaginationSpec
import com.streamify.sdui.contract.SduiPluralForms
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiSemanticRole
import com.streamify.sdui.contract.SduiStateBinding
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.SduiTextOverflow
import com.streamify.sdui.contract.SduiTriggerSpec
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiUnaryOp
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.Spacer
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenIcon
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.contract.TypoToken
import com.streamify.sdui.contract.VStack
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SduiDslTest {

    // --------------------------------------------------------------------- structural equality

    @Test
    fun `a full realistic screen compiles to the hand-built document field for field`() {
        assertEquals(GoldenScreens.homeScreenHandBuilt(), GoldenScreens.homeScreen())
    }

    @Test
    fun `nested containers accumulate children in declaration order`() {
        val document = sduiScreen("nested") {
            section("s") {
                glassCard(elevation = ElevationToken.LEVEL_2) {
                    vStack(spacing = 4) {
                        tokenText(lit("a"))
                        tokenButton(label = lit("b"), action = emitEvent("x"))
                    }
                }
            }
        }
        val card = document.sections[0].children[0] as GlassCard
        val stack = card.children[0] as VStack
        assertEquals(4, stack.spacing)
        assertEquals(null, stack.alignment)
        assertEquals(SduiNodeMeta(), stack.meta)
        assertEquals(2, stack.children.size)
        assertTrue(stack.children[0] is TokenText)
        assertTrue(stack.children[1] is TokenButton)
        assertEquals(ElevationToken.LEVEL_2, card.elevation)
    }

    @Test
    fun `leaf builders default to the contract defaults`() {
        val document = sduiScreen("defaults") {
            section("s") {
                spacer()
                tokenText(lit("x"))
                progressBar()
                mediaCard("m")
                trackRow("t")
            }
        }
        val children = document.sections[0].children
        assertEquals(Spacer(heightDp = null, widthDp = null, meta = SduiNodeMeta()), children[0])
        assertEquals(TokenText(text = SduiText.Literal("x"), meta = SduiNodeMeta()), children[1])
        assertEquals(ProgressBar(progressRef = null, color = null, trackColor = null, meta = SduiNodeMeta()), children[2])
        val mediaCard = children[3] as MediaCard
        assertEquals(SduiNodeMeta(), mediaCard.meta)
        val trackRow = children[4] as TrackRow
        assertTrue(trackRow.showArtwork)
        assertFalse(trackRow.showIndex)
        assertEquals(SduiNodeMeta(), trackRow.meta)
    }

    @Test
    fun `trailing lambdas populate localSlot fallback and localDataBoundList itemTemplate`() {
        val document = sduiScreen("trailing") {
            section("s") {
                localSlot("k") { tokenText(lit("fb")) }
                localDataBoundList("src") { tokenText(lit("item")) }
            }
        }
        val children = document.sections[0].children
        val slot = children[0] as LocalSlot
        assertEquals(1, slot.fallback.size)
        assertTrue(slot.fallback[0] is TokenText)
        assertTrue(slot.loadingContent.isEmpty())
        assertTrue(slot.emptyContent.isEmpty())
        val list = children[1] as LocalDataBoundList
        assertEquals(1, list.itemTemplate.size)
        assertTrue(list.itemTemplate[0] is TokenText)
        assertTrue(list.emptyContent.isEmpty())
        assertTrue(list.loadingContent.isEmpty())
    }

    @Test
    fun `meta and a11y builders populate SduiNodeMeta`() {
        val document = sduiScreen("meta") {
            section("s") {
                tokenButton(
                    label = lit("Go"),
                    action = navigate("home"),
                    meta = {
                        id("b1")
                        testTag("b1_tag")
                        // visibleWhen takes a predicate, not a raw boolean expression
                        visibleWhen(eq(ref("flag"), bool(true)))
                        a11y {
                            role(SduiSemanticRole.BUTTON)
                            contentDescription(lit("Go"))
                            stateDescription(lit("off"))
                            heading()
                            liveRegion(SduiLiveRegion.ASSERTIVE)
                        }
                    },
                )
            }
        }
        val button = document.sections[0].children[0] as TokenButton
        assertEquals(
            SduiNodeMeta(
                id = "b1",
                a11y = SduiA11ySpec(
                    role = SduiSemanticRole.BUTTON,
                    contentDescription = SduiText.Literal("Go"),
                    stateDescription = SduiText.Literal("off"),
                    heading = true,
                    liveRegion = SduiLiveRegion.ASSERTIVE,
                ),
                visibleWhen = SduiPredicate.Compare(
                    SduiExpr.StateRef("flag"),
                    SduiCompareOp.EQ,
                    SduiExpr.BoolLit(true),
                ),
                testTag = "b1_tag",
            ),
            button.meta,
        )
    }

    // --------------------------------------------------------------------- compiler rules

    @Test
    fun `duplicate section ids throw with the id in the message`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                section("hero") {}
                section("hero") {}
            }
        }
        assertTrue(error.message!!.contains("duplicate section id 'hero'"))
    }

    @Test
    fun `an overlay section id colliding with a section id throws`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                section("upsell") {}
                overlay(sectionId = "upsell") {}
            }
        }
        assertTrue(error.message!!.contains("duplicate section id 'upsell'"))
        assertTrue(error.message!!.contains("overlay.section"))
    }

    @Test
    fun `declaring the overlay twice throws`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                overlay {}
                overlay {}
            }
        }
        assertTrue(error.message!!.contains("at most once"))
    }

    @Test
    fun `duplicate node meta ids across sections throw with both paths`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                section("a") { tokenText(lit("x"), meta = { id("dup") }) }
                section("b") { vStack { tokenText(lit("y"), meta = { id("dup") }) } }
            }
        }
        assertTrue(error.message!!.contains("duplicate node id 'dup'"))
        assertTrue(error.message!!.contains("first declared at 'sections[0].children[0]'"))
        assertTrue(error.message!!.contains("sections[1].children[0].children[0]'"))
    }

    @Test
    fun `id grammars are enforced at build time`() {
        assertTrue(
            assertFailsWith<SduiDslException> { sduiScreen("Bad-Id") {} }.message!!.contains("screen id 'Bad-Id'"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> { sduiScreen("ok") { section("1bad") {} } }.message!!.contains("SECTION_ID"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> {
                sduiScreen("ok") { section("s") { tokenText(lit("x"), meta = { id("Bad-Id") }) } }
            }.message!!.contains("NODE_ID"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> {
                sduiScreen("ok") { section("s") { localSlot("Bad Key") {} } }
            }.message!!.contains("SLOT_KEY"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> {
                sduiScreen("ok") { section("s") { localDataBoundList("Bad-Key") { tokenText(lit("x")) } } }
            }.message!!.contains("SOURCE_KEY"),
        )
        assertTrue(
            // the trailing lambda IS the itemTemplate, so omitting it leaves the template empty
            assertFailsWith<SduiDslException> {
                sduiScreen("ok") { section("s") { localDataBoundList("recent") } }
            }.message!!.contains("non-empty itemTemplate"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> { sduiScreen("ok") { state("bad ref!") } }.message!!.contains("STATE_REF"),
        )
        assertTrue(
            assertFailsWith<SduiDslException> {
                sduiScreen("ok") { section("s") { pagination(sourceKey = "Bad Key") } }
            }.message!!.contains("SOURCE_KEY"),
        )
    }

    @Test
    fun `a variant-less experiment throws`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") { experiment("home_hero") {} }
        }
        assertTrue(error.message!!.contains("experiment 'home_hero'"))
    }

    @Test
    fun `table entries must be LocalizedMap or Literal`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                table("cta") {
                    entry("upgrade", res("upgrade_key"))
                }
            }
        }
        assertTrue(error.message!!.contains("table 'cta' entry 'upgrade'"))
        assertTrue(error.message!!.contains("res"))
    }

    @Test
    fun `duplicate table ids throw`() {
        val error = assertFailsWith<SduiDslException> {
            sduiScreen("home") {
                table("cta") { entry("k", lit("v")) }
                table("cta") { entry("k2", lit("v2")) }
            }
        }
        assertTrue(error.message!!.contains("duplicate table id 'cta'"))
    }

    // --------------------------------------------------------------------- scope types

    @Test
    fun `container scopes cannot declare document-level content`() {
        // Compile-time guarantee: section/table/experiment/state/trigger/overlay exist ONLY on
        // SduiScreenBuilder. Inside a container block the receiver is SduiNodeContainerBuilder,
        // which exposes exactly the 20 node builders — so e.g.
        //     glassCard { section("nested") {} }
        // does not compile (unresolved reference). This is the runtime mirror of that guarantee:
        val containerType = SduiNodeContainerBuilder::class.java
        val sectionScopeType = SduiSectionBuilder::class.java
        val screenScopeType = SduiScreenBuilder::class.java
        for (documentScoped in listOf("section", "table", "experiment", "state", "trigger", "overlay")) {
            assertFalse(
                containerType.methods.any { it.name == documentScoped },
                "$documentScoped must not exist on container scopes",
            )
            assertFalse(
                sectionScopeType.methods.any { it.name == documentScoped },
                "$documentScoped must not exist on section scopes",
            )
            assertTrue(
                screenScopeType.methods.any { it.name == documentScoped },
                "$documentScoped must exist on the screen scope",
            )
        }
    }

    // --------------------------------------------------------------------- factories

    @Test
    fun `expr operator sugar builds the matching binary ops`() {
        assertEquals(SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.IntLit(1), SduiExpr.IntLit(2)), int(1) + int(2))
        assertEquals(SduiExpr.Binary(SduiBinaryOp.SUB, SduiExpr.IntLit(5), SduiExpr.IntLit(2)), int(5) - int(2))
        assertEquals(SduiExpr.Binary(SduiBinaryOp.MUL, SduiExpr.IntLit(2), SduiExpr.IntLit(3)), int(2) * int(3))
        assertEquals(SduiExpr.Binary(SduiBinaryOp.DIV, SduiExpr.IntLit(7), SduiExpr.IntLit(2)), int(7) / int(2))
        assertEquals(SduiExpr.Binary(SduiBinaryOp.MOD, SduiExpr.IntLit(7), SduiExpr.IntLit(2)), int(7) % int(2))
        assertEquals(
            SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.StringLit("a"), SduiExpr.StringLit("b")),
            str("a") + str("b"),
            "string concat rides the ADD op",
        )
        assertEquals(SduiExpr.Binary(SduiBinaryOp.MIN, SduiExpr.IntLit(1), SduiExpr.IntLit(2)), min(int(1), int(2)))
        assertEquals(SduiExpr.Binary(SduiBinaryOp.MAX, SduiExpr.IntLit(1), SduiExpr.IntLit(2)), max(int(1), int(2)))
        assertEquals(SduiExpr.Unary(SduiUnaryOp.NEG, SduiExpr.IntLit(1)), unary(SduiUnaryOp.NEG, int(1)))
        assertEquals(SduiExpr.ListLit(listOf(SduiExpr.IntLit(1), SduiExpr.IntLit(2))), listLit(int(1), int(2)))
        assertEquals(SduiExpr.NullLit, nullLit())
        assertEquals(SduiExpr.DoubleLit(1.5), dbl(1.5))
    }

    @Test
    fun `logical coalesce and not sugar build the right shapes`() {
        assertEquals(
            SduiExpr.Binary(SduiBinaryOp.AND, SduiExpr.StateRef("a"), SduiExpr.BoolLit(true)),
            ref("a") and bool(true),
        )
        assertEquals(
            SduiExpr.Binary(SduiBinaryOp.OR, SduiExpr.StateRef("a"), SduiExpr.BoolLit(false)),
            ref("a") or bool(false),
        )
        assertEquals(
            SduiExpr.Binary(SduiBinaryOp.COALESCE, SduiExpr.StateRef("a"), SduiExpr.IntLit(0)),
            ref("a") coalesce int(0),
        )
        assertEquals(SduiExpr.Unary(SduiUnaryOp.NOT, SduiExpr.StateRef("flag")), not(ref("flag")))
        assertEquals(
            SduiPredicate.Not(SduiPredicate.Compare(SduiExpr.StateRef("a"), SduiCompareOp.EQ, SduiExpr.IntLit(1))),
            not(eq(ref("a"), int(1))),
        )
    }

    @Test
    fun `predicate factories map to the right compare ops`() {
        val l = ref("l")
        val r = ref("r")
        fun compare(op: SduiCompareOp) = SduiPredicate.Compare(SduiExpr.StateRef("l"), op, SduiExpr.StateRef("r"))
        assertEquals(compare(SduiCompareOp.EQ), eq(l, r))
        assertEquals(compare(SduiCompareOp.NE), ne(l, r))
        assertEquals(compare(SduiCompareOp.LT), lt(l, r))
        assertEquals(compare(SduiCompareOp.LE), le(l, r))
        assertEquals(compare(SduiCompareOp.GT), gt(l, r))
        assertEquals(compare(SduiCompareOp.GE), ge(l, r))
        assertEquals(
            SduiPredicate.Compare(int(1), SduiCompareOp.IN, listLit(int(1), int(2))),
            inList(int(1), listLit(int(1), int(2))),
        )
        assertEquals(
            SduiPredicate.Compare(int(1), SduiCompareOp.NOT_IN, listLit(int(1), int(2))),
            notIn(int(1), listLit(int(1), int(2))),
        )
        assertEquals(compare(SduiCompareOp.STARTS_WITH), startsWith(l, r))
        assertEquals(compare(SduiCompareOp.ENDS_WITH), endsWith(l, r))
        assertEquals(compare(SduiCompareOp.CONTAINS), contains(l, r))
        assertEquals(
            SduiPredicate.AllOf(listOf(compare(SduiCompareOp.EQ), compare(SduiCompareOp.NE))),
            allOf(eq(l, r), ne(l, r)),
        )
        assertEquals(
            SduiPredicate.AnyOf(listOf(compare(SduiCompareOp.EQ), compare(SduiCompareOp.NE))),
            anyOf(eq(l, r), ne(l, r)),
        )
    }

    @Test
    fun `text factories build the right SduiText variants`() {
        assertEquals(SduiText.Literal("x"), lit("x"))
        assertEquals(SduiText.ResKey("k", listOf(SduiExpr.StateRef("a"))), res("k", ref("a")))
        assertEquals(
            SduiText.LocalizedMap(linkedMapOf("en-US" to "Hello", "de-DE" to "Hallo")),
            localized("en-US" to "Hello", "de-DE" to "Hallo"),
        )
        assertEquals(
            SduiText.TableRef("cta", "upgrade", listOf(SduiExpr.StateRef("user.name"))),
            tableText("cta", "upgrade", ref("user.name")),
        )
        assertEquals(
            SduiText.Plural(
                countRef = "track_count",
                forms = SduiPluralForms(one = "1 track", other = "{count} tracks"),
                argName = "count",
            ),
            plural("track_count", one = "1 track", other = "{count} tracks"),
        )
    }

    @Test
    fun `action factories build the right SduiAction variants`() {
        val payload = buildJsonObject {
            put("source", "studio")
            put("count", 3)
        }
        assertEquals(SduiAction.Navigate("search", SduiEntryMode.MODAL), navigate("search", SduiEntryMode.MODAL))
        assertEquals(SduiAction.Navigate("search", null), navigate("search"))
        assertEquals(
            SduiAction.OpenUrl("https://streamify.example", external = true),
            openUrl("https://streamify.example"),
        )
        assertEquals(
            SduiAction.OpenUrl("https://streamify.example", external = false),
            openUrl("https://streamify.example", external = false),
        )
        assertEquals(SduiAction.Emit("evt", payload), emitEvent("evt", payload))
        assertEquals(SduiAction.Emit("evt", null), emitEvent("evt"))
        assertEquals(SduiAction.SetState("filters.genre", SduiExpr.StringLit("rock")), setState("filters.genre", str("rock")))
        assertEquals(SduiAction.CopyToClipboard(SduiText.Literal("copy me")), copyText(lit("copy me")))
        assertEquals(SduiAction.Custom("acustom", payload), customAction("acustom", payload))
    }
}

/**
 * The golden payload shared by all studio test suites: a realistic "home" screen exercising
 * every document feature and 15 of the 20 node types, hand-built and DSL-built. The hand-built
 * twin is the field-for-field equality oracle for the DSL.
 */
internal object GoldenScreens {

    /** Shell policy that makes the golden screen fully valid. */
    fun homeShell(): ShellConfig = ShellConfig(
        schemaVersion = 1,
        deepLinkAllowlist = listOf("home", "search", "playlist*"),
        httpsOnly = true,
    )

    /** The golden screen, authored through the DSL. */
    fun homeScreen(): SduiScreenDocument = sduiScreen("home", schemaVersion = 3, revision = 7) {
        title(localized("en-US" to "Home", "de-DE" to "Start"))
        entryMode(SduiEntryMode.PUSH)
        chrome {
            title(res("nav_home"))
            backgroundColor(ColorToken.BACKGROUND)
            motionTier(SduiMotionTier.STANDARD)
        }
        overlay(
            sectionId = "upsell_sheet",
            presentation = SduiOverlayPresentation.BOTTOM_SHEET,
            initialDetent = SduiOverlayDetent.HALF,
            dismissible = true,
        ) {
            title(localized("en-US" to "Go Premium"))
            tokenButton(
                label = tableText("cta", "upgrade", ref("user.name")),
                action = navigate("playlist/premium", SduiEntryMode.MODAL),
                style = SduiButtonStyle.FILLED,
            )
        }
        state("user.name", SduiStateScope.PROFILE_PERSISTED, JsonPrimitive("listener"))
        state("filters.genre", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive("rock"))
        state("track_count", initial = JsonPrimitive(0))
        experiment("home_hero", salt = "h3ro") {
            variant("control")
            variant("bold", weight = 3)
        }
        trigger("refresh_prompt", "screen_view:home") {
            conditions(allOf(eq(ref("track_count"), int(0))))
            cooldownMs(60_000L)
            maxPerDay(2)
            minSessionGapMs(1_800_000L)
        }
        table("cta") {
            entry("upgrade", localized("en-US" to "Upgrade {0}", "de-DE" to "Upgrade {0}"))
            entry("tag", lit("NEW"))
        }
        section("hero") {
            title(lit("Featured"))
            heroCollapseHeader(
                title = localized("en-US" to "Made for you"),
                subtitle = plural("track_count", one = "1 track", other = "{count} tracks"),
                artworkUri = "https://cdn.streamify.example/hero.jpg",
                heroKey = "hero_art",
            )
            gradientBanner(
                colors = listOf(ColorToken.PRIMARY, ColorToken.TERTIARY),
                direction = SduiGradientDirection.DIAGONAL,
                action = openUrl("https://streamify.example/premium"),
            ) {
                tokenText(lit("Summer Sale"), typo = TypoToken.HEADLINE_MEDIUM, color = ColorToken.ON_PRIMARY)
            }
        }
        section("quick_picks") {
            stickyHeader()
            pagination(sourceKey = "recent", pageSize = 20, maxPages = 10, initialPageCount = 1, prefetchDistance = 4)
            triggerId("refresh_prompt")
            a11y {
                role(SduiSemanticRole.LIST)
                mergeDescendants()
            }
            horizontalCarousel(itemSpacing = 8, peekStartDp = 16, peekEndDp = 16, snap = true) {
                mediaCard("album:1", SduiMediaCardVariant.COMPACT, heroKey = "album_1")
                mediaCard("playlist:2", variant = SduiMediaCardVariant.WIDE)
            }
        }
        section("shelf") {
            glassCard(elevation = ElevationToken.LEVEL_3, cornerRadiusDp = 24, action = emitEvent("sdui.shelf_open")) {
                vStack(
                    spacing = 8,
                    alignment = SduiAlignment.START,
                    padding = SduiEdgeInsets(start = 12, top = 12, end = 12, bottom = 12),
                ) {
                    tokenText(
                        text = tableText("cta", "tag"),
                        typo = TypoToken.LABEL_LARGE,
                        color = ColorToken.ON_SECONDARY_CONTAINER,
                        maxLines = 1,
                        overflow = SduiTextOverflow.ELLIPSIS,
                        meta = {
                            id("shelf_title")
                            testTag("shelf_title_tag")
                        },
                    )
                    hStack(spacing = 4) {
                        filterChip(
                            label = lit("Rock"),
                            selectedRef = "filters.genre",
                            action = setState("filters.genre", str("rock")),
                            leadingIcon = "genre_rock",
                        )
                        badgePill(lit("NEW"), ColorToken.SUCCESS)
                        progressBar(
                            progressRef = "track_count",
                            color = ColorToken.PRIMARY,
                            trackColor = ColorToken.SURFACE_VARIANT,
                        )
                    }
                    tokenButton(
                        label = res("cta_upgrade", ref("user.name")),
                        action = navigate("search"),
                        style = SduiButtonStyle.TONAL,
                        icon = "sparkle",
                        enabledWhen = not(eq(ref("track_count"), int(0))),
                    )
                    tokenIcon(
                        icon = "close",
                        sizeDp = 24,
                        tint = ColorToken.ON_SURFACE,
                        action = copyText(lit("Share this shelf")),
                        meta = {
                            id("shelf_close")
                            a11y { contentDescription(lit("Close the shelf")) }
                        },
                    )
                    artworkImage(
                        artworkUri = "https://cdn.streamify.example/cover.jpg",
                        shape = ArtworkShapeToken.ROUNDED_MEDIUM,
                        contentDescription = localized("en-US" to "Cover art"),
                        heroKey = "shelf_cover",
                        contentScale = SduiContentScale.CROP,
                        meta = {
                            id("shelf_art")
                            visibleWhen(eq(ref("track_count"), int(1)))
                        },
                    )
                }
            }
            boxOverlay(alignment = SduiAlignment.CENTER) {
                spacer(heightDp = 8, widthDp = 8)
            }
            grid(columns = 3, verticalSpacing = 8, horizontalSpacing = 8) {
                trackRow("track:1", showArtwork = true, showIndex = true, heroKey = "track_1")
                trackRow("track:2")
            }
            localSlot(
                "now_playing",
                loading = { progressBar() },
                empty = { tokenText(lit("Nothing playing")) },
            ) {
                mediaCard("album:1", variant = SduiMediaCardVariant.HERO)
            }
            localDataBoundList(
                sourceKey = "recent",
                pagination = SduiPaginationSpec(sourceKey = "recent"),
                empty = { tokenText(lit("No recent tracks")) },
                loading = { progressBar() },
            ) {
                vStack(spacing = 4) {
                    tokenText(res("track_title", ref("item.title")))
                    tokenText(plural("item.count", one = "1 play", other = "{count} plays"))
                }
            }
        }
    }

    /** The golden screen, hand-built with contract constructors; the DSL's equality oracle. */
    fun homeScreenHandBuilt(): SduiScreenDocument = SduiScreenDocument(
        schemaVersion = 3,
        screenId = "home",
        revision = 7,
        title = SduiText.LocalizedMap(mapOf("en-US" to "Home", "de-DE" to "Start")),
        entryMode = SduiEntryMode.PUSH,
        chrome = SduiChromeSpec(
            topBarHidden = false,
            title = SduiText.ResKey("nav_home"),
            backgroundColor = ColorToken.BACKGROUND,
            immersive = false,
            motionTier = SduiMotionTier.STANDARD,
        ),
        overlay = SduiOverlaySpec(
            presentation = SduiOverlayPresentation.BOTTOM_SHEET,
            initialDetent = SduiOverlayDetent.HALF,
            dismissible = true,
            section = SduiSection(
                sectionId = "upsell_sheet",
                title = SduiText.LocalizedMap(mapOf("en-US" to "Go Premium")),
                children = listOf(
                    TokenButton(
                        label = SduiText.TableRef("cta", "upgrade", listOf(SduiExpr.StateRef("user.name"))),
                        action = SduiAction.Navigate("playlist/premium", SduiEntryMode.MODAL),
                        style = SduiButtonStyle.FILLED,
                    ),
                ),
            ),
        ),
        state = listOf(
            SduiStateBinding("user.name", SduiStateScope.PROFILE_PERSISTED, JsonPrimitive("listener")),
            SduiStateBinding("filters.genre", SduiStateScope.DEVICE_PERSISTED, JsonPrimitive("rock")),
            SduiStateBinding("track_count", SduiStateScope.EPHEMERAL_SCREEN, JsonPrimitive(0)),
        ),
        experiments = listOf(
            SduiExperimentSpec(
                name = "home_hero",
                variants = listOf(SduiExperimentVariant("control", 1), SduiExperimentVariant("bold", 3)),
                salt = "h3ro",
            ),
        ),
        triggers = listOf(
            SduiTriggerSpec(
                triggerId = "refresh_prompt",
                event = "screen_view:home",
                conditions = SduiPredicate.AllOf(
                    listOf(
                        SduiPredicate.Compare(SduiExpr.StateRef("track_count"), SduiCompareOp.EQ, SduiExpr.IntLit(0)),
                    ),
                ),
                cooldownMs = 60_000L,
                maxPerDay = 2,
                minSessionGapMs = 1_800_000L,
            ),
        ),
        tables = mapOf(
            "cta" to mapOf(
                "upgrade" to SduiText.LocalizedMap(mapOf("en-US" to "Upgrade {0}", "de-DE" to "Upgrade {0}")),
                "tag" to SduiText.Literal("NEW"),
            ),
        ),
        sections = listOf(heroSectionHandBuilt(), quickPicksSectionHandBuilt(), shelfSectionHandBuilt()),
    )

    private fun heroSectionHandBuilt() = SduiSection(
        sectionId = "hero",
        title = SduiText.Literal("Featured"),
        children = listOf(
            HeroCollapseHeader(
                title = SduiText.LocalizedMap(mapOf("en-US" to "Made for you")),
                subtitle = SduiText.Plural(
                    countRef = "track_count",
                    forms = SduiPluralForms(one = "1 track", other = "{count} tracks"),
                    argName = "count",
                ),
                artworkUri = "https://cdn.streamify.example/hero.jpg",
                heroKey = "hero_art",
            ),
            GradientBanner(
                children = listOf(
                    TokenText(
                        text = SduiText.Literal("Summer Sale"),
                        typo = TypoToken.HEADLINE_MEDIUM,
                        color = ColorToken.ON_PRIMARY,
                    ),
                ),
                colors = listOf(ColorToken.PRIMARY, ColorToken.TERTIARY),
                direction = SduiGradientDirection.DIAGONAL,
                action = SduiAction.OpenUrl("https://streamify.example/premium", external = true),
            ),
        ),
    )

    private fun quickPicksSectionHandBuilt() = SduiSection(
        sectionId = "quick_picks",
        stickyHeader = true,
        pagination = SduiPaginationSpec(sourceKey = "recent"),
        triggerId = "refresh_prompt",
        a11y = SduiA11ySpec(role = SduiSemanticRole.LIST, mergeDescendants = true),
        children = listOf(
            HorizontalCarousel(
                children = listOf(
                    MediaCard(mediaRef = "album:1", variant = SduiMediaCardVariant.COMPACT, heroKey = "album_1"),
                    MediaCard(mediaRef = "playlist:2", variant = SduiMediaCardVariant.WIDE),
                ),
                itemSpacing = 8,
                peekStartDp = 16,
                peekEndDp = 16,
                snap = true,
            ),
        ),
    )

    private fun shelfSectionHandBuilt() = SduiSection(
        sectionId = "shelf",
        children = listOf(
            GlassCard(
                children = listOf(
                    VStack(
                        children = listOf(
                            TokenText(
                                text = SduiText.TableRef("cta", "tag"),
                                typo = TypoToken.LABEL_LARGE,
                                color = ColorToken.ON_SECONDARY_CONTAINER,
                                maxLines = 1,
                                overflow = SduiTextOverflow.ELLIPSIS,
                                meta = SduiNodeMeta(id = "shelf_title", testTag = "shelf_title_tag"),
                            ),
                            HStack(
                                children = listOf(
                                    FilterChip(
                                        label = SduiText.Literal("Rock"),
                                        selectedRef = "filters.genre",
                                        action = SduiAction.SetState("filters.genre", SduiExpr.StringLit("rock")),
                                        leadingIcon = "genre_rock",
                                    ),
                                    BadgePill(text = SduiText.Literal("NEW"), color = ColorToken.SUCCESS),
                                    ProgressBar(
                                        progressRef = "track_count",
                                        color = ColorToken.PRIMARY,
                                        trackColor = ColorToken.SURFACE_VARIANT,
                                    ),
                                ),
                                spacing = 4,
                            ),
                            TokenButton(
                                label = SduiText.ResKey("cta_upgrade", listOf(SduiExpr.StateRef("user.name"))),
                                action = SduiAction.Navigate("search"),
                                style = SduiButtonStyle.TONAL,
                                icon = "sparkle",
                                enabledWhen = SduiPredicate.Not(
                                    SduiPredicate.Compare(
                                        SduiExpr.StateRef("track_count"),
                                        SduiCompareOp.EQ,
                                        SduiExpr.IntLit(0),
                                    ),
                                ),
                            ),
                            TokenIcon(
                                icon = "close",
                                sizeDp = 24,
                                tint = ColorToken.ON_SURFACE,
                                action = SduiAction.CopyToClipboard(SduiText.Literal("Share this shelf")),
                                meta = SduiNodeMeta(
                                    id = "shelf_close",
                                    a11y = SduiA11ySpec(contentDescription = SduiText.Literal("Close the shelf")),
                                ),
                            ),
                            ArtworkImage(
                                artworkUri = "https://cdn.streamify.example/cover.jpg",
                                shape = ArtworkShapeToken.ROUNDED_MEDIUM,
                                contentDescription = SduiText.LocalizedMap(mapOf("en-US" to "Cover art")),
                                heroKey = "shelf_cover",
                                contentScale = SduiContentScale.CROP,
                                meta = SduiNodeMeta(
                                    id = "shelf_art",
                                    visibleWhen = SduiPredicate.Compare(
                                        SduiExpr.StateRef("track_count"),
                                        SduiCompareOp.EQ,
                                        SduiExpr.IntLit(1),
                                    ),
                                ),
                            ),
                        ),
                        spacing = 8,
                        alignment = SduiAlignment.START,
                        padding = SduiEdgeInsets(start = 12, top = 12, end = 12, bottom = 12),
                    ),
                ),
                elevation = ElevationToken.LEVEL_3,
                cornerRadiusDp = 24,
                action = SduiAction.Emit("sdui.shelf_open"),
            ),
            BoxOverlay(
                children = listOf(Spacer(heightDp = 8, widthDp = 8)),
                alignment = SduiAlignment.CENTER,
            ),
            Grid(
                children = listOf(
                    TrackRow(trackRef = "track:1", showArtwork = true, showIndex = true, heroKey = "track_1"),
                    TrackRow(trackRef = "track:2"),
                ),
                columns = 3,
                verticalSpacing = 8,
                horizontalSpacing = 8,
            ),
            LocalSlot(
                slotKey = "now_playing",
                fallback = listOf(MediaCard(mediaRef = "album:1", variant = SduiMediaCardVariant.HERO)),
                loadingContent = listOf(ProgressBar()),
                emptyContent = listOf(TokenText(text = SduiText.Literal("Nothing playing"))),
            ),
            LocalDataBoundList(
                sourceKey = "recent",
                itemTemplate = listOf(
                    VStack(
                        children = listOf(
                            TokenText(text = SduiText.ResKey("track_title", listOf(SduiExpr.StateRef("item.title")))),
                            TokenText(
                                text = SduiText.Plural(
                                    countRef = "item.count",
                                    forms = SduiPluralForms(one = "1 play", other = "{count} plays"),
                                ),
                            ),
                        ),
                        spacing = 4,
                    ),
                ),
                emptyContent = listOf(TokenText(text = SduiText.Literal("No recent tracks"))),
                loadingContent = listOf(ProgressBar()),
                pagination = SduiPaginationSpec(sourceKey = "recent"),
            ),
        ),
    )
}
