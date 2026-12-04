/**
 * Canonical JSON discipline for shipped SDUI payloads: minified (no whitespace, defaults and
 * nulls omitted) encoding through the single sanctioned [SduiContractJson] configuration, plus
 * the wire payload budget check against [SduiLimits.MAX_PAYLOAD_BYTES].
 */
package com.streamify.sdui.studio.canonical

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SignedEnvelope

object CanonicalJson {

    /**
     * Canonical minified encoding of a screen document; this exact text is the
     * [SignedEnvelope.payload] of a screen bundle.
     */
    fun encode(document: SduiScreenDocument): String = SduiContractJson.encodeScreen(document)

    /** Canonical minified encoding of a signed envelope (outer transport framing). */
    fun encodeEnvelope(envelope: SignedEnvelope): String = SduiContractJson.encodeEnvelope(envelope)

    /** UTF-8 byte size of a canonical payload — the number checked against the wire budget. */
    fun payloadBytes(json: String): Int = json.encodeToByteArray().size

    /** True when [json] fits the [SduiLimits.MAX_PAYLOAD_BYTES] wire budget (boundary inclusive). */
    fun fitsBudget(json: String): Boolean = payloadBytes(json) <= SduiLimits.MAX_PAYLOAD_BYTES
}
