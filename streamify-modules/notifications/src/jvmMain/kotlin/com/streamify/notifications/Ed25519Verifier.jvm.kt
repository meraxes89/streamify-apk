package com.streamify.notifications

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

actual class PlatformEd25519Verifier actual constructor() : SignatureVerifier {
    override fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean {
        if (signatureHex.length != 128 || publicKeyHex.length != 64) return false
        return runCatching {
            val sigBytes = hexToBytes(signatureHex)
            val rawKeyBytes = hexToBytes(publicKeyHex)
            val x509Header = byteArrayOf(
                0x30, 0x2a, 0x30, 0x05,
                0x06, 0x03, 0x2b, 0x65,
                0x70, 0x03, 0x21, 0x00,
            )
            val keySpec = X509EncodedKeySpec(x509Header + rawKeyBytes)
            val kf = runCatching { KeyFactory.getInstance("Ed25519") }
                .getOrElse { KeyFactory.getInstance("EdDSA") }
            val pubKey = kf.generatePublic(keySpec)
            val sig = runCatching { Signature.getInstance("Ed25519") }
                .getOrElse { Signature.getInstance("EdDSA") }
            sig.initVerify(pubKey)
            sig.update(payloadBytes)
            sig.verify(sigBytes)
        }.getOrDefault(false)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
}
