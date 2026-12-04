/**
 * The canonical JSON codecs for the SDUI wire format — the only sanctioned serialization
 * entry points for screens, patch documents and envelopes across studio, core and compose.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.json.Json

/**
 * Single sanctioned [Json] configuration and the canonical encode/decode helpers for every
 * wire payload.
 *
 * Canonical means: minified (no pretty print), defaults omitted, nulls omitted. Decoding is
 * forward-tolerant: unknown keys are ignored, so a schemaVersion N-1 payload still decodes
 * into the current contract (new optional fields fall back to their defaults). One "type"
 * class discriminator is shared by every sealed hierarchy in the contract.
 */
object SduiContractJson {
    /**
     * Canonical configuration: `encodeDefaults = false`, `explicitNulls = false`,
     * `ignoreUnknownKeys = true`, `coerceInputValues = true`, strict (non-lenient) input,
     * class discriminator `"type"`.
     */
    val json: Json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        classDiscriminator = "type"
        isLenient = false
    }

    /**
     * Canonical minified encoding of a screen document; this exact text is the
     * [SignedEnvelope.payload] of a screen bundle.
     */
    fun encodeScreen(value: SduiScreenDocument): String =
        json.encodeToString(SduiScreenDocument.serializer(), value)

    /**
     * Decodes a screen document; keys unknown to this contract revision are ignored.
     */
    fun decodeScreen(value: String): SduiScreenDocument =
        json.decodeFromString(SduiScreenDocument.serializer(), value)

    /**
     * Canonical minified encoding of a patch document; this exact text is the
     * [SignedEnvelope.payload] of a patch bundle.
     */
    fun encodePatchDocument(value: SduiPatchDocument): String =
        json.encodeToString(SduiPatchDocument.serializer(), value)

    /**
     * Decodes a patch document; keys unknown to this contract revision are ignored.
     */
    fun decodePatchDocument(value: String): SduiPatchDocument =
        json.decodeFromString(SduiPatchDocument.serializer(), value)

    /**
     * Canonical minified encoding of a signed envelope (outer transport framing).
     */
    fun encodeEnvelope(value: SignedEnvelope): String =
        json.encodeToString(SignedEnvelope.serializer(), value)

    /**
     * Decodes a signed envelope; keys unknown to this contract revision are ignored.
     */
    fun decodeEnvelope(value: String): SignedEnvelope =
        json.decodeFromString(SignedEnvelope.serializer(), value)
}
