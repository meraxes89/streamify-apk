package com.streamify.sdui.contract

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Canonical JSON round-trip tests for the five [SduiText] leaves and the CLDR [SduiPluralForms]
 * model, including the exact canonical form of a Plural whose argName is left at its default.
 */
class SduiTextJsonRoundTripTest {

    private val json = SduiContractJson.json

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTrip(text: SduiText): String {
        val encoded = json.encodeToString(SduiText.serializer(), text)
        assertEquals(text, json.decodeFromString(SduiText.serializer(), encoded))
        return encoded
    }

    @Test
    fun literalRoundTrips() {
        assertEquals(
            """{"type":"literal","value":"Hello"}""",
            roundTrip(SduiText.Literal("Hello")),
        )
    }

    @Test
    fun resKeyRoundTripsAndOmitsEmptyArgs() {
        assertEquals(
            """{"type":"res","key":"home_title"}""",
            roundTrip(SduiText.ResKey("home_title")),
        )
        val encoded = roundTrip(
            SduiText.ResKey(key = "track_of_day", args = listOf(SduiExpr.StateRef("item.title"), SduiExpr.IntLit(3))),
        )
        assertContains(encoded, "\"type\":\"res\"")
        assertContains(encoded, "\"args\":[{\"type\":\"ref\",\"ref\":\"item.title\"},{\"type\":\"int\",\"value\":3}]")
    }

    @Test
    fun localizedMapRoundTrips() {
        val encoded = roundTrip(SduiText.LocalizedMap(mapOf("en" to "Hey {0}", "de-DE" to "Hallo {0}")))
        assertContains(encoded, "\"type\":\"map\"")
        assertContains(encoded, "\"values\":{\"en\":\"Hey {0}\",\"de-DE\":\"Hallo {0}\"}")
    }

    @Test
    fun tableRefRoundTrips() {
        val encoded = roundTrip(SduiText.TableRef(tableId = "home", key = "greeting", args = listOf(SduiExpr.StringLit("Streamify"))))
        assertContains(encoded, "\"type\":\"table\"")
        assertContains(encoded, "\"tableId\":\"home\"")
        assertContains(encoded, "\"key\":\"greeting\"")
        assertContains(encoded, "\"args\":[{\"type\":\"string\",\"value\":\"Streamify\"}]")
    }

    @Test
    fun pluralRoundTripsAndOmitsDefaultArgName() {
        val plural = SduiText.Plural(
            countRef = "feed.count",
            forms = SduiPluralForms(one = "1 song", other = "{count} songs"),
        )
        assertEquals(
            """{"type":"plural","countRef":"feed.count","forms":{"one":"1 song","other":"{count} songs"}}""",
            roundTrip(plural),
        )
    }

    @Test
    fun pluralEncodesCustomArgName() {
        val encoded = roundTrip(
            SduiText.Plural(
                countRef = "feed.count",
                forms = SduiPluralForms(other = "{n} songs"),
                argName = "n",
            ),
        )
        assertContains(encoded, "\"argName\":\"n\"")
    }

    @Test
    fun pluralFormsRoundTripWithAllCategoriesSet() {
        val forms = SduiPluralForms(
            zero = "no songs",
            one = "one song",
            two = "two songs",
            few = "a few songs",
            many = "many songs",
            other = "{count} songs",
        )
        val encoded = json.encodeToString(SduiPluralForms.serializer(), forms)
        assertEquals(
            """{"zero":"no songs","one":"one song","two":"two songs","few":"a few songs","many":"many songs","other":"{count} songs"}""",
            encoded,
        )
        assertEquals(forms, json.decodeFromString(SduiPluralForms.serializer(), encoded))
    }

    @Test
    fun pluralFormsOmitNullCategories() {
        val encoded = json.encodeToString(SduiPluralForms.serializer(), SduiPluralForms(other = "all"))
        assertEquals("""{"other":"all"}""", encoded)
    }
}
