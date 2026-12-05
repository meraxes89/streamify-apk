package com.streamify.sdui

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

actual class PlatformSduiEd25519Verifier actual constructor() {
    actual fun verifyRaw(
        publicKeyRaw: ByteArray,
        message: ByteArray,
        signatureRaw: ByteArray,
    ): Boolean {
        if (publicKeyRaw.size != 32 || signatureRaw.size != 64) return false
        return runCatching {
            val x509Header = byteArrayOf(
                0x30, 0x2a, 0x30, 0x05,
                0x06, 0x03, 0x2b, 0x65,
                0x70, 0x03, 0x21, 0x00,
            )
            val keySpec = X509EncodedKeySpec(x509Header + publicKeyRaw)
            val kf = runCatching { KeyFactory.getInstance("Ed25519") }
                .getOrElse { KeyFactory.getInstance("EdDSA") }
            val pubKey = kf.generatePublic(keySpec)
            val sig = runCatching { Signature.getInstance("Ed25519") }
                .getOrElse { Signature.getInstance("EdDSA") }
            sig.initVerify(pubKey)
            sig.update(message)
            sig.verify(signatureRaw)
        }.getOrDefault(false)
    }
}
