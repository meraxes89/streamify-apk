package com.streamify.notifications

/**
 * Fail-closed placeholder until WebCrypto Ed25519 verification is wired for WASM.
 */
actual class PlatformEd25519Verifier actual constructor() : SignatureVerifier {
    override fun verify(payloadBytes: ByteArray, signatureHex: String, publicKeyHex: String): Boolean = false
}
