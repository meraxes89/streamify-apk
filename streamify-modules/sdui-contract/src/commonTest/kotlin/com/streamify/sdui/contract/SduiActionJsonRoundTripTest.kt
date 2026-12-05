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
 * Canonical JSON round-trip tests for the six [SduiAction] leaves, including free-form
 * JsonObject payloads and the defaults-omitted canonical form of Navigate and OpenUrl.
 */
class SduiActionJsonRoundTripTest {

    private val json = SduiContractJson.json

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTrip(action: SduiAction): String {
        val encoded = json.encodeToString(SduiAction.serializer(), action)
        assertEquals(action, json.decodeFromString(SduiAction.serializer(), encoded))
        return encoded
    }

    @Test
    fun navigateRoundTripsWithEntryMode() {
        val encoded = roundTrip(SduiAction.Navigate(route = "playlist_detail", entryMode = SduiEntryMode.MODAL))
        assertContains(encoded, "\"type\":\"navigate\"")
        assertContains(encoded, "\"route\":\"playlist_detail\"")
        assertContains(encoded, "\"entryMode\":\"modal\"")
    }

    @Test
    fun navigateOmitsDefaultEntryMode() {
        assertEquals(
            """{"type":"navigate","route":"home"}""",
            roundTrip(SduiAction.Navigate(route = "home")),
        )
    }

    @Test
    fun openUrlRoundTripsWithExternalFlag() {
        val encoded = roundTrip(SduiAction.OpenUrl(url = "https://streamify.example.com/promo", external = false))
        assertEquals(
            """{"type":"open_url","url":"https://streamify.example.com/promo","external":false}""",
            encoded,
        )
    }

    @Test
    fun openUrlOmitsDefaultExternalTrue() {
        assertEquals(
            """{"type":"open_url","url":"https://streamify.example.com/go"}""",
            roundTrip(SduiAction.OpenUrl(url = "https://streamify.example.com/go")),
        )
    }

    @Test
    fun emitRoundTripsWithJsonObjectPayload() {
        val payload: JsonObject = buildJsonObject {
            put("cta", "hero_banner")
            put("index", 3)
        }
        val encoded = roundTrip(SduiAction.Emit(name = "sdui.cta_tapped", payload = payload))
        assertContains(encoded, "\"type\":\"emit\"")
        assertContains(encoded, "\"name\":\"sdui.cta_tapped\"")
        assertContains(encoded, "\"payload\":{\"cta\":\"hero_banner\",\"index\":3}")

        val decoded = json.decodeFromString(SduiAction.serializer(), encoded)
        assertTrue(decoded is SduiAction.Emit)
        assertEquals(payload, decoded.payload)
        assertEquals(JsonPrimitive("hero_banner"), decoded.payload?.get("cta"))
    }

    @Test
    fun emitOmitsNullPayload() {
        assertEquals(
            """{"type":"emit","name":"sdui.banner_viewed"}""",
            roundTrip(SduiAction.Emit(name = "sdui.banner_viewed")),
        )
    }

    @Test
    fun setStateRoundTripsWithPolymorphicValueExpression() {
        val encoded = roundTrip(
            SduiAction.SetState(ref = "filters.genre", value = SduiExpr.StateRef("suggested.genre")),
        )
        assertContains(encoded, "\"type\":\"set_state\"")
        assertContains(encoded, "\"ref\":\"filters.genre\"")
        assertContains(encoded, "\"value\":{\"type\":\"ref\",\"ref\":\"suggested.genre\"}")
    }

    @Test
    fun copyToClipboardRoundTrips() {
        val encoded = roundTrip(SduiAction.CopyToClipboard(text = SduiText.Literal("streamify.fm/listen")))
        assertEquals(
            """{"type":"copy","text":{"type":"literal","value":"streamify.fm/listen"}}""",
            encoded,
        )
    }

    @Test
    fun customRoundTripsWithParams() {
        val params: JsonObject = buildJsonObject {
            put("band", "bass")
            put("level", 8)
        }
        val encoded = roundTrip(SduiAction.Custom(actionId = "open_equalizer", params = params))
        assertContains(encoded, "\"type\":\"custom\"")
        assertContains(encoded, "\"actionId\":\"open_equalizer\"")
        assertContains(encoded, "\"params\":{\"band\":\"bass\",\"level\":8}")
    }

    @Test
    fun customOmitsNullParams() {
        assertEquals(
            """{"type":"custom","actionId":"open_equalizer"}""",
            roundTrip(SduiAction.Custom(actionId = "open_equalizer")),
        )
    }
}
