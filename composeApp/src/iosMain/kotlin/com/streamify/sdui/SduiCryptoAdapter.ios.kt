package com.streamify.sdui

import kotlin.concurrent.Volatile

/**
 * Swift CryptoKit bridge for Ed25519 verification on iOS.
 * Register [verifyEd25519] at iOS app startup using `CryptoKit.Curve25519.Signing.PublicKey`.
 * Fails closed (`false`) if unregistered.
 */
object IosSduiCryptoBridge {
    @Volatile
    var verifyEd25519: ((publicKeyRaw: ByteArray, message: ByteArray, signatureRaw: ByteArray) -> Boolean)? = null
}

actual class PlatformSduiEd25519Verifier actual constructor() {
    actual fun verifyRaw(
        publicKeyRaw: ByteArray,
        message: ByteArray,
        signatureRaw: ByteArray,
    ): Boolean {
        if (publicKeyRaw.size != 32 || signatureRaw.size != 64) return false
        return runCatching {
            IosSduiCryptoBridge.verifyEd25519?.invoke(publicKeyRaw, message, signatureRaw) == true
        }.getOrDefault(false)
    }
}
