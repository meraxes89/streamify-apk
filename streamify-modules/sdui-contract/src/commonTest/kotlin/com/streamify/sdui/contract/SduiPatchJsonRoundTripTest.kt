package com.streamify.sdui.contract

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Canonical JSON round-trip tests for the five [SduiPatch] variants and the [SduiPatchDocument]
 * transport document, including UpdateState payloads carrying primitives and objects.
 */
class SduiPatchJsonRoundTripTest {

    private val json = SduiContractJson.json

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTrip(patch: SduiPatch): String {
        val encoded = json.encodeToString(SduiPatch.serializer(), patch)
        assertEquals(patch, json.decodeFromString(SduiPatch.serializer(), encoded))
        return encoded
    }

    @Test
    fun insertAfterRoundTripsWithSections() {
        val encoded = roundTrip(
            SduiPatch.InsertAfter(
                afterSectionId = "hero",
                sections = listOf(
                    SduiSection(
                        sectionId = "promo",
                        stickyFooter = true,
                        children = listOf(TokenText(text = SduiText.Literal("Promo time"))),
                    ),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"insert_after\"")
        assertContains(encoded, "\"afterSectionId\":\"hero\"")
        assertContains(encoded, "\"sectionId\":\"promo\"")
    }

    @Test
    fun replaceSectionRoundTrips() {
        val encoded = roundTrip(
            SduiPatch.ReplaceSection(
                sectionId = "hero",
                section = SduiSection(sectionId = "hero", title = SduiText.Literal("Hero")),
            ),
        )
        assertContains(encoded, "\"type\":\"replace_section\"")
        assertContains(encoded, "\"sectionId\":\"hero\"")
        assertContains(encoded, "\"title\":{\"type\":\"literal\",\"value\":\"Hero\"}")
    }

    @Test
    fun removeSectionEncodesToExactCanonicalForm() {
        assertEquals(
            """{"type":"remove_section","sectionId":"slot"}""",
            roundTrip(SduiPatch.RemoveSection(sectionId = "slot")),
        )
    }

    @Test
    fun updateStateRoundTripsWithPrimitiveAndObjectValues() {
        val themeObject: JsonObject = buildJsonObject {
            put("dark", true)
        }
        val encoded = roundTrip(
            SduiPatch.UpdateState(
                updates = mapOf(
                    "filters.genre" to JsonPrimitive("jazz"),
                    "ui.theme" to themeObject,
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"update_state\"")
        assertContains(encoded, "\"updates\":{\"filters.genre\":\"jazz\",\"ui.theme\":{\"dark\":true}}")

        val decoded = json.decodeFromString(SduiPatch.serializer(), encoded)
        assertTrue(decoded is SduiPatch.UpdateState)
        assertEquals(JsonPrimitive("jazz"), decoded.updates["filters.genre"])
        assertEquals(themeObject, decoded.updates["ui.theme"])
        assertEquals(JsonPrimitive(true), (decoded.updates["ui.theme"] as JsonObject)["dark"])
    }

    @Test
    fun updateStateOmitsEmptyUpdates() {
        assertEquals(
            """{"type":"update_state"}""",
            roundTrip(SduiPatch.UpdateState()),
        )
    }

    @Test
    fun appendSectionItemsRoundTripsWithNodes() {
        val encoded = roundTrip(
            SduiPatch.AppendSectionItems(
                sectionId = "feed",
                items = listOf(TrackRow(trackRef = "track_9"), MediaCard(mediaRef = "album_1", variant = SduiMediaCardVariant.HERO)),
            ),
        )
        assertContains(encoded, "\"type\":\"append_section_items\"")
        assertContains(encoded, "\"sectionId\":\"feed\"")
        assertContains(encoded, "\"items\":[{\"type\":\"track_row\"")
        assertContains(encoded, "{\"type\":\"media_card\"")
    }

    @Test
    fun patchDocumentRoundTripsThroughCanonicalHelpers() {
        val document = SduiPatchDocument(
            screenId = "home",
            baseRevision = 4,
            patches = listOf(
                SduiPatch.RemoveSection(sectionId = "slot"),
                SduiPatch.UpdateState(updates = mapOf("filters.genre" to JsonPrimitive("jazz"))),
                SduiPatch.InsertAfter(
                    afterSectionId = "hero",
                    sections = listOf(SduiSection(sectionId = "promo")),
                ),
                SduiPatch.ReplaceSection(
                    sectionId = "carousel",
                    section = SduiSection(sectionId = "carousel"),
                ),
                SduiPatch.AppendSectionItems(sectionId = "feed", items = listOf(TrackRow(trackRef = "track_1"))),
            ),
        )
        val encoded = SduiContractJson.encodePatchDocument(document)
        val decoded = SduiContractJson.decodePatchDocument(encoded)
        assertEquals(document, decoded)
        assertEquals("home", decoded.screenId)
        assertEquals(4, decoded.baseRevision)
        assertEquals(5, decoded.patches.size)
        assertContains(encoded, "\"screenId\":\"home\"")
        assertContains(encoded, "\"baseRevision\":4")
        assertContains(encoded, "\"type\":\"remove_section\"")
        assertContains(encoded, "\"type\":\"update_state\"")
        assertContains(encoded, "\"type\":\"insert_after\"")
        assertContains(encoded, "\"type\":\"replace_section\"")
        assertContains(encoded, "\"type\":\"append_section_items\"")
    }

    @Test
    fun patchDocumentOmitsEmptyPatchList() {
        assertEquals(
            """{"screenId":"home","baseRevision":1}""",
            SduiContractJson.encodePatchDocument(SduiPatchDocument(screenId = "home", baseRevision = 1)),
        )
    }
}
