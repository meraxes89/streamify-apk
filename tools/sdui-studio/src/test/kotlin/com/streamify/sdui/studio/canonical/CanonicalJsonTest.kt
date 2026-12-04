/**
 * Tests for canonical JSON discipline: DSL documents round-trip through the canonical codec
 * byte-identically (decode == document), the encoding is minified with defaults and nulls
 * omitted, and the payload byte size pins the 256 KiB wire budget exactly at its boundary.
 */
package com.streamify.sdui.studio.canonical

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.contract.TypoToken
import com.streamify.sdui.studio.dsl.GoldenScreens
import com.streamify.sdui.studio.dsl.lit
import com.streamify.sdui.studio.dsl.sduiScreen
// (section/spacer/tokenText are builder members, not top-level functions — no import needed)
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CanonicalJsonTest {

    @Test
    fun `a DSL document round-trips through canonical JSON`() {
        val document = GoldenScreens.homeScreen()
        val json = CanonicalJson.encode(document)
        assertEquals(document, SduiContractJson.decodeScreen(json))
        // and the codec is stable: re-encoding the decoded document is byte-identical
        assertEquals(json, CanonicalJson.encode(SduiContractJson.decodeScreen(json)))
    }

    @Test
    fun `canonical encoding is minified with no whitespace between tokens`() {
        // Strings deliberately free of spaces so a space can only be structural whitespace.
        val document = sduiScreen("compact") {
            section("s1") {
                tokenText(lit("no_spaces_here"), typo = TypoToken.TITLE_LARGE)
            }
        }
        val json = CanonicalJson.encode(document)
        assertFalse(json.contains(' '), "no spaces: $json")
        assertFalse(json.contains('\n'))
        assertFalse(json.contains('\t'))
        assertFalse(json.contains('\r'))
    }

    @Test
    fun `defaults and nulls are omitted from the wire`() {
        assertEquals(
            """{"schemaVersion":1,"screenId":"empty"}""",
            CanonicalJson.encode(sduiScreen("empty") {}),
        )
    }

    @Test
    fun `a bare spacer encodes to a bare discriminator`() {
        assertEquals(
            """{"schemaVersion":1,"screenId":"spacers","sections":[{"sectionId":"s","children":[{"type":"spacer"}]}]}""",
            CanonicalJson.encode(sduiScreen("spacers") { section("s") { spacer() } }),
        )
    }

    @Test
    fun `payloadBytes counts the UTF-8 byte size`() {
        val json = CanonicalJson.encode(GoldenScreens.homeScreen())
        assertEquals(json.encodeToByteArray().size, CanonicalJson.payloadBytes(json))
        assertTrue(CanonicalJson.payloadBytes(json) in 1 until SduiLimits.MAX_PAYLOAD_BYTES)
    }

    @Test
    fun `fitsBudget pins the 256 KiB boundary`() {
        assertEquals(256 * 1024, SduiLimits.MAX_PAYLOAD_BYTES, "the budget constant is frozen")
        assertTrue(CanonicalJson.fitsBudget("x".repeat(SduiLimits.MAX_PAYLOAD_BYTES)), "exactly at the limit fits")
        assertFalse(CanonicalJson.fitsBudget("x".repeat(SduiLimits.MAX_PAYLOAD_BYTES + 1)), "one byte over does not")
        assertTrue(CanonicalJson.fitsBudget(CanonicalJson.encode(GoldenScreens.homeScreen())))
    }

    @Test
    fun `envelope encoding round-trips and stays minified`() {
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val envelope = SignedEnvelope(
            keyId = "ci_key_1",
            timestampMs = 1_726_000_000_000L,
            nonce = "0123456789abcdef0123456789abcdef",
            payloadSha256 = "00".repeat(32),
            payload = payload,
            signature = "AAECAw==",
        )
        val encoded = CanonicalJson.encodeEnvelope(envelope)
        assertEquals(envelope, SduiContractJson.decodeEnvelope(encoded))
        assertFalse(encoded.contains("\n"))
        assertFalse(encoded.contains("\t"))
        assertFalse(encoded.contains(": "))
        assertFalse(encoded.contains(", "))
    }
}
