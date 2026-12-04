/**
 * The Ed25519-signed transport envelope for shipped SDUI payloads (screen bundles and patch
 * documents) plus the bundle-manifest kill switch.
 */
@file:OptIn(ExperimentalEncodingApi::class)

package com.streamify.sdui.contract

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.Serializable

/**
 * Ed25519-signed envelope carrying one shipped SDUI payload verbatim.
 *
 * Field semantics:
 * - [payload]: the canonical minified JSON text of the shipped document (screen bundle or
 *   patch document), transported verbatim — the receiver hashes and parses these exact bytes
 *   and never re-serializes before verification.
 * - [payloadSha256]: lowercase-hex SHA-256 of the payload's UTF-8 bytes. Cold-boot fast-path
 *   integrity check: bundles already verified in a previous session can skip Ed25519
 *   verification by comparing this digest against the stored payload digest.
 * - [signature]: Base64 (standard alphabet, with padding) of the RAW 64-byte Ed25519 signature
 *   over [signingMessage]. Encode/decode via [encodeSignature]/[decodeSignature] so the
 *   signer (tools/sdui-studio) and the verifier (sdui-core) share one exact framing.
 * - [timestampMs]/[expiresAtMs]: the acceptance window; envelopes dated outside it are
 *   rejected as expired (EXPIRED_BUNDLE).
 * - [nonce]: replay guard; the runtime tracks seen nonces within the acceptance window and
 *   rejects duplicates (REPLAY_DETECTED).
 */
@Serializable
data class SignedEnvelope(
    val schemaVersion: Int = 1,
    val keyId: String,
    val algorithm: String = "ed25519",
    val timestampMs: Long,
    val expiresAtMs: Long? = null,
    val nonce: String,
    val payloadSha256: String,
    val payload: String,
    val signature: String,
    val screenId: String = "",
    val revision: Int = 0,
) {
    /**
     * The exact string covered by the Ed25519 signature — the studio signs exactly this string
     * and the runtime verifies exactly this string.
     */
    fun signingMessage(): String = signingMessage(
        schemaVersion = schemaVersion,
        keyId = keyId,
        algorithm = algorithm,
        timestampMs = timestampMs,
        expiresAtMs = expiresAtMs,
        nonce = nonce,
        payloadSha256 = payloadSha256,
        screenId = screenId,
        revision = revision,
    )

    companion object {
        /**
         * Frozen signing-message framing:
         * - v1 (when [screenId] is empty and [revision] == 0):
         *   `sdui-envelope-v1|schemaVersion|keyId|algorithm|timestampMs|expiresAtMs|nonce|payloadSha256`
         * - v2 (domain-separated, binding [screenId] and [revision]):
         *   `streamify-sdui-envelope-v2|schemaVersion|keyId|algorithm|screenId|revision|timestampMs|expiresAtMs|nonce|payloadSha256`
         */
        fun signingMessage(
            schemaVersion: Int,
            keyId: String,
            algorithm: String,
            timestampMs: Long,
            expiresAtMs: Long?,
            nonce: String,
            payloadSha256: String,
            screenId: String = "",
            revision: Int = 0,
        ): String {
            requireSafeSegment("keyId", keyId)
            requireSafeSegment("algorithm", algorithm)
            requireSafeSegment("nonce", nonce)
            requireSafeSegment("payloadSha256", payloadSha256)
            requireSafeSegment("screenId", screenId)
            if (screenId.isEmpty() && revision == 0) {
                return "sdui-envelope-v1|$schemaVersion|$keyId|$algorithm|$timestampMs|" +
                    "${expiresAtMs?.toString() ?: ""}|$nonce|$payloadSha256"
            }
            return "streamify-sdui-envelope-v2|$schemaVersion|$keyId|$algorithm|$screenId|$revision|" +
                "$timestampMs|${expiresAtMs?.toString() ?: ""}|$nonce|$payloadSha256"
        }

        private fun requireSafeSegment(name: String, value: String) {
            require('|' !in value && '\n' !in value && '\r' !in value) {
                "$name must not contain '|', '\\n', or '\\r'"
            }
        }

        /**
         * Encodes the raw 64-byte Ed25519 signature as the wire format: standard-alphabet
         * Base64 with padding.
         */
        fun encodeSignature(rawSignature: ByteArray): String = Base64.Default.encode(rawSignature)

        /**
         * Decodes a wire [signature][SignedEnvelope.signature] back into raw Ed25519 bytes;
         * inverse of [encodeSignature].
         */
        fun decodeSignature(encodedSignature: String): ByteArray = Base64.Default.decode(encodedSignature)
    }
}

/**
 * Remote kill switch traveling with bundle manifests. While [active] is true the runtime must
 * fall back to the last-good screen (or the embedded fallback spec) and stop rendering
 * server-driven content for the affected surface; [reason] explains the outage in-app.
 */
@Serializable
data class SduiKillSwitch(
    val active: Boolean = false,
    val reason: SduiText? = null,
)
