package com.streamify.vault.ui.seam

/**
 * Reads a decrypted local thumbnail file produced by the engine. JVM/Android
 * backed by `java.io.File`; iOS/wasm have no vault local store yet (null).
 */
expect fun readVaultUiThumbBytes(path: String): ByteArray?