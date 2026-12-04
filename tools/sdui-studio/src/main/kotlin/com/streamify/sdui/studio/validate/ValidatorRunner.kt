/**
 * The validator runner: decode a payload through the canonical codecs, then run sdui-core's
 * [SduiValidator] over the decoded document with the caller's shell policy and the payload's
 * own byte size — and turn the outcome into a human-readable report and a CI exit code.
 *
 * Pinned exit-code design: 0 = decoded and valid, 1 = decoded but invalid, 2 = the payload did
 * not decode at all (malformed JSON / wrong shape), which is an input error rather than a
 * validation failure.
 */
package com.streamify.sdui.studio.validate

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.validate.SduiValidationResult
import com.streamify.sdui.core.validate.SduiValidator
import com.streamify.sdui.studio.canonical.CanonicalJson
import kotlinx.serialization.SerializationException

/**
 * Outcome of one runner pass.
 *
 * @property decoded true when the payload decoded into an [com.streamify.sdui.contract.SduiScreenDocument].
 * @property decodeError the raw decoder message when decoding failed; null otherwise.
 * @property validation the validator result; null exactly when decoding failed.
 */
data class SduiRunnerOutcome(
    val decoded: Boolean,
    val decodeError: String? = null,
    val validation: SduiValidationResult? = null,
) {
    /** True only when the payload decoded AND passed every validation rule. */
    val passed: Boolean get() = decoded && validation?.isValid == true
}

/**
 * Stateless runner over payloads; holds only the (stateless, shareable) [validator].
 */
class ValidatorRunner(private val validator: SduiValidator = SduiValidator()) {

    /**
     * Decodes [payloadJson] and validates the decoded document under [shell]. The payload's own
     * UTF-8 byte size is passed to the validator so the [com.streamify.sdui.contract.SduiLimits]
     * budget rule sees the exact shipped size.
     */
    fun run(payloadJson: String, shell: ShellConfig = ShellConfig()): SduiRunnerOutcome {
        val document = try {
            SduiContractJson.decodeScreen(payloadJson)
        } catch (e: SerializationException) {
            return SduiRunnerOutcome(decoded = false, decodeError = e.message ?: "malformed payload")
        } catch (e: IllegalArgumentException) {
            return SduiRunnerOutcome(decoded = false, decodeError = e.message ?: "malformed payload")
        }
        val payloadBytes = CanonicalJson.payloadBytes(payloadJson)
        val validation = validator.validateDocument(document, shell, payloadBytes)
        return SduiRunnerOutcome(decoded = true, validation = validation)
    }

    /**
     * Human-readable report. Validation failures render one line per error as
     * "ISSUE_CODE path: message"; decode failures render a single "DECODE_ERROR: ..." line.
     */
    fun render(outcome: SduiRunnerOutcome): String = when {
        !outcome.decoded ->
            "DECODE_ERROR: ${outcome.decodeError ?: "payload does not decode as SduiScreenDocument"}"

        outcome.validation == null ->
            "DECODE_ERROR: no validation result available"

        outcome.validation.isValid ->
            "OK: payload validates (0 errors)"

        else -> buildString {
            append("FAILED: ${outcome.validation.errors.size} validation error(s)")
            for (error in outcome.validation.errors) {
                append("\n")
                append(error.issue.name).append(' ').append(error.path).append(": ").append(error.message)
            }
        }
    }

    /** CI exit code: 0 valid, 1 invalid, 2 undecodable. */
    fun exitCode(outcome: SduiRunnerOutcome): Int = when {
        !outcome.decoded -> 2
        outcome.validation == null -> 2
        outcome.validation.isValid -> 0
        else -> 1
    }
}
