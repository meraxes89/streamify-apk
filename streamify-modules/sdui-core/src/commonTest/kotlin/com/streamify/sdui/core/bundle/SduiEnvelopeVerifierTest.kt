/**
 * Tests for [SduiEnvelopeVerifier]: the happy path and every rejection reason in check order
 * (algorithm, key, digest, acceptance window, replay, signature), the clock-skew grace around
 * expiry (pinned: an envelope that expired 1ms ago is still accepted — the window end is
 * extended by maxClockSkewMs), the default TTL, bounded replay-set pruning, and the SHA-only
 * fast integrity path used by the preloader.
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeCryptoPort
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SduiEnvelopeVerifierTest {

    private val clock = FakeClock()
    private val crypto = FakeCryptoPort()
    private val trustedKeys: Map<String, ByteArray> = mapOf("k1" to "trusted-pub-key-1".encodeToByteArray())

    private fun verifier(replayCapacity: Int = 1024): SduiEnvelopeVerifier =
        SduiEnvelopeVerifier(crypto, clock, trustedKeys, replayCapacity = replayCapacity)

    /**
     * Builds an envelope signed with the trusted key's [FakeCryptoPort.fakeSignature] oracle:
     * sha and signature are derived from the exact field values unless overridden. Check order
     * in [SduiEnvelopeVerifier.verify] makes the overrides for later checks irrelevant when an
     * earlier one rejects.
     */
    private fun envelope(
        payload: String = """{"screenId":"home"}""",
        keyId: String = "k1",
        nonce: String = "nonce-valid",
        timestampMs: Long = clock.now,
        expiresAtMs: Long? = null,
        shaOverride: String? = null,
        sigOverride: String? = null,
        algo: String = "ed25519",
    ): SignedEnvelope {
        val template = SignedEnvelope(
            keyId = keyId,
            algorithm = algo,
            timestampMs = timestampMs,
            expiresAtMs = expiresAtMs,
            nonce = nonce,
            payloadSha256 = shaOverride ?: crypto.sha256Hex(payload.encodeToByteArray()),
            payload = payload,
            signature = "",
        )
        val signingKey = trustedKeys[keyId] ?: ByteArray(0)
        val signature = sigOverride ?: SignedEnvelope.encodeSignature(
            crypto.fakeSignature(signingKey, template.signingMessage().encodeToByteArray()),
        )
        return template.copy(signature = signature)
    }

    // ------------------------------------------------------------- happy path & replay

    @Test
    fun `a well-formed envelope verifies Valid`() = runTest {
        assertEquals(SduiEnvelopeVerifyResult.Valid, verifier().verify(envelope(nonce = "nonce-fresh")))
    }

    @Test
    fun `a verified nonce replays while a different nonce on the same key verifies`() = runTest {
        val verifier = verifier()
        val first = envelope(nonce = "nonce-once")

        assertEquals(SduiEnvelopeVerifyResult.Valid, verifier.verify(first, enforceNonceReplay = true))
        assertEquals(
            SduiEnvelopeVerifyResult.Invalid(SduiEnvelopeVerifyResult.Reason.REPLAY, "k1|nonce-once"),
            verifier.verify(first, enforceNonceReplay = true),
            "the keyId|nonce pair is rejected on resubmission",
        )
        assertEquals(SduiEnvelopeVerifyResult.Valid, verifier.verify(envelope(nonce = "nonce-twice"), enforceNonceReplay = true))
    }

    // ------------------------------------------------------------- algorithm, key, digest

    @Test
    fun `UNKNOWN_ALGORITHM for anything but ed25519`() = runTest {
        val result = verifier().verify(envelope(algo = "rsa", nonce = "nonce-rsa"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.UNKNOWN_ALGORITHM, (result as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    @Test
    fun `UNKNOWN_KEY for a keyId outside the trusted set`() = runTest {
        val result = verifier().verify(envelope(keyId = "k9", nonce = "nonce-unknown-key"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.UNKNOWN_KEY, (result as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    @Test
    fun `SHA_MISMATCH for a tampered payload digest`() = runTest {
        val staleSha = crypto.sha256Hex("""{"screenId":"evil"}""".encodeToByteArray())
        val result = verifier().verify(envelope(shaOverride = staleSha, nonce = "nonce-sha"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.SHA_MISMATCH, (result as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    // ------------------------------------------------------------- signature

    @Test
    fun `BAD_SIGNATURE for a signature over the wrong message`() = runTest {
        val signedForOtherNonce = envelope(nonce = "nonce-other")
        val tampered = envelope(
            nonce = "nonce-this",
            sigOverride = signedForOtherNonce.signature, // well-formed bytes, wrong signing message
        )
        val result = verifier().verify(tampered)
        assertEquals(SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE, (result as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    @Test
    fun `BAD_SIGNATURE for a malformed base64 signature`() = runTest {
        val result = verifier().verify(envelope(sigOverride = "!!!not-base64!!!", nonce = "nonce-bad-b64"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE, (result as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    // ------------------------------------------------------------- acceptance window

    @Test
    fun `NOT_YET_VALID beyond the clock skew, accepted at now plus 9 minutes`() = runTest {
        val skew = 10L * 60L * 1000L

        val tooEarly = verifier().verify(envelope(timestampMs = clock.now + skew + 60_000, nonce = "nonce-future"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.NOT_YET_VALID, (tooEarly as SduiEnvelopeVerifyResult.Invalid).reason)

        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier().verify(envelope(timestampMs = clock.now + skew - 60_000, nonce = "nonce-near-future")),
        )
    }

    @Test
    fun `EXPIRED only past the grace window, still valid 1ms after expiry`() = runTest {
        val skew = 10L * 60L * 1000L
        // PIN (spec deviation): expiresAtMs = now - 1 does NOT yield EXPIRED — the acceptance
        // window end is (expiresAtMs + maxClockSkewMs), so a just-expired envelope stays
        // acceptable for another skew window; only now - skew - 1 is past the window.
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier().verify(
                envelope(
                    timestampMs = clock.now - 60_000,
                    expiresAtMs = clock.now - 1,
                    nonce = "nonce-just-expired",
                ),
            ),
        )
        val expired = verifier().verify(
            envelope(
                timestampMs = clock.now - skew - 60_000,
                expiresAtMs = clock.now - skew - 1,
                nonce = "nonce-long-expired",
            ),
        )
        assertEquals(SduiEnvelopeVerifyResult.Reason.EXPIRED, (expired as SduiEnvelopeVerifyResult.Invalid).reason)
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier().verify(envelope(expiresAtMs = clock.now + 3_600_000, nonce = "nonce-valid-window")),
        )
    }

    @Test
    fun `the default TTL expires a 25h-old envelope and accepts a 23h-old one`() = runTest {
        val hour = 3_600_000L

        val expired = verifier().verify(envelope(timestampMs = clock.now - 25 * hour, nonce = "nonce-25h"))
        assertEquals(SduiEnvelopeVerifyResult.Reason.EXPIRED, (expired as SduiEnvelopeVerifyResult.Invalid).reason)
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier().verify(envelope(timestampMs = clock.now - 23 * hour, nonce = "nonce-23h")),
        )
    }

    // ------------------------------------------------------------- replay-set pruning

    @Test
    fun `the replay set prunes the oldest nonce beyond replayCapacity`() = runTest {
        val verifier = verifier(replayCapacity = 3)

        repeat(3) { index ->
            assertEquals(
                SduiEnvelopeVerifyResult.Valid,
                verifier.verify(envelope(nonce = "nonce-$index"), enforceNonceReplay = true),
            )
        }
        // inserting a 4th nonce drops the eldest (nonce-0) from the bounded set
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier.verify(envelope(nonce = "nonce-4"), enforceNonceReplay = true),
        )
        val stillTracked = verifier.verify(envelope(nonce = "nonce-1"), enforceNonceReplay = true)
        assertEquals(
            SduiEnvelopeVerifyResult.Reason.REPLAY,
            (stillTracked as SduiEnvelopeVerifyResult.Invalid).reason,
            "nonce-1 is still inside the capacity-3 set",
        )
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier.verify(envelope(nonce = "nonce-0"), enforceNonceReplay = true),
            "the pruned eldest nonce verifies again",
        )
    }

    @Test
    fun `LOCAL_CACHE_BOOT verifies signature and digest without rejecting expired envelopes`() = runTest {
        val expired = envelope(
            timestampMs = clock.now - 72 * 3_600_000L,
            expiresAtMs = clock.now - 48 * 3_600_000L,
            nonce = "nonce-offline-cache",
        )
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            verifier().verify(expired, mode = VerifyMode.LOCAL_CACHE_BOOT),
        )
    }

    @Test
    fun `NETWORK_INGEST rejects cross-screen substitution and revision rollback`() = runTest {
        val v = verifier()
        val signingKey = trustedKeys["k1"]!!
        val promo = envelope(nonce = "nonce-promo").copy(screenId = "promo", revision = 5)
        val promoSigned = promo.copy(
            signature = SignedEnvelope.encodeSignature(
                crypto.fakeSignature(signingKey, promo.signingMessage().encodeToByteArray()),
            ),
        )
        val mismatch = v.verify(promoSigned, expectedScreenId = "home", mode = VerifyMode.NETWORK_INGEST)
        assertEquals(SduiEnvelopeVerifyResult.Reason.SCREEN_MISMATCH, (mismatch as SduiEnvelopeVerifyResult.Invalid).reason)

        val homeOld = envelope(nonce = "nonce-old").copy(screenId = "home", revision = 2)
        val homeOldSigned = homeOld.copy(
            signature = SignedEnvelope.encodeSignature(
                crypto.fakeSignature(signingKey, homeOld.signingMessage().encodeToByteArray()),
            ),
        )
        val rollback = v.verify(homeOldSigned, expectedScreenId = "home", minRevision = 5, mode = VerifyMode.NETWORK_INGEST)
        assertEquals(SduiEnvelopeVerifyResult.Reason.ROLLBACK_REJECTED, (rollback as SduiEnvelopeVerifyResult.Invalid).reason)
    }

    // ------------------------------------------------------------- fast integrity

    @Test
    fun `verifyFastIntegrity checks only the payload digest`() = runTest {
        val good = envelope(nonce = "nonce-fast-ok")
        assertTrue(verifier().verifyFastIntegrity(good), "a matching digest passes the fast path")

        val tampered = envelope(shaOverride = crypto.sha256Hex("other".encodeToByteArray()), nonce = "nonce-fast-tampered")
        assertFalse(verifier().verifyFastIntegrity(tampered), "a stale digest fails the fast path")

        // PIN: the fast path performs NO Ed25519 check — an envelope whose digest was recomputed
        // over its (forged) payload but whose signature is garbage still passes fast integrity,
        // while the full verify rejects it with BAD_SIGNATURE. This is exactly why the preloader
        // may only use the fast path for bundles fully verified in a previous session.
        val forged = envelope(
            payload = """{"screenId":"forged"}""",
            nonce = "nonce-fast-forged",
            sigOverride = SignedEnvelope.encodeSignature("garbage".encodeToByteArray()),
        )
        assertTrue(verifier().verifyFastIntegrity(forged), "matching sha + garbage signature still passes the fast path")
        val full = verifier().verify(forged)
        assertEquals(SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE, (full as SduiEnvelopeVerifyResult.Invalid).reason)
    }
}
