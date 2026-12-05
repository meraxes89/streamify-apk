package com.streamify.sdui

/**
 * Fail-closed placeholder until WebCrypto Ed25519 verification is wired for WASM.
 * WasmJS gracefully falls back to the native HomeScreen until a verified bundle is available.
 */
actual class PlatformSduiEd25519Verifier actual constructor() {
    actual fun verifyRaw(
        publicKeyRaw: ByteArray,
        message: ByteArray,
        signatureRaw: ByteArray,
    ): Boolean = false
}
