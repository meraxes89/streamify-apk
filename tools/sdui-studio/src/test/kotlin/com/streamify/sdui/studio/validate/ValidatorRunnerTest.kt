/**
 * Tests for the validator runner: the golden screen passes under its shell; an invalid bundle
 * reports the exact violated issues; malformed JSON fails to decode with the pinned exit code
 * 2; shell policy gates navigation routes; the rendered report carries issue codes and paths;
 * the payload budget trips PAYLOAD_TOO_LARGE; unknown keys decode tolerantly; and an envelope
 * payload validates through the envelope round trip.
 */
package com.streamify.sdui.studio.validate

import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.TokenButton
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.validate.SduiValidationIssue
import com.streamify.sdui.studio.canonical.CanonicalJson
import com.streamify.sdui.studio.dsl.GoldenScreens
import com.streamify.sdui.studio.dsl.lit
import com.streamify.sdui.studio.dsl.sduiScreen
// (section/tokenText are builder members, not top-level functions — no import needed)
import com.streamify.sdui.studio.sign.JvmEd25519CryptoPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ValidatorRunnerTest {

    private val runner = ValidatorRunner()

    // --------------------------------------------------------------------- happy path

    @Test
    fun `the golden screen passes validation under its shell`() {
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val outcome = runner.run(payload, GoldenScreens.homeShell())
        assertTrue(outcome.decoded)
        assertTrue(outcome.passed)
        assertNotNull(outcome.validation)
        assertTrue(outcome.validation!!.isValid)
        assertEquals(0, runner.exitCode(outcome))
        assertTrue(runner.render(outcome).startsWith("OK:"))
    }

    @Test
    fun `an invalid bundle reports the exact violated issues`() {
        val invalid = SduiScreenDocument(
            schemaVersion = 1,
            screenId = "bad",
            sections = listOf(
                SduiSection(
                    sectionId = "s",
                    children = listOf(
                        TokenButton(
                            label = SduiText.Literal("Go"),
                            action = SduiAction.Navigate("secret_route"),
                        ),
                        TokenText(text = SduiText.ResKey("k", listOf(SduiExpr.StateRef("undeclared_ref")))),
                    ),
                ),
            ),
        )
        val outcome = runner.run(CanonicalJson.encode(invalid))
        assertTrue(outcome.decoded)
        assertFalse(outcome.passed)
        val issues = outcome.validation!!.errors.map { it.issue }.toSet()
        assertTrue(SduiValidationIssue.ROUTE_NOT_ALLOWED in issues)
        assertTrue(SduiValidationIssue.UNDECLARED_STATE_REF in issues)
        assertEquals(1, runner.exitCode(outcome))
    }

    // --------------------------------------------------------------------- decode failures

    @Test
    fun `malformed JSON fails to decode and exits 2`() {
        // "{"schemaVersion":1}" is decodable JSON but not a decodable SduiScreenDocument
        // (required screenId missing) — a decode failure, not a validation failure.
        for (malformed in listOf("{not json", "", """{"schemaVersion":1}""")) {
            val outcome = runner.run(malformed)
            assertFalse(outcome.decoded)
            assertFalse(outcome.passed)
            assertNotNull(outcome.decodeError)
            assertEquals(2, runner.exitCode(outcome))
            assertTrue(runner.render(outcome).startsWith("DECODE_ERROR:"))
        }
    }

    @Test
    fun `unknown keys are tolerated on decode`() {
        val json = CanonicalJson.encode(GoldenScreens.homeScreen())
        val extended = json.dropLast(1) + ""","futureField":{"nested":[1,2]}}"""
        val outcome = runner.run(extended, GoldenScreens.homeShell())
        assertTrue(outcome.passed, "forward-tolerant decode: ${outcome.decodeError ?: runner.render(outcome)}")
    }

    // --------------------------------------------------------------------- shell policy

    @Test
    fun `shell policy gates navigation routes`() {
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val strict = runner.run(payload, ShellConfig(deepLinkAllowlist = listOf("home")))
        assertFalse(strict.passed)
        assertTrue(strict.validation!!.errors.all { it.issue == SduiValidationIssue.ROUTE_NOT_ALLOWED })
        assertEquals(1, runner.exitCode(strict))
        // with the allowlist covering "search" and "playlist*", the same payload passes
        assertTrue(runner.run(payload, GoldenScreens.homeShell()).passed)
    }

    // --------------------------------------------------------------------- report rendering

    @Test
    fun `the report renders issue codes and paths`() {
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val outcome = runner.run(payload, ShellConfig(deepLinkAllowlist = listOf("home")))
        val report = runner.render(outcome)
        assertTrue(report.contains("ROUTE_NOT_ALLOWED"))
        assertTrue(report.contains(".action.route: "))
        assertTrue(report.contains("overlay.section.children[0].action.route"))
        assertTrue(report.contains(": "))
    }

    // --------------------------------------------------------------------- payload budget

    @Test
    fun `an over-budget payload reports PAYLOAD_TOO_LARGE`() {
        val big = sduiScreen("big") {
            section("s") {
                tokenText(lit("x".repeat(300_000)))
            }
        }
        val payload = CanonicalJson.encode(big)
        assertTrue(CanonicalJson.payloadBytes(payload) > 256 * 1024)
        val outcome = runner.run(payload)
        assertFalse(outcome.passed)
        assertTrue(outcome.validation!!.errors.any { it.issue == SduiValidationIssue.PAYLOAD_TOO_LARGE })
        assertEquals(1, runner.exitCode(outcome))
        assertTrue(runner.render(outcome).contains("PAYLOAD_TOO_LARGE payload:"))
    }

    // --------------------------------------------------------------------- envelope payloads

    @Test
    fun `an envelope payload validates through the round trip`() {
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val envelope = SignedEnvelope(
            keyId = "k1",
            timestampMs = 1L,
            nonce = "n1",
            payloadSha256 = JvmEd25519CryptoPort().sha256Hex(payload.encodeToByteArray()),
            payload = payload,
            signature = SignedEnvelope.encodeSignature(ByteArray(64)),
        )
        val encoded = CanonicalJson.encodeEnvelope(envelope)
        assertEquals(envelope, SduiContractJson.decodeEnvelope(encoded))
        // the verifier consumes the payload verbatim — the runner validates exactly those bytes
        val outcome = runner.run(SduiContractJson.decodeEnvelope(encoded).payload, GoldenScreens.homeShell())
        assertTrue(outcome.passed)
        assertEquals(0, runner.exitCode(outcome))
    }
}
