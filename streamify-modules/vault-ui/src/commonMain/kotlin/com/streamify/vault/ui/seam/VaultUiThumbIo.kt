package com.streamify.vault.ui.seam

/**
 * Reads a decrypted local thumbnail file produced by the engine. JVM/Android
 * backed by `java.io.File`; iOS/wasm have no vault local store yet (null).
 * Engine thumbnails are small WebPs; anything over the cap is treated as
 * corrupt/missing instead of risking an OOM mid-scroll.
 */
internal const val MAX_VAULT_THUMB_BYTES: Long = 2L * 1024L * 1024L

expect fun readVaultUiThumbBytes(path: String): ByteArray?