package com.streamify.announcements

import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * JVM parity tests for the Ed25519 manifest signature verifier (#618):
 * valid signatures verify; tampered payloads, tampered/truncated/malformed
 * signatures, and wrong keys fail closed. Uses a locally generated Ed25519
 * keypair (no network, no fixtures on disk) and signs with the JDK's own
 * Ed25519 implementation, so the app verifier's X509-SPKI reconstruction
 * and java.security wiring is exercised end to end.
 *
 * The raw public key is what the pinned-hex format stores (32 bytes), and
 * the verifier must rebuild the SPKI header itself — exactly the production
 * path for `PinnedManifestSignatureVerifier`.
 */
class Ed25519ManifestSignatureVerifierJvmTest {

    private val verifier = Ed25519ManifestSignatureVerifier()

    private class Ed25519Key(
        val publicKeyRawHex: String,
        val sign: (String) -> String,
    )

    /**
     * Generates a fresh Ed25519 keypair whose raw public key is exported in the
     * pinned 64-hex-char format the app pins (`announcementReleasePubkeyHex`).
     */
    private fun newKey(): Ed25519Key {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").genKeyPair()
        // EdECPublicKey.getEncoded() is X509/SPKI: 12-byte header + 32 raw bytes.
        val spki = keyPair.public.encoded
        require(spki.size == 44) { "expected 44-byte SPKI, got ${spki.size}" }
        val rawPublic = spki.copyOfRange(12, 44)
        val privateKey = keyPair.private
        return Ed25519Key(
            publicKeyRawHex = rawPublic.toHex(),
            sign = { payload ->
                val sig = Signature.getInstance("Ed25519")
                sig.initSign(privateKey)
                sig.update(payload.toByteArray(Charsets.UTF_8))
                sig.sign().toHex()
            },
        )
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    // ── Valid signatures ───────────────────────────────────────────────────────

    @Test
    fun validSignatureVerifies() {
        val key = newKey()
        val payload = """{"version":"1.2.0","announcements":[]}"""

        val signatureHex = key.sign(payload)

        assertTrue(
            verifier.verify(payload, signatureHex, key.publicKeyRawHex),
            "a signature produced by the matching private key must verify",
        )
    }

    @Test
    fun validSignatureVerifiesThroughPinnedWrapper() {
        val key = newKey()
        val payload = """{"version":"1.2.0"}"""
        val signatureHex = key.sign(payload)

        val pinned = PinnedManifestSignatureVerifier(verifier)

        assertTrue(pinned.verify(payload, signatureHex, key.publicKeyRawHex))
        // The wrapper must delegate with identical semantics, and the production
        // pinned key constant must be 64 hex chars (32 raw bytes) when present.
        val productionPin = PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX
        assertTrue(
            productionPin.length == 64 && productionPin.all { it in '0'..'9' || it in 'a'..'f' },
            "pinned release pubkey must be a 64-char hex string",
        )
    }

    // ── Tampered payloads ──────────────────────────────────────────────────────

    @Test
    fun tamperedPayloadFailsClosed() {
        val key = newKey()
        val payload = """{"version":"1.2.0","announcements":[]}"""
        val signatureHex = key.sign(payload)

        val tampered = payload.replace("1.2.0", "9.9.9")

        assertFalse(
            verifier.verify(tampered, signatureHex, key.publicKeyRawHex),
            "signature over a different payload must NOT verify",
        )
    }

    @Test
    fun signatureFromDifferentKeyFailsClosed() {
        val signingKey = newKey()
        val pinningKey = newKey() // different keypair entirely
        val payload = """{"version":"1.2.0"}"""

        val signatureHex = signingKey.sign(payload)

        assertFalse(
            verifier.verify(payload, signatureHex, pinningKey.publicKeyRawHex),
            "a signature by another key must NOT verify against the pinned key",
        )
    }

    // ── Malformed / truncated inputs ──────────────────────────────────────────

    @Test
    fun truncatedSignatureFailsClosed() {
        val key = newKey()
        val payload = """{"version":"1.2.0"}"""
        val signatureHex = key.sign(payload)

        assertFalse(
            verifier.verify(payload, signatureHex.dropLast(2), key.publicKeyRawHex),
            "a 63-byte (126 hex char) signature must fail the length gate",
        )
        assertFalse(
            verifier.verify(payload, signatureHex + "ab", key.publicKeyRawHex),
            "an oversized (130 hex char) signature must fail the length gate",
        )
    }

    @Test
    fun malformedHexSignatureFailsClosed() {
        val key = newKey()
        val payload = """{"version":"1.2.0"}"""
        // 128 chars but not hex anywhere
        val malformed = "zz".repeat(64)

        assertFalse(verifier.verify(payload, malformed, key.publicKeyRawHex))
    }

    @Test
    fun malformedPinnedKeyFailsClosed() {
        val key = newKey()
        val payload = """{"version":"1.2.0"}"""
        val signatureHex = key.sign(payload)

        // Wrong-length key (32 hex chars instead of 64)
        assertFalse(verifier.verify(payload, signatureHex, key.publicKeyRawHex.take(32)))
        // Key bytes that are valid hex but decode to a nonsense point: verification
        // itself must return false (or throw internally and be caught), never crash.
        val nonsenseKey = ByteArray(32) { 0xFF.toByte() }.toHex()
        assertFalse(verifier.verify(payload, signatureHex, nonsenseKey))
    }

    @Test
    fun emptyInputsFailClosed() {
        val key = newKey()
        val payload = ""
        val signatureHex = key.sign(payload)

        // Empty payload verifies with its own signature (that is a legal signed
        // manifest body for the raw verifier)…
        assertTrue(verifier.verify(payload, signatureHex, key.publicKeyRawHex))

        // …but the pinned wrapper treats blank signature or key as invalid
        // before any crypto runs:
        val pinned = PinnedManifestSignatureVerifier(verifier)
        assertFalse(pinned.verify(payload, "", key.publicKeyRawHex))
        assertFalse(pinned.verify(payload, signatureHex, ""))
    }
}
