/**
 * JVM Ed25519 machinery for the studio and CI: key generation, envelope signing and a
 * [SduiCryptoPort] implementation that real JVM verification (and sdui-core's
 * [com.streamify.sdui.core.bundle.SduiEnvelopeVerifier]) can run against.
 *
 * java.security is allowed here — this is the JVM-only tool module; it never leaks into
 * sdui-core/sdui-contract, which stay pure common code behind ports.
 */
package com.streamify.sdui.studio.sign

import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.ports.SduiCryptoPort
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

// =================================================================================================
// hex codec
// =================================================================================================

/**
 * Minimal lowercase-hex codec (JVM tool only): [encode] for byte arrays, [decode] for strings,
 * throwing [IllegalArgumentException] on malformed input.
 */
internal object HexCodec {

    private val DIGITS: CharArray = "0123456789abcdef".toCharArray()

    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xFF
            out[index * 2] = DIGITS[value ushr 4]
            out[index * 2 + 1] = DIGITS[value and 0x0F]
        }
        return String(out)
    }

    fun decode(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex string must have an even length, got ${hex.length}" }
        val out = ByteArray(hex.length / 2)
        for (index in out.indices) {
            val hi = hexDigit(hex[index * 2])
            val lo = hexDigit(hex[index * 2 + 1])
            out[index] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("invalid hex character '$c'")
    }
}

// =================================================================================================
// digests
// =================================================================================================

/**
 * Lowercase-hex SHA-256 via [java.security.MessageDigest]; the exact digest format of
 * [SignedEnvelope.payloadSha256].
 */
internal fun sha256Hex(data: ByteArray): String =
    HexCodec.encode(MessageDigest.getInstance("SHA-256").digest(data))

// =================================================================================================
// key material
// =================================================================================================

/** A generated Ed25519 key pair: 12-hex [keyId], 32-byte [publicHex] and 32-byte [seedHex]. */
data class SduiKeyPair(
    val keyId: String,
    val publicHex: String,
    val seedHex: String,
)

/** Ed25519 key generation and raw/DER key-form helpers on top of java.security. */
object Ed25519Keys {

    /** Frozen 16-byte PKCS8 prefix of an Ed25519 private key ("302e020100300506032b657004220420"). */
    internal val PKCS8_PREFIX: ByteArray = HexCodec.decode("302e020100300506032b657004220420")

    /** Frozen 12-byte X509 prefix of an Ed25519 public key ("302a300506032b6570032100"). */
    internal val X509_PREFIX: ByteArray = HexCodec.decode("302a300506032b6570032100")

    private val secureRandom = SecureRandom()

    /**
     * Generates a fresh key pair: raw public key = the last 32 bytes of the X509 encoding;
     * raw seed = bytes 16..48 of the PKCS8 encoding; keyId = 6 random bytes as 12 hex chars.
     */
    fun generate(): SduiKeyPair {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val publicEncoded = keyPair.public.encoded
        val publicRaw = publicEncoded.copyOfRange(publicEncoded.size - ED25519_KEY_BYTES, publicEncoded.size)
        val privateEncoded = keyPair.private.encoded
        val seed = privateEncoded.copyOfRange(PKCS8_PREFIX.size, PKCS8_PREFIX.size + ED25519_KEY_BYTES)
        return SduiKeyPair(randomKeyId(), HexCodec.encode(publicRaw), HexCodec.encode(seed))
    }

    /** 6 SecureRandom bytes as 12 lowercase hex chars; the keyId format of [generate]. */
    fun randomKeyId(): String {
        val bytes = ByteArray(6)
        secureRandom.nextBytes(bytes)
        return HexCodec.encode(bytes)
    }

    /**
     * Wraps a raw 32-byte Ed25519 seed into its PKCS8 DER form:
     * the fixed prefix "302e020100300506032b657004220420" + seed (48 bytes total).
     */
    fun seedToPkcs8(seed: ByteArray): ByteArray {
        require(seed.size == ED25519_KEY_BYTES) {
            "Ed25519 seed must be $ED25519_KEY_BYTES bytes, got ${seed.size}"
        }
        return PKCS8_PREFIX + seed
    }

    /**
     * Normalizes an Ed25519 public key given as either 32 raw bytes or 44 X509-encoded bytes
     * (verified against the frozen prefix); anything else throws [IllegalArgumentException].
     */
    fun publicFromX509OrRaw(key: ByteArray): ByteArray {
        if (key.size == ED25519_KEY_BYTES) return key.copyOf()
        if (key.size == X509_PREFIX.size + ED25519_KEY_BYTES &&
            key.copyOfRange(0, X509_PREFIX.size).contentEquals(X509_PREFIX)
        ) {
            return key.copyOfRange(X509_PREFIX.size, key.size)
        }
        throw IllegalArgumentException(
            "Ed25519 public key must be $ED25519_KEY_BYTES raw or ${X509_PREFIX.size + ED25519_KEY_BYTES} " +
                "X509-encoded bytes, got ${key.size}",
        )
    }

    /** Decodes a hex Ed25519 public key and normalizes it to raw bytes. */
    fun publicFromHex(hexKey: String): ByteArray = publicFromX509OrRaw(HexCodec.decode(hexKey))

    private const val ED25519_KEY_BYTES: Int = 32
}

// =================================================================================================
// nonce
// =================================================================================================

private val NONCE_RANDOM = SecureRandom()

/** 16 random bytes as 32 lowercase hex chars — the studio's default envelope nonce. */
fun randomNonce(): String {
    val bytes = ByteArray(16)
    NONCE_RANDOM.nextBytes(bytes)
    return HexCodec.encode(bytes)
}

// =================================================================================================
// signer
// =================================================================================================

/**
 * Signs payloads into [SignedEnvelope]s with real JVM Ed25519 (java.security.Signature).
 *
 * The signed framing is exactly [SignedEnvelope.signingMessage] over the frozen field set
 * (schemaVersion 1, algorithm "ed25519", the caller's clock, nonce, digest and expiry), the
 * payload digest is SHA-256 of the payload's UTF-8 bytes, and the wire signature is the raw
 * 64-byte Ed25519 signature in standard Base64 — so the core verifier accepts studio envelopes
 * verbatim.
 */
class EnvelopeSigner(
    private val keyId: String,
    seed: ByteArray,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val seed: ByteArray = seed.copyOf()

    init {
        require(keyId.isNotBlank()) { "keyId must not be blank" }
        require('|' !in keyId && '\n' !in keyId && '\r' !in keyId) {
            "keyId must not contain '|', '\\n', or '\\r'"
        }
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes, got ${seed.size}" }
    }

    /**
     * Signs [payload] verbatim. [expiresAtMs] null leaves the envelope on the verifier's
     * default TTL window.
     */
    fun sign(
        payload: String,
        nonce: String = randomNonce(),
        expiresAtMs: Long? = null,
        screenId: String = "",
        revision: Int = 0,
    ): SignedEnvelope {
        require(nonce.isNotBlank()) { "nonce must not be blank" }
        val timestampMs = clockMs()
        val payloadSha256 = sha256Hex(payload.encodeToByteArray())
        val signingMessage = SignedEnvelope.signingMessage(
            schemaVersion = SCHEMA_VERSION,
            keyId = keyId,
            algorithm = ALGORITHM,
            timestampMs = timestampMs,
            expiresAtMs = expiresAtMs,
            nonce = nonce,
            payloadSha256 = payloadSha256,
            screenId = screenId,
            revision = revision,
        )
        val signature = Signature.getInstance(ALGORITHM).apply {
            initSign(privateKey())
            update(signingMessage.encodeToByteArray())
        }.sign()
        return SignedEnvelope(
            schemaVersion = SCHEMA_VERSION,
            keyId = keyId,
            algorithm = ALGORITHM,
            timestampMs = timestampMs,
            expiresAtMs = expiresAtMs,
            nonce = nonce,
            payloadSha256 = payloadSha256,
            payload = payload,
            signature = SignedEnvelope.encodeSignature(signature),
            screenId = screenId,
            revision = revision,
        )
    }

    private fun privateKey() =
        KeyFactory.getInstance(ALGORITHM).generatePrivate(PKCS8EncodedKeySpec(Ed25519Keys.seedToPkcs8(seed)))

    private companion object {
        const val SCHEMA_VERSION: Int = 1
        const val ALGORITHM: String = "ed25519"
    }
}

// =================================================================================================
// crypto port
// =================================================================================================

/**
 * JVM [SduiCryptoPort] over java.security: Ed25519 verification with the raw public key
 * wrapped in the frozen X509 prefix, and real SHA-256 digests. Used by the studio's own
 * end-to-end tests and available to CI self-checks; the [trustedKeys] map travels with the
 * port so one wiring constructs both the port and the core verifier's key set.
 */
class JvmEd25519CryptoPort(private val trustedKeys: Map<String, ByteArray> = emptyMap()) : SduiCryptoPort {

    override fun ed25519Verify(publicKeyRaw: ByteArray, message: ByteArray, signatureRaw: ByteArray): Boolean {
        if (publicKeyRaw.size != 32) return false
        return try {
            val publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(Ed25519Keys.X509_PREFIX + publicKeyRaw))
            Signature.getInstance("Ed25519").apply {
                initVerify(publicKey)
                update(message)
            }.verify(signatureRaw)
        } catch (e: GeneralSecurityException) {
            false
        }
    }

    override fun sha256Hex(data: ByteArray): String =
        HexCodec.encode(MessageDigest.getInstance("SHA-256").digest(data))

    /** The trusted raw public key wired for [keyId], if this port was constructed with one. */
    fun trustedKey(keyId: String): ByteArray? = trustedKeys[keyId]
}
