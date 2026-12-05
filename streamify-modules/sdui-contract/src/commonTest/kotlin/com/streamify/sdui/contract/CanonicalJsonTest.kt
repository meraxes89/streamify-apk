package com.streamify.sdui.contract

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Canonical-form tests for the JSON codec: every default is omitted, unknown keys from newer
 * contract revisions are tolerated on decode, nulls never appear on the wire, and every token
 * enum serializes to its explicit lowercase SerialName.
 */
class CanonicalJsonTest {

    private val json = SduiContractJson.json

    @Test
    fun documentEncodingOmitsEveryDefaultedField() {
        assertEquals(
            """{"schemaVersion":1,"screenId":"home"}""",
            SduiContractJson.encodeScreen(SduiScreenDocument(schemaVersion = 1, screenId = "home")),
        )
        // revision, title, entryMode, chrome, overlay, state, experiments, triggers, tables and
        // sections all fall back to defaults and therefore never appear in the canonical form.
        assertEquals(
            """{"schemaVersion":2,"screenId":"playlist_detail","revision":5}""",
            SduiContractJson.encodeScreen(SduiScreenDocument(schemaVersion = 2, screenId = "playlist_detail", revision = 5)),
        )
    }

    @Test
    fun decodeIgnoresUnknownKeysFromFutureRevisions() {
        // Take the golden fixture, inject unknown keys into the document, a section and a node,
        // then require the decode to equal the untouched fixture document.
        val root = json.parseToJsonElement(TestFixtures.GOLDEN_HOME_JSON) as JsonObject
        val sections = root["sections"] as JsonArray
        val heroSection = sections[0] as JsonObject
        val heroChildren = heroSection["children"] as JsonArray
        val headerNode = heroChildren[0] as JsonObject

        val mutatedHeader = JsonObject(
            buildMap {
                putAll(headerNode)
                put("anotherUnknown", JsonPrimitive(true))
            },
        )
        val mutatedChildren = JsonArray(
            heroChildren.mapIndexed { index, element -> if (index == 0) mutatedHeader else element },
        )
        val mutatedSection = JsonObject(
            buildMap {
                putAll(heroSection)
                put("children", mutatedChildren)
                put("futureField", JsonPrimitive(123))
            },
        )
        val mutatedSections = JsonArray(
            sections.mapIndexed { index, element -> if (index == 0) mutatedSection else element },
        )
        val mutatedRoot = JsonObject(
            buildMap {
                putAll(root)
                put("sections", mutatedSections)
                put("futureDocField", JsonPrimitive("later"))
            },
        )
        val mutatedJson = json.encodeToString(mutatedRoot)

        // The mutation must actually have changed the text before we require tolerance.
        assertNotEquals(TestFixtures.GOLDEN_HOME_JSON, mutatedJson)
        assertContains(mutatedJson, "\"futureField\":123")
        assertContains(mutatedJson, "\"anotherUnknown\":true")
        assertContains(mutatedJson, "\"futureDocField\":\"later\"")

        assertEquals(TestFixtures.goldenHome(), SduiContractJson.decodeScreen(mutatedJson))
    }

    @Test
    fun allNullMetaEncodesToNoMetaKeyAtAll() {
        // meta = SduiNodeMeta() (all fields null) is structurally equal to the field default,
        // so encodeDefaults=false omits the whole key — there is no "meta":{} on the wire.
        val withDefaultMeta = json.encodeToString(SduiNode.serializer(), VStack(meta = SduiNodeMeta()))
        assertEquals("""{"type":"v_stack"}""", withDefaultMeta)

        val withExplicitNulls = json.encodeToString(
            SduiNode.serializer(),
            VStack(meta = SduiNodeMeta(id = null, a11y = null, visibleWhen = null, testTag = null)),
        )
        assertEquals("""{"type":"v_stack"}""", withExplicitNulls)
    }

    @Test
    fun nonDefaultMetaOmitsItsNullFields() {
        // meta is non-default here, so the key appears — but its null members (id, a11y,
        // visibleWhen) are dropped by explicitNulls = false.
        val encoded = json.encodeToString(
            SduiNode.serializer(),
            VStack(meta = SduiNodeMeta(testTag = "tag_1")),
        )
        assertEquals("""{"type":"v_stack","meta":{"testTag":"tag_1"}}""", encoded)
    }

    @Test
    fun nullSubtitleNeverAppearsOnTheWire() {
        val encoded = json.encodeToString(
            SduiNode.serializer(),
            HeroCollapseHeader(title = SduiText.Literal("t"), subtitle = null),
        )
        assertEquals("""{"type":"hero_collapse_header","title":{"type":"literal","value":"t"}}""", encoded)
    }

    @Test
    fun nullOptionalFieldsDecodeBackToDefaults() {
        // A "meta":{} object decodes into the all-null SduiNodeMeta; absent nullables too.
        assertEquals(
            VStack(meta = SduiNodeMeta()),
            json.decodeFromString(SduiNode.serializer(), """{"type":"v_stack","meta":{}}"""),
        )
        assertEquals(
            Spacer(),
            json.decodeFromString(SduiNode.serializer(), """{"type":"spacer"}"""),
        )
    }

    @Test
    fun tokenEnumsSerializeToTheirLowercaseWireNames() {
        assertEquals("\"display_large\"", json.encodeToString(TypoToken.DISPLAY_LARGE))
        assertEquals("\"on_primary_container\"", json.encodeToString(ColorToken.ON_PRIMARY_CONTAINER))
        assertEquals("\"level_3\"", json.encodeToString(ElevationToken.LEVEL_3))
        assertEquals("\"stadium\"", json.encodeToString(ArtworkShapeToken.STADIUM))
        assertEquals("\"fade\"", json.encodeToString(SduiTextOverflow.FADE))
        assertEquals("\"stretch\"", json.encodeToString(SduiAlignment.STRETCH))
        assertEquals("\"fill_bounds\"", json.encodeToString(SduiContentScale.FILL_BOUNDS))
        assertEquals("\"diagonal\"", json.encodeToString(SduiGradientDirection.DIAGONAL))
        assertEquals("\"tonal\"", json.encodeToString(SduiButtonStyle.TONAL))
        assertEquals("\"wide\"", json.encodeToString(SduiMediaCardVariant.WIDE))
    }

    @Test
    fun documentEnumsSerializeToTheirLowercaseWireNames() {
        assertEquals("\"profile_persisted\"", json.encodeToString(SduiStateScope.PROFILE_PERSISTED))
        assertEquals("\"modal\"", json.encodeToString(SduiEntryMode.MODAL))
        assertEquals("\"enhanced\"", json.encodeToString(SduiMotionTier.ENHANCED))
        assertEquals("\"bottom_sheet\"", json.encodeToString(SduiOverlayPresentation.BOTTOM_SHEET))
        assertEquals("\"hidden\"", json.encodeToString(SduiOverlayDetent.HIDDEN))
    }

    @Test
    fun expressionEnumsSerializeToTheirLowercaseWireNames() {
        assertEquals("\"neg\"", json.encodeToString(SduiUnaryOp.NEG))
        assertEquals("\"coalesce\"", json.encodeToString(SduiBinaryOp.COALESCE))
        assertEquals("\"not_in\"", json.encodeToString(SduiCompareOp.NOT_IN))
        assertEquals("\"many\"", json.encodeToString(SduiPluralCategory.MANY))
    }

    @Test
    fun a11yEnumsSerializeToTheirLowercaseWireNames() {
        assertEquals("\"list_item\"", json.encodeToString(SduiSemanticRole.LIST_ITEM))
        assertEquals("\"polite\"", json.encodeToString(SduiLiveRegion.POLITE))
    }

    @Test
    fun encodedOutputIsMinifiedWithNoWhitespace() {
        val encoded = SduiContractJson.encodeScreen(
            SduiScreenDocument(
                schemaVersion = 1,
                screenId = "home",
                sections = listOf(SduiSection(sectionId = "hero", children = listOf(TokenText(text = SduiText.Literal("hi"))))),
            ),
        )
        assertTrue(encoded.none { it == ' ' || it == '\n' || it == '\t' || it == '\r' }, encoded)
        assertEquals(
            """{"schemaVersion":1,"screenId":"home","sections":[{"sectionId":"hero","children":[""" +
                """{"type":"token_text","text":{"type":"literal","value":"hi"}}]}]}""",
            encoded,
        )
    }

    @Test
    fun unknownEnumValueFallsBackToPropertyDefault() {
        val raw = """{"schemaVersion":1,"screenId":"home","chrome":{"motionTier":"ultra_future"}}"""
        val decoded = SduiContractJson.decodeScreen(raw)
        assertEquals(SduiMotionTier.STANDARD, decoded.chrome.motionTier)
    }

    @Test
    fun signingMessageRejectsDelimiterAndNewlineInjection() {
        assertFailsWith<IllegalArgumentException> {
            SignedEnvelope.signingMessage(
                schemaVersion = 1,
                keyId = "k1|ed25519",
                algorithm = "ed25519",
                timestampMs = 1L,
                expiresAtMs = null,
                nonce = "n1",
                payloadSha256 = "abc",
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SignedEnvelope.signingMessage(
                schemaVersion = 1,
                keyId = "k1",
                algorithm = "ed25519",
                timestampMs = 1L,
                expiresAtMs = null,
                nonce = "n1\nforged",
                payloadSha256 = "abc",
            )
        }
    }
}
