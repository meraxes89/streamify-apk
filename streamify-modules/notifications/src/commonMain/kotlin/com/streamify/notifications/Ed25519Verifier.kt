package com.streamify.notifications

/**
 * Cryptographic signature verification abstraction for TUF-Lite notification envelopes.
 */
interface SignatureVerifier {
    fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean
}

expect class PlatformEd25519Verifier() : SignatureVerifier

/**
 * Multi-key Ed25519 key ring supporting key rotation and offline break-glass backup keys.
 */
data class KeyRing(
    val keysById: Map<String, String>,
) {
    fun resolve(keyId: String): String? = keysById[keyId]?.takeIf {
        it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
    }
}
