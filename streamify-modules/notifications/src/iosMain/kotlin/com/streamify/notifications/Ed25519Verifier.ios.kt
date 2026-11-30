package com.streamify.notifications

import kotlin.concurrent.Volatile

/**
 * Swift CryptoKit bridge for Ed25519 verification on iOS.
 * Register `IosNotificationCryptoBridge.verifyEd25519` at iOS app startup using `CryptoKit.Curve25519.Signing.PublicKey`.
 * Fails closed (`false`) if unregistered.
 */
object IosNotificationCryptoBridge {
    @Volatile
    var verifyEd25519: ((payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String) -> Boolean)? = null
}

actual class PlatformEd25519Verifier actual constructor() : SignatureVerifier {
    override fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean {
        if (signatureHex.length != 128 || publicKeyHex.length != 64) return false
        return runCatching {
            IosNotificationCryptoBridge.verifyEd25519?.invoke(payloadBytes, signatureHex, publicKeyHex) == true
        }.getOrDefault(false)
    }
}
