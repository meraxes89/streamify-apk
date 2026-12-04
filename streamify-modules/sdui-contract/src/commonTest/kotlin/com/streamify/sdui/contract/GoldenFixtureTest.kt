package com.streamify.sdui.contract

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The golden wire-format tests: a realistic full-feature home screen is decoded, spot-checked
 * field by field, and re-encoded with byte-for-byte equality against the embedded canonical
 * fixture — pinning the entire contract wire format. Also pins the [SignedEnvelope]
 * signing-message framing exactly.
 */
class GoldenFixtureTest {

    /**
     * A golden Ed25519 envelope: canonical form omits the schemaVersion=1 and algorithm=
     * "ed25519" defaults; the payload carries its JSON text with escaped quotes verbatim.
     */
    private val envelopeJson =
        """{"keyId":"k-2026-q4","timestampMs":1790000000000,"expiresAtMs":1790000600000,"nonce":"n-1","payloadSha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855","payload":"{\"schemaVersion\":1,\"screenId\":\"home\"}","signature":"AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfGhIjKlMn=="}"""

    /** Same envelope with no expiry: expiresAtMs is null and absent from the canonical form. */
    private val envelopeNoExpiryJson =
        """{"keyId":"k-2026-q4","timestampMs":1790000000000,"nonce":"n-2","payloadSha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855","payload":"{\"schemaVersion\":1,\"screenId\":\"home\"}","signature":"AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfGhIjKlMn=="}"""

    @Test
    fun goldenHomeScreenDecodesWithSpotCheckedFieldValues() {
        val doc = SduiContractJson.decodeScreen(TestFixtures.GOLDEN_HOME_JSON)

        // Document framing.
        assertEquals(1, doc.schemaVersion)
        assertEquals("home", doc.screenId)
        assertEquals(7, doc.revision)

        // Chrome with reduced motion tier.
        assertEquals(SduiMotionTier.REDUCED, doc.chrome.motionTier)
        assertEquals(true, doc.chrome.immersive)
        assertEquals(ColorToken.BACKGROUND, doc.chrome.backgroundColor)

        // Bottom-sheet overlay with its own section.
        assertEquals(SduiOverlayPresentation.BOTTOM_SHEET, doc.overlay?.presentation)
        assertEquals(SduiOverlayDetent.PEEK, doc.overlay?.initialDetent)
        assertEquals("mini_player", doc.overlay?.section?.sectionId)
        assertEquals(true, doc.overlay?.section?.stickyHeader)

        // State bindings covering all three scopes.
        assertEquals(3, doc.state.size)
        assertEquals(
            SduiStateBinding(ref = "filters.genre", scope = SduiStateScope.EPHEMERAL_SCREEN, initial = JsonPrimitive("rock")),
            doc.state[0],
        )
        assertEquals(SduiStateScope.DEVICE_PERSISTED, doc.state[1].scope)
        assertNull(doc.state[1].initial)
        assertEquals(SduiStateScope.PROFILE_PERSISTED, doc.state[2].scope)
        assertEquals(JsonPrimitive(3), doc.state[2].initial)

        // One experiment with two weighted variants.
        assertEquals(listOf("home_hero"), doc.experiments.map { it.name })
        assertEquals(
            listOf(SduiExperimentVariant("control"), SduiExperimentVariant("bold", 3)),
            doc.experiments[0].variants,
        )

        // One rate-limited trigger with conditions.
        val trigger = doc.triggers.single()
        assertEquals("on_view_promo", trigger.triggerId)
        assertEquals("screen_view:home", trigger.event)
        assertEquals(60_000L, trigger.cooldownMs)
        assertEquals(3, trigger.maxPerDay)
        assertEquals(
            SduiPredicate.Compare(
                left = SduiExpr.StateRef("player.minimized"),
                op = SduiCompareOp.EQ,
                right = SduiExpr.BoolLit(false),
            ),
            trigger.conditions,
        )

        // String tables: tableId -> key -> template.
        assertEquals(
            SduiText.LocalizedMap(mapOf("en" to "Hey {0}", "de" to "Hallo {0}")),
            doc.tables["home"]?.get("greeting"),
        )

        // Flat section list.
        assertEquals(listOf("hero", "carousel", "slot", "feed"), doc.sections.map { it.sectionId })

        // Hero section: header + banner + glass card.
        val hero = doc.sections[0]
        val header = hero.children[0] as HeroCollapseHeader
        assertEquals(SduiText.ResKey("home_hero_title"), header.title)
        assertEquals(SduiText.Literal("Fresh sounds, every Friday"), header.subtitle)
        assertEquals("home_hero_art", header.heroKey)
        assertEquals(96, header.collapsedHeightDp) // omitted default decoded back
        assertEquals(280, header.expandedHeightDp) // omitted default decoded back

        val banner = hero.children[1] as GradientBanner
        assertEquals(SduiGradientDirection.DIAGONAL, banner.direction)
        assertEquals(listOf(ColorToken.PRIMARY, ColorToken.SECONDARY, ColorToken.TERTIARY), banner.colors)
        assertEquals(SduiAction.Navigate(route = "playlist_daily_mix"), banner.action)

        val card = hero.children[2] as GlassCard
        assertEquals(ElevationToken.LEVEL_3, card.elevation)
        assertEquals(24, card.cornerRadiusDp)
        assertEquals(
            SduiAction.OpenUrl(url = "https://streamify.example.com/promo", external = false),
            card.action,
        )
        assertEquals("promo_card", card.meta.id)
        assertEquals("heroPromo", card.meta.testTag)
        assertNotNull(card.meta.visibleWhen)

        // Interactive icon with a11y content description, and a bound progress bar.
        val icon = card.children[1] as TokenIcon
        assertEquals("settings", icon.icon)
        assertEquals(32, icon.sizeDp)
        assertEquals(SduiAction.Navigate(route = "settings"), icon.action)
        assertEquals(SduiText.ResKey("a11y_settings"), icon.meta.a11y?.contentDescription)
        val progress = card.children[2] as ProgressBar
        assertEquals("player.position", progress.progressRef)
        assertEquals(ColorToken.PRIMARY, progress.color)
        assertEquals(ColorToken.SURFACE_VARIANT, progress.trackColor)

        // Carousel section: three media card variants + spacing/peek.
        val carousel = (doc.sections[1].children[0] as HorizontalCarousel)
        assertEquals(8, carousel.itemSpacing)
        assertEquals(16, carousel.peekStartDp)
        assertEquals(24, carousel.peekEndDp)
        assertEquals(true, carousel.snap) // omitted default decoded back
        assertEquals(
            listOf(SduiMediaCardVariant.WIDE, SduiMediaCardVariant.HERO, SduiMediaCardVariant.COMPACT),
            carousel.children.map { (it as MediaCard).variant },
        )
        assertNull((carousel.children[2] as MediaCard).heroKey)

        // Local slot with fallback and empty trees.
        val slot = doc.sections[2].children[0] as LocalSlot
        assertEquals("recently_played", slot.slotKey)
        assertEquals(TrackRow(trackRef = "track_48", showArtwork = true, showIndex = true, heroKey = "track_48"), slot.fallback[0])
        assertEquals(TrackRow(trackRef = "track_51"), slot.fallback[1])
        val emptyText = slot.emptyContent[0] as TokenText
        assertEquals(TypoToken.BODY_MEDIUM, emptyText.typo) // omitted default decoded back
        assertEquals(ColorToken.ON_SURFACE_VARIANT, emptyText.color)

        // Data-bound list with pagination, per-item template refs and chip toggle.
        val feed = doc.sections[3].children[0] as LocalDataBoundList
        assertEquals("feed", feed.sourceKey)
        assertEquals(SduiPaginationSpec(sourceKey = "feed", pageSize = 10, maxPages = 10, initialPageCount = 1, prefetchDistance = 2), feed.pagination)
        val row = feed.itemTemplate[0] as HStack
        assertEquals(12, row.spacing)
        val title = row.children[0] as TokenText
        assertEquals(SduiText.ResKey(key = "track_of_day", args = listOf(SduiExpr.StateRef("item.title"))), title.text)
        val chip = row.children[1] as FilterChip
        assertEquals("item.saved", chip.selectedRef)
        assertEquals(
            SduiAction.SetState(
                ref = "item.saved",
                value = SduiExpr.Unary(op = SduiUnaryOp.NOT, operand = SduiExpr.StateRef("item.saved")),
            ),
            chip.action,
        )
    }

    @Test
    fun goldenHomeScreenDecodeMatchesTheBuilderFixture() {
        assertEquals(TestFixtures.goldenHome(), SduiContractJson.decodeScreen(TestFixtures.GOLDEN_HOME_JSON))
    }

    @Test
    fun goldenHomeScreenReEncodesToTheExactFixtureText() {
        val decoded = SduiContractJson.decodeScreen(TestFixtures.GOLDEN_HOME_JSON)
        assertEquals(TestFixtures.GOLDEN_HOME_JSON, SduiContractJson.encodeScreen(decoded))
    }

    @Test
    fun goldenHomeScreenDecodeEncodeDecodeIsStable() {
        val first = SduiContractJson.decodeScreen(TestFixtures.GOLDEN_HOME_JSON)
        val second = SduiContractJson.decodeScreen(SduiContractJson.encodeScreen(first))
        assertEquals(first, second)
    }

    @Test
    fun goldenEnvelopeDecodesAndSignsTheExactFramingMessage() {
        val envelope = SduiContractJson.decodeEnvelope(envelopeJson)
        assertEquals("k-2026-q4", envelope.keyId)
        assertEquals(1, envelope.schemaVersion) // omitted default decoded back
        assertEquals("ed25519", envelope.algorithm) // omitted default decoded back
        assertEquals("n-1", envelope.nonce)
        assertEquals(1_790_000_000_000L, envelope.timestampMs)
        assertEquals(1_790_000_600_000L, envelope.expiresAtMs)
        assertEquals("{\"schemaVersion\":1,\"screenId\":\"home\"}", envelope.payload)
        assertEquals(
            "sdui-envelope-v1|1|k-2026-q4|ed25519|1790000000000|1790000600000|n-1|e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            envelope.signingMessage(),
        )
        // Canonical idempotence: the envelope itself re-encodes byte-identically.
        assertEquals(envelopeJson, SduiContractJson.encodeEnvelope(envelope))
    }

    @Test
    fun goldenEnvelopeWithoutExpirySignsAnEmptySegment() {
        val envelope = SduiContractJson.decodeEnvelope(envelopeNoExpiryJson)
        assertNull(envelope.expiresAtMs)
        val message = envelope.signingMessage()
        assertTrue(message.contains("1790000000000||n-2"), "expected the empty expiresAtMs segment: $message")
        assertEquals(
            "sdui-envelope-v1|1|k-2026-q4|ed25519|1790000000000||n-2|e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            message,
        )
        assertEquals(envelopeNoExpiryJson, SduiContractJson.encodeEnvelope(envelope))
    }

    @Test
    fun signatureCodecRoundTripsRawEd25519Bytes() {
        val raw = ByteArray(64) { index -> (index * 7 + 3).toByte() }
        val encoded = SignedEnvelope.encodeSignature(raw)
        assertEquals(88, encoded.length) // standard alphabet with padding: 64 bytes -> 88 chars
        assertContentEquals(raw, SignedEnvelope.decodeSignature(encoded))
    }
}
