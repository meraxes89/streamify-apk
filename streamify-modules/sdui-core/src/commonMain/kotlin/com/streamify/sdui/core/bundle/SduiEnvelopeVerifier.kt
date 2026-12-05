/**
 * Ed25519 envelope verification with acceptance-window and bounded replay guard.
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiCryptoPort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Verification mode separating network ingest (freshness + anti-rollback) from offline cold boot
 * (cryptographic integrity + screen binding without clock-skew or TTL self-DoS).
 */
enum class VerifyMode {
    NETWORK_INGEST,
    LOCAL_CACHE_BOOT,
}

/**
 * Verdict of one envelope verification.
 */
sealed interface SduiEnvelopeVerifyResult {
    /** Signature, digest, window and screen binding all check out. */
    object Valid : SduiEnvelopeVerifyResult

    /** Rejected; [detail] carries human-readable context. */
    data class Invalid(val reason: Reason, val detail: String? = null) : SduiEnvelopeVerifyResult

    /** Why an envelope was rejected. */
    enum class Reason {
        /** algorithm is not "ed25519". */
        UNKNOWN_ALGORITHM,

        /** keyId is not in the trusted key set. */
        UNKNOWN_KEY,

        /** payloadSha256 does not match the computed digest. */
        SHA_MISMATCH,

        /** The Ed25519 signature does not verify. */
        BAD_SIGNATURE,

        /** now is before timestampMs - maxClockSkewMs. */
        NOT_YET_VALID,

        /** now is past (expiresAt ?: timestampMs + defaultTtl) + maxClockSkewMs. */
        EXPIRED,

        /** The keyId|nonce pair was already seen within its acceptance window. */
        REPLAY,

        /** Envelope screenId does not match the requested screenId. */
        SCREEN_MISMATCH,

        /** Envelope revision is older than the persisted revision (downgrade rejected). */
        ROLLBACK_REJECTED,
    }
}

/**
 * Verifies [SignedEnvelope]s against a trusted Ed25519 key set.
 *
 * Check order: algorithm "ed25519" -> known keyId -> SHA-256(payload) == payloadSha256
 * (case-insensitive) -> acceptance window `[timestampMs - skew, (expiresAtMs ?:
 * timestampMs + defaultTtlMs) + skew]` (NOT_YET_VALID below, EXPIRED above) -> nonce replay
 * (key `"<keyId>|<nonce>"` in the bounded recent set) -> Ed25519 signature over
 * [SignedEnvelope.signingMessage]. On success the nonce is recorded and [Valid] returned.
 *
 * The entire verification runs under one mutex (all steps are synchronous CPU work); the
 * replay set is an insertion-ordered map `nonce -> acceptanceEndMs`, pruned of entries whose
 * window has closed and capped at [replayCapacity] by dropping the oldest entries.
 */
class SduiEnvelopeVerifier(
    private val crypto: SduiCryptoPort,
    private val clock: SduiClockPort,
    private val trustedKeys: Map<String, ByteArray>,
    private val maxClockSkewMs: Long = 10L * 60L * 1000L,
    private val defaultTtlMs: Long = 24L * 60L * 60L * 1000L,
    private val replayCapacity: Int = 1024,
) {

    private val mutex = Mutex()
    private val recentNonces = LinkedHashMap<String, Long>()

    /**
     * Full verification of [envelope]. Serialized: two concurrent verifications of the same
     * envelope cannot both miss the replay guard.
     */
    suspend fun verify(
        envelope: SignedEnvelope,
        expectedScreenId: String? = null,
        minRevision: Int = 0,
        mode: VerifyMode = VerifyMode.NETWORK_INGEST,
        enforceNonceReplay: Boolean = false,
    ): SduiEnvelopeVerifyResult = mutex.withLock {
        verifyLocked(envelope, expectedScreenId, minRevision, mode, enforceNonceReplay)
    }

    /**
     * Cold-boot SHA fast path: recomputes the payload digest via the crypto port and compares
     * it to `payloadSha256` (case-insensitive).
     */
    fun verifyFastIntegrity(envelope: SignedEnvelope): Boolean =
        crypto.sha256Hex(envelope.payload.encodeToByteArray()).equals(envelope.payloadSha256, ignoreCase = true)

    // ------------------------------------------------------------------ private helpers

    private fun verifyLocked(
        envelope: SignedEnvelope,
        expectedScreenId: String?,
        minRevision: Int,
        mode: VerifyMode,
        enforceNonceReplay: Boolean,
    ): SduiEnvelopeVerifyResult {
        if (envelope.schemaVersion != 1) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE,
                "unsupported envelope schemaVersion ${envelope.schemaVersion}",
            )
        }
        if (envelope.algorithm != ALGORITHM_ED25519) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.UNKNOWN_ALGORITHM,
                "algorithm '${envelope.algorithm}'",
            )
        }
        if (expectedScreenId != null && envelope.screenId.isNotEmpty() && envelope.screenId != expectedScreenId) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.SCREEN_MISMATCH,
                "expected screenId '$expectedScreenId', got '${envelope.screenId}'",
            )
        }
        val key = trustedKeys[envelope.keyId]
            ?: return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.UNKNOWN_KEY,
                "keyId '${envelope.keyId}'",
            )
        val digest = crypto.sha256Hex(envelope.payload.encodeToByteArray())
        if (!digest.equals(envelope.payloadSha256, ignoreCase = true)) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.SHA_MISMATCH,
                "expected ${envelope.payloadSha256}, computed $digest",
            )
        }
        val now = clock.nowMs()
        val windowEnd = (envelope.expiresAtMs ?: (envelope.timestampMs + defaultTtlMs)) + maxClockSkewMs
        if (mode == VerifyMode.NETWORK_INGEST) {
            val expiresAt = envelope.expiresAtMs
            if (expiresAt != null && expiresAt < envelope.timestampMs) {
                return SduiEnvelopeVerifyResult.Invalid(
                    SduiEnvelopeVerifyResult.Reason.EXPIRED,
                    "expiresAtMs $expiresAt precedes timestampMs ${envelope.timestampMs}",
                )
            }
            val windowStart = envelope.timestampMs - maxClockSkewMs
            if (now < windowStart) {
                return SduiEnvelopeVerifyResult.Invalid(
                    SduiEnvelopeVerifyResult.Reason.NOT_YET_VALID,
                    "now $now before window start $windowStart",
                )
            }
            if (now > windowEnd) {
                return SduiEnvelopeVerifyResult.Invalid(
                    SduiEnvelopeVerifyResult.Reason.EXPIRED,
                    "now $now past window end $windowEnd",
                )
            }
            if (minRevision > 0 && envelope.revision > 0 && envelope.revision < minRevision) {
                return SduiEnvelopeVerifyResult.Invalid(
                    SduiEnvelopeVerifyResult.Reason.ROLLBACK_REJECTED,
                    "envelope revision ${envelope.revision} < persisted revision $minRevision",
                )
            }
            if (enforceNonceReplay) {
                val nonceKey = "${envelope.keyId}|${envelope.nonce}"
                if (recentNonces.containsKey(nonceKey)) {
                    return SduiEnvelopeVerifyResult.Invalid(SduiEnvelopeVerifyResult.Reason.REPLAY, nonceKey)
                }
            }
        }
        val signatureBytes = try {
            SignedEnvelope.decodeSignature(envelope.signature)
        } catch (e: Exception) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE,
                "signature is not valid base64: ${e.message ?: "malformed"}",
            )
        }
        if (signatureBytes.size != 64) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE,
                "ed25519 signature must be 64 bytes, got ${signatureBytes.size}",
            )
        }
        val message = try {
            envelope.signingMessage().encodeToByteArray()
        } catch (e: IllegalArgumentException) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE,
                e.message ?: "malformed signing segment",
            )
        }
        if (!crypto.ed25519Verify(key, message, signatureBytes)) {
            return SduiEnvelopeVerifyResult.Invalid(
                SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE,
                "signature does not verify for keyId '${envelope.keyId}'",
            )
        }
        if (mode == VerifyMode.NETWORK_INGEST && enforceNonceReplay) {
            recordNonce("${envelope.keyId}|${envelope.nonce}", windowEnd, now)
        }
        return SduiEnvelopeVerifyResult.Valid
    }

    /**
     * Records the nonce, prunes entries whose acceptance window closed before [now], and drops
     * the oldest entries beyond [replayCapacity].
     */
    private fun recordNonce(nonceKey: String, acceptanceEndMs: Long, now: Long) {
        recentNonces[nonceKey] = acceptanceEndMs
        val iterator = recentNonces.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value < now) iterator.remove()
        }
        while (recentNonces.size > replayCapacity) {
            val eldest = recentNonces.keys.iterator().next()
            recentNonces.remove(eldest)
        }
    }

    private companion object {
        const val ALGORITHM_ED25519: String = "ed25519"
    }
}
