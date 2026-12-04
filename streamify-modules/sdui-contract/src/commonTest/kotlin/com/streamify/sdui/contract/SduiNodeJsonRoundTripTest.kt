package com.streamify.sdui.contract

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Canonical JSON round-trip tests for every one of the 20 concrete [SduiNode] leaves: a
 * fully-populated encode/decode round trip per node plus the exact canonical minified form of
 * each node's all-defaults variant, pinning the "type" discriminators and the
 * defaults-omitted wire shape.
 */
class SduiNodeJsonRoundTripTest {

    private val json = SduiContractJson.json

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTrip(node: SduiNode): String {
        val encoded = json.encodeToString(SduiNode.serializer(), node)
        assertEquals(node, json.decodeFromString(SduiNode.serializer(), encoded))
        return encoded
    }

    @Test
    fun vStackRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            VStack(
                children = listOf(
                    TokenText(text = SduiText.Literal("title")),
                    HStack(spacing = 4, children = listOf(Spacer(heightDp = 8, widthDp = 8))),
                ),
                spacing = 12,
                alignment = SduiAlignment.CENTER,
                padding = SduiEdgeInsets(start = 4, top = 8, end = 4, bottom = 8),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"v_stack\"")
        assertContains(encoded, "\"spacing\":12")
        assertContains(encoded, "\"alignment\":\"center\"")
        assertContains(encoded, "\"padding\":{\"start\":4,\"top\":8,\"end\":4,\"bottom\":8}")
        assertContains(encoded, "\"meta\":{\"id\":\"node_1\"")
    }

    @Test
    fun hStackRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            HStack(
                children = listOf(TokenText(text = SduiText.Literal("a")), Spacer(widthDp = 6)),
                spacing = 4,
                alignment = SduiAlignment.END,
                padding = SduiEdgeInsets(start = 1, top = 2, end = 3, bottom = 4),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"h_stack\"")
        assertContains(encoded, "\"alignment\":\"end\"")
    }

    @Test
    fun boxOverlayRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            BoxOverlay(
                children = listOf(ArtworkImage(artworkUri = "https://img.example.com/x.jpg"), Spacer(heightDp = 2)),
                alignment = SduiAlignment.STRETCH,
                padding = SduiEdgeInsets(start = 2, top = 2, end = 2, bottom = 2),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"box_overlay\"")
        assertContains(encoded, "\"alignment\":\"stretch\"")
    }

    @Test
    fun gridRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            Grid(
                children = listOf(TokenText(text = SduiText.Literal("1")), TokenText(text = SduiText.Literal("2"))),
                columns = 4,
                verticalSpacing = 6,
                horizontalSpacing = 8,
                padding = SduiEdgeInsets(start = 4, top = 4, end = 4, bottom = 4),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"grid\"")
        assertContains(encoded, "\"columns\":4")
        assertContains(encoded, "\"verticalSpacing\":6")
        assertContains(encoded, "\"horizontalSpacing\":8")
    }

    @Test
    fun horizontalCarouselRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            HorizontalCarousel(
                children = listOf(
                    MediaCard(mediaRef = "a", variant = SduiMediaCardVariant.WIDE),
                    MediaCard(mediaRef = "b", variant = SduiMediaCardVariant.HERO),
                    MediaCard(mediaRef = "c", variant = SduiMediaCardVariant.COMPACT),
                ),
                itemSpacing = 8,
                peekStartDp = 12,
                peekEndDp = 16,
                snap = false,
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"horizontal_carousel\"")
        assertContains(encoded, "\"itemSpacing\":8")
        assertContains(encoded, "\"peekStartDp\":12")
        assertContains(encoded, "\"peekEndDp\":16")
        assertContains(encoded, "\"snap\":false")
    }

    @Test
    fun spacerRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(Spacer(heightDp = 24, widthDp = 48, meta = TestFixtures.fullMeta()))
        assertContains(encoded, "\"type\":\"spacer\"")
        assertContains(encoded, "\"heightDp\":24")
        assertContains(encoded, "\"widthDp\":48")
    }

    @Test
    fun tokenTextRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            TokenText(
                text = SduiText.ResKey(
                    key = "home_title",
                    args = listOf(SduiExpr.StateRef("item.title"), SduiExpr.IntLit(3)),
                ),
                typo = TypoToken.DISPLAY_LARGE,
                color = ColorToken.ON_PRIMARY,
                maxLines = 3,
                overflow = SduiTextOverflow.ELLIPSIS,
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"token_text\"")
        assertContains(encoded, "\"typo\":\"display_large\"")
        assertContains(encoded, "\"color\":\"on_primary\"")
        assertContains(encoded, "\"maxLines\":3")
        assertContains(encoded, "\"overflow\":\"ellipsis\"")
    }

    @Test
    fun tokenButtonRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            TokenButton(
                label = SduiText.ResKey("play_cta"),
                action = SduiAction.OpenUrl(url = "https://streamify.example.com/go", external = false),
                style = SduiButtonStyle.OUTLINED,
                icon = "play_arrow",
                enabledWhen = SduiPredicate.Compare(
                    left = SduiExpr.StateRef("player.ready"),
                    op = SduiCompareOp.EQ,
                    right = SduiExpr.BoolLit(true),
                ),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"token_button\"")
        assertContains(encoded, "\"style\":\"outlined\"")
        assertContains(encoded, "\"icon\":\"play_arrow\"")
        assertContains(encoded, "\"enabledWhen\":{\"type\":\"cmp\"")
    }

    @Test
    fun filterChipRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            FilterChip(
                label = SduiText.ResKey("chip_genre"),
                selectedRef = "filters.genre",
                action = SduiAction.SetState(ref = "filters.genre", value = SduiExpr.StringLit("rock")),
                leadingIcon = "check",
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"filter_chip\"")
        assertContains(encoded, "\"selectedRef\":\"filters.genre\"")
        assertContains(encoded, "\"leadingIcon\":\"check\"")
        assertContains(encoded, "\"action\":{\"type\":\"set_state\"")
    }

    @Test
    fun badgePillRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            BadgePill(text = SduiText.Literal("NEW"), color = ColorToken.ERROR, meta = TestFixtures.fullMeta()),
        )
        assertContains(encoded, "\"type\":\"badge_pill\"")
        assertContains(encoded, "\"text\":{\"type\":\"literal\",\"value\":\"NEW\"}")
        assertContains(encoded, "\"color\":\"error\"")
    }

    @Test
    fun progressBarRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            ProgressBar(
                progressRef = "player.position",
                color = ColorToken.PRIMARY,
                trackColor = ColorToken.OUTLINE,
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"progress_bar\"")
        assertContains(encoded, "\"progressRef\":\"player.position\"")
        assertContains(encoded, "\"trackColor\":\"outline\"")
    }

    @Test
    fun tokenIconRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            TokenIcon(
                icon = "settings",
                sizeDp = 32,
                tint = ColorToken.ON_SURFACE_VARIANT,
                action = SduiAction.Navigate(route = "settings", entryMode = SduiEntryMode.MODAL),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"token_icon\"")
        assertContains(encoded, "\"icon\":\"settings\"")
        assertContains(encoded, "\"sizeDp\":32")
        assertContains(encoded, "\"tint\":\"on_surface_variant\"")
    }

    @Test
    fun artworkImageRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            ArtworkImage(
                artworkUri = "https://img.example.com/a.jpg",
                shape = ArtworkShapeToken.CIRCLE,
                contentDescription = SduiText.Literal("Album cover"),
                decorative = true,
                heroKey = "album_77",
                contentScale = SduiContentScale.CROP,
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"artwork_image\"")
        assertContains(encoded, "\"shape\":\"circle\"")
        assertContains(encoded, "\"decorative\":true")
        assertContains(encoded, "\"heroKey\":\"album_77\"")
        assertContains(encoded, "\"contentScale\":\"crop\"")
    }

    @Test
    fun glassCardRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            GlassCard(
                children = listOf(
                    TokenText(text = SduiText.Literal("card body")),
                    TokenIcon(icon = "star", sizeDp = 16, tint = ColorToken.WARNING),
                ),
                elevation = ElevationToken.LEVEL_4,
                padding = SduiEdgeInsets(start = 16, top = 12, end = 16, bottom = 12),
                cornerRadiusDp = 28,
                action = SduiAction.Custom(
                    actionId = "open_equalizer",
                    params = JsonObject(
                        mapOf("band" to JsonPrimitive("bass")),
                    ),
                ),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"glass_card\"")
        assertContains(encoded, "\"elevation\":\"level_4\"")
        assertContains(encoded, "\"cornerRadiusDp\":28")
        assertContains(encoded, "\"action\":{\"type\":\"custom\"")
    }

    @Test
    fun gradientBannerRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            GradientBanner(
                children = listOf(TokenText(text = SduiText.Literal("Editorial"))),
                colors = listOf(ColorToken.ERROR, ColorToken.WARNING, ColorToken.SUCCESS),
                direction = SduiGradientDirection.VERTICAL,
                padding = SduiEdgeInsets(start = 8, top = 8, end = 8, bottom = 8),
                action = SduiAction.Emit(name = "sdui.banner_tapped"),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"gradient_banner\"")
        assertContains(encoded, "\"colors\":[\"error\",\"warning\",\"success\"]")
        assertContains(encoded, "\"direction\":\"vertical\"")
        assertContains(encoded, "\"action\":{\"type\":\"emit\"")
    }

    @Test
    fun heroCollapseHeaderRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            HeroCollapseHeader(
                title = SduiText.ResKey("home_hero_title"),
                subtitle = SduiText.ResKey("home_hero_subtitle"),
                artworkUri = "https://img.example.com/hero.jpg",
                heroKey = "home_hero_art",
                collapsedHeightDp = 72,
                expandedHeightDp = 320,
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"hero_collapse_header\"")
        assertContains(encoded, "\"heroKey\":\"home_hero_art\"")
        assertContains(encoded, "\"collapsedHeightDp\":72")
        assertContains(encoded, "\"expandedHeightDp\":320")
    }

    @Test
    fun trackRowRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            TrackRow(
                trackRef = "track_48",
                showArtwork = false,
                showIndex = true,
                heroKey = "track_48",
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"track_row\"")
        assertContains(encoded, "\"trackRef\":\"track_48\"")
        assertContains(encoded, "\"showArtwork\":false")
        assertContains(encoded, "\"showIndex\":true")
    }

    @Test
    fun mediaCardRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            MediaCard(
                mediaRef = "album_91",
                variant = SduiMediaCardVariant.HERO,
                heroKey = "album_91",
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"media_card\"")
        assertContains(encoded, "\"mediaRef\":\"album_91\"")
        assertContains(encoded, "\"variant\":\"hero\"")
    }

    @Test
    fun localSlotRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            LocalSlot(
                slotKey = "recently_played",
                fallback = listOf(TrackRow(trackRef = "track_1")),
                loadingContent = listOf(ProgressBar(progressRef = "slot.loading")),
                emptyContent = listOf(TokenText(text = SduiText.Literal("nothing here"))),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"local_slot\"")
        assertContains(encoded, "\"slotKey\":\"recently_played\"")
        assertContains(encoded, "\"loadingContent\":[")
        assertContains(encoded, "\"emptyContent\":[")
    }

    @Test
    fun localDataBoundListRoundTripsWithEveryFieldSet() {
        val encoded = roundTrip(
            LocalDataBoundList(
                sourceKey = "feed",
                itemTemplate = listOf(
                    HStack(
                        children = listOf(
                            TokenText(text = SduiText.ResKey(key = "row", args = listOf(SduiExpr.StateRef("item.title")))),
                        ),
                    ),
                ),
                emptyContent = listOf(TokenText(text = SduiText.Literal("empty"))),
                loadingContent = listOf(ProgressBar(progressRef = "feed.loading")),
                pagination = SduiPaginationSpec(
                    sourceKey = "feed",
                    pageSize = 25,
                    maxPages = 20,
                    initialPageCount = 2,
                    prefetchDistance = 6,
                ),
                meta = TestFixtures.fullMeta(),
            ),
        )
        assertContains(encoded, "\"type\":\"local_data_bound_list\"")
        assertContains(encoded, "\"sourceKey\":\"feed\"")
        assertContains(encoded, "\"itemTemplate\":[")
        assertContains(
            encoded,
            "\"pagination\":{\"sourceKey\":\"feed\",\"pageSize\":25,\"maxPages\":20,\"initialPageCount\":2,\"prefetchDistance\":6}",
        )
    }

    @Test
    fun allDefaultsNodesEncodeToExactCanonicalMinifiedForms() {
        val canonical: List<Pair<SduiNode, String>> = listOf(
            VStack() to """{"type":"v_stack"}""",
            HStack() to """{"type":"h_stack"}""",
            BoxOverlay() to """{"type":"box_overlay"}""",
            Grid() to """{"type":"grid"}""",
            HorizontalCarousel() to """{"type":"horizontal_carousel"}""",
            Spacer() to """{"type":"spacer"}""",
            TokenText(text = SduiText.Literal("x")) to
                """{"type":"token_text","text":{"type":"literal","value":"x"}}""",
            TokenButton(label = SduiText.Literal("go"), action = SduiAction.Navigate("home")) to
                """{"type":"token_button","label":{"type":"literal","value":"go"},"action":{"type":"navigate","route":"home"}}""",
            FilterChip(label = SduiText.Literal("f")) to """{"type":"filter_chip","label":{"type":"literal","value":"f"}}""",
            BadgePill(text = SduiText.Literal("NEW")) to """{"type":"badge_pill","text":{"type":"literal","value":"NEW"}}""",
            ProgressBar() to """{"type":"progress_bar"}""",
            TokenIcon(icon = "play") to """{"type":"token_icon","icon":"play"}""",
            ArtworkImage(artworkUri = "u") to """{"type":"artwork_image","artworkUri":"u"}""",
            GlassCard() to """{"type":"glass_card"}""",
            GradientBanner() to """{"type":"gradient_banner"}""",
            HeroCollapseHeader(title = SduiText.Literal("t")) to
                """{"type":"hero_collapse_header","title":{"type":"literal","value":"t"}}""",
            TrackRow(trackRef = "t") to """{"type":"track_row","trackRef":"t"}""",
            MediaCard(mediaRef = "m") to """{"type":"media_card","mediaRef":"m"}""",
            LocalSlot(slotKey = "s") to """{"type":"local_slot","slotKey":"s"}""",
            LocalDataBoundList(sourceKey = "src") to """{"type":"local_data_bound_list","sourceKey":"src"}""",
        )
        for ((node, expected) in canonical) {
            assertEquals(expected, json.encodeToString(SduiNode.serializer(), node), node::class.simpleName)
        }
    }

    @Test
    fun decodeRejectsUnknownDiscriminator() {
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"warp_drive"}""")
        }
    }

    @Test
    fun decodeRejectsMissingRequiredField() {
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"token_text"}""")
        }
    }

    @Test
    fun decodeIsStrictAndRejectsTypeMismatchesAndTrailingGarbage() {
        // isLenient = false: booleans/fractions for an Int field, unquoted strings and
        // trailing content are all rejected (note: quoted numbers ARE tolerated).
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer","heightDp":true}""")
        }
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer","heightDp":1.5}""")
        }
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"token_icon","icon":play}""")
        }
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer"} trailing""")
        }
        // meta expects a JSON object: a non-object type (e.g. integer) is rejected, while
        // null coerces to the default SduiNodeMeta() under coerceInputValues = true.
        assertFailsWith<SerializationException> {
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer","meta":123}""")
        }
        assertEquals(
            Spacer(),
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer","meta":null}"""),
        )
    }

    @Test
    fun decodeToleratesUnknownKeysOnNodes() {
        val decoded = json.decodeFromString(
            SduiNode.serializer(),
            """{"type":"spacer","heightDp":12,"futureNodeField":true}""",
        )
        assertEquals(Spacer(heightDp = 12), decoded)
        assertTrue(decoded is Spacer)
    }
}
