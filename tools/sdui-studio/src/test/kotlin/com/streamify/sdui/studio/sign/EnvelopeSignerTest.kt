/**
 * Tests for JVM Ed25519 signing: keygen shape, the frozen PKCS8/X509 key-form helpers, the
 * exact signing-message framing (checked against RFC 8032 test vector 1), and the end-to-end
 * proof that sdui-core's [com.streamify.sdui.core.bundle.SduiEnvelopeVerifier] accepts a
 * studio-signed envelope over the real JVM crypto port — plus the tampered payload, wrong key,
 * expiry and replay rejections under a controlled clock.
 */
package com.streamify.sdui.studio.sign

import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifyResult
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.studio.canonical.CanonicalJson
import com.streamify.sdui.studio.dsl.GoldenScreens
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnvelopeSignerTest {

    /** Deterministic clock; the verifier's window logic is driven by advancing [now]. */
    private class TestClock(var now: Long = 1_000_000L) : SduiClockPort {
        override fun nowMs(): Long = now
    }

    /**
     * Runs one suspend block to completion on the current thread. The verifier's mutex is
     * uncontended in these tests, so verification completes synchronously; the latch covers
     * the theoretical resumption case. Uses only kotlin-stdlib coroutine primitives.
     */
    private fun <T> runSuspend(block: suspend () -> T): T {
        val latch = CountDownLatch(1)
        var outcome: Result<T>? = null
        block.startCoroutine(
            Continuation(EmptyCoroutineContext) { result ->
                outcome = result
                latch.countDown()
            },
        )
        latch.await()
        return requireNotNull(outcome).getOrThrow()
    }

    /** Independent SHA-256 (java.security directly) so digest assertions are not self-referential. */
    private fun jvmSha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    /**
     * Test-local lowercase-hex decoder (the studio's HexCodec is module-internal by design, so
     * these tests decode key material independently instead of depending on it).
     */
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i ->
        ((Character.digit(s[i * 2], 16) shl 4) or Character.digit(s[i * 2 + 1], 16)).toByte()
    }

    private fun trustedFor(keyPair: SduiKeyPair): Map<String, ByteArray> =
        mapOf(keyPair.keyId to hex(keyPair.publicHex))

    private fun verifierFor(keyPair: SduiKeyPair, clock: TestClock): SduiEnvelopeVerifier =
        SduiEnvelopeVerifier(JvmEd25519CryptoPort(trustedFor(keyPair)), clock, trustedFor(keyPair))

    // --------------------------------------------------------------------- keygen

    @Test
    fun `keygen produces 32-byte keys and a 12-hex keyId`() {
        val keyPair = Ed25519Keys.generate()
        assertEquals(64, keyPair.publicHex.length, "raw public key is 32 bytes -> 64 hex chars")
        assertEquals(64, keyPair.seedHex.length, "seed is 32 bytes -> 64 hex chars")
        assertTrue(keyPair.keyId.matches(Regex("^[0-9a-f]{12}$")), "keyId is 6 SecureRandom bytes: ${keyPair.keyId}")
        assertTrue(keyPair.publicHex.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(keyPair.seedHex.matches(Regex("^[0-9a-f]{64}$")))
    }

    @Test
    fun `keygen keys are unique per call`() {
        val first = Ed25519Keys.generate()
        val second = Ed25519Keys.generate()
        assertFalse(first.seedHex == second.seedHex)
        assertFalse(first.publicHex == second.publicHex)
        assertFalse(first.keyId == second.keyId)
    }

    // --------------------------------------------------------------------- key forms

    @Test
    fun `seedToPkcs8 wraps the seed under the frozen PKCS8 prefix`() {
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val pkcs8 = Ed25519Keys.seedToPkcs8(seed)
        assertEquals(48, pkcs8.size)
        assertTrue(pkcs8.copyOfRange(0, 16).contentEquals(hex("302e020100300506032b657004220420")))
        assertTrue(pkcs8.copyOfRange(16, 48).contentEquals(seed))
        assertFailsWith<IllegalArgumentException> { Ed25519Keys.seedToPkcs8(ByteArray(31)) }
    }

    @Test
    fun `publicFromX509OrRaw accepts raw and X509 forms and rejects others`() {
        val raw = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        assertTrue(Ed25519Keys.publicFromX509OrRaw(raw).contentEquals(raw))
        val x509 = hex("302a300506032b6570032100") + raw
        assertTrue(Ed25519Keys.publicFromX509OrRaw(x509).contentEquals(raw))
        // ByteArray equality is referential — compare content like the assertions above
        assertTrue(Ed25519Keys.publicFromHex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a").contentEquals(raw))
        assertFailsWith<IllegalArgumentException> { Ed25519Keys.publicFromX509OrRaw(ByteArray(31)) }
        assertFailsWith<IllegalArgumentException> { Ed25519Keys.publicFromX509OrRaw(ByteArray(44)) }
    }

    // --------------------------------------------------------------------- signing

    @Test
    fun `sign produces a true digest and a 64-byte raw signature`() {
        val clock = TestClock(42L)
        val seed = ByteArray(32) { it.toByte() }
        val signer = EnvelopeSigner("k", seed) { clock.now }
        val envelope = signer.sign("payload-text", nonce = "nonce-1")
        assertEquals(42L, envelope.timestampMs)
        assertEquals("k", envelope.keyId)
        assertEquals("ed25519", envelope.algorithm)
        assertEquals(1, envelope.schemaVersion)
        assertEquals("nonce-1", envelope.nonce)
        assertEquals(null, envelope.expiresAtMs)
        assertEquals(jvmSha256("payload-text".encodeToByteArray()), envelope.payloadSha256)
        assertEquals(64, SignedEnvelope.decodeSignature(envelope.signature).size)
        // round-trips through the canonical envelope codec
        assertEquals(envelope, com.streamify.sdui.contract.SduiContractJson.decodeEnvelope(CanonicalJson.encodeEnvelope(envelope)))
    }

    @Test
    fun `the signing message is the exact frozen framing`() {
        val clock = TestClock(1_726_000_000_000L)
        val signer = EnvelopeSigner("key_1", ByteArray(32) { it.toByte() }) { clock.now }
        val payload = """{"schemaVersion":1,"screenId":"home"}"""
        val envelope = signer.sign(payload, nonce = "0011223344556677", expiresAtMs = 1_726_086_400_000L)
        val expectedSha = jvmSha256(payload.encodeToByteArray())
        assertEquals(
            "sdui-envelope-v1|1|key_1|ed25519|1726000000000|1726086400000|0011223344556677|$expectedSha",
            envelope.signingMessage(),
        )
        // a null expiry encodes as an empty segment (the frozen wire contract)
        val noExpiry = signer.sign(payload, nonce = "n")
        assertTrue(noExpiry.signingMessage().contains("|ed25519|1726000000000||n|"))
        assertEquals(envelope, envelope) // sanity: data class equality unaffected by framing
    }

    @Test
    fun `RFC 8032 test vector 1 signs and verifies against the known public key`() {
        // RFC 8032 test vector 1: this seed's public key is the known constant below. If
        // seedToPkcs8 or the port's X509 wrap were wrong, this verification would fail.
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val knownPublic = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val signer = EnvelopeSigner("rfc8032", seed) { 0L }
        val envelope = signer.sign("RFC 8032 message", nonce = "rfc")
        val port = JvmEd25519CryptoPort()
        val message = envelope.signingMessage().encodeToByteArray()
        val rawSignature = SignedEnvelope.decodeSignature(envelope.signature)
        assertTrue(port.ed25519Verify(knownPublic, message, rawSignature))
        assertFalse(port.ed25519Verify(knownPublic, (envelope.signingMessage() + "!").encodeToByteArray(), rawSignature))
    }

    // --------------------------------------------------------------------- end to end

    @Test
    fun `the core envelope verifier accepts a studio-signed envelope end to end`() {
        val keyPair = Ed25519Keys.generate()
        val clock = TestClock(1_000_000L)
        val signer = EnvelopeSigner(keyPair.keyId, hex(keyPair.seedHex)) { clock.now }
        val payload = CanonicalJson.encode(GoldenScreens.homeScreen())
        val envelope = signer.sign(payload, nonce = "e2e-nonce")
        val verifier = verifierFor(keyPair, clock)
        assertEquals(SduiEnvelopeVerifyResult.Valid, runSuspend { verifier.verify(envelope) })
    }

    @Test
    fun `a tampered payload is rejected`() {
        val keyPair = Ed25519Keys.generate()
        val clock = TestClock()
        val signer = EnvelopeSigner(keyPair.keyId, hex(keyPair.seedHex)) { clock.now }
        val envelope = signer.sign(CanonicalJson.encode(GoldenScreens.homeScreen()), nonce = "n-tamper")
        val tampered = envelope.copy(payload = envelope.payload + " ")
        val result = runSuspend { verifierFor(keyPair, clock).verify(tampered) } as SduiEnvelopeVerifyResult.Invalid
        // the digest is checked before the signature, so a tampered payload is a SHA mismatch
        assertEquals(SduiEnvelopeVerifyResult.Reason.SHA_MISMATCH, result.reason)
    }

    @Test
    fun `a signature by the wrong key is rejected`() {
        val signerKey = Ed25519Keys.generate()
        val otherKey = Ed25519Keys.generate()
        val clock = TestClock()
        val signer = EnvelopeSigner(signerKey.keyId, hex(signerKey.seedHex)) { clock.now }
        val envelope = signer.sign("p", nonce = "n-wrong")
        // trusted set carries the right keyId but the WRONG key material
        val clock2 = TestClock()
        val verifier = SduiEnvelopeVerifier(
            JvmEd25519CryptoPort(mapOf(signerKey.keyId to hex(otherKey.publicHex))),
            clock2,
            mapOf(signerKey.keyId to hex(otherKey.publicHex)),
        )
        val result = runSuspend { verifier.verify(envelope) } as SduiEnvelopeVerifyResult.Invalid
        assertEquals(SduiEnvelopeVerifyResult.Reason.BAD_SIGNATURE, result.reason)
    }

    @Test
    fun `an expired envelope is rejected under a controlled clock`() {
        val keyPair = Ed25519Keys.generate()
        val clock = TestClock(1_000_000L)
        val signer = EnvelopeSigner(keyPair.keyId, hex(keyPair.seedHex)) { clock.now }
        val envelope = signer.sign("p", nonce = "n-exp", expiresAtMs = 1_000_060_000L)
        val verifier = verifierFor(keyPair, clock)
        assertEquals(SduiEnvelopeVerifyResult.Valid, runSuspend { verifier.verify(envelope) })
        // past (expiresAt + default 10-minute skew) + 1: EXPIRED
        clock.now = 1_000_060_000L + 10L * 60L * 1000L + 1L
        val result = runSuspend { verifier.verify(envelope) } as SduiEnvelopeVerifyResult.Invalid
        assertEquals(SduiEnvelopeVerifyResult.Reason.EXPIRED, result.reason)
    }

    @Test
    fun `replaying the same nonce is rejected`() {
        val keyPair = Ed25519Keys.generate()
        val clock = TestClock()
        val signer = EnvelopeSigner(keyPair.keyId, hex(keyPair.seedHex)) { clock.now }
        val envelope = signer.sign("p", nonce = "nonce-once")
        val verifier = verifierFor(keyPair, clock)
        assertEquals(SduiEnvelopeVerifyResult.Valid, runSuspend { verifier.verify(envelope, enforceNonceReplay = true) })
        val replay = runSuspend { verifier.verify(envelope, enforceNonceReplay = true) } as SduiEnvelopeVerifyResult.Invalid
        assertEquals(SduiEnvelopeVerifyResult.Reason.REPLAY, replay.reason)
        assertEquals("${keyPair.keyId}|nonce-once", replay.detail)
        // a different nonce on the same key still verifies
        val fresh = signer.sign("p", nonce = "nonce-twice")
        assertEquals(SduiEnvelopeVerifyResult.Valid, runSuspend { verifier.verify(fresh, enforceNonceReplay = true) })
    }

    @Test
    fun `signer rejects blank or pipe-containing keyId and copies seed defensively`() {
        val keyPair = Ed25519Keys.generate()
        val seed = hex(keyPair.seedHex)
        assertFailsWith<IllegalArgumentException> { EnvelopeSigner("   ", seed) }
        assertFailsWith<IllegalArgumentException> { EnvelopeSigner("bad|id", seed) }

        val signer = EnvelopeSigner(keyPair.keyId, seed)
        seed.fill(0) // mutating caller array must not corrupt signer's key
        val envelope = signer.sign("p", nonce = "n-safe")
        assertEquals(
            SduiEnvelopeVerifyResult.Valid,
            runSuspend { verifierFor(keyPair, TestClock(envelope.timestampMs)).verify(envelope) },
        )
    }
}
