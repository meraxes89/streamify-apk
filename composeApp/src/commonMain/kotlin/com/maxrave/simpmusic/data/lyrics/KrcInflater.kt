package com.maxrave.simpmusic.data.lyrics

/**
 * Raw zlib inflate for KuGou KRC payloads, bounded by an output ceiling so a
 * malicious or corrupt file cannot inflate into an OOM. Platforms without a
 * synchronous inflate (wasmJs: browser `DecompressionStream` is async-only)
 * return null, and KuGou stays on its line-synced LRC.
 */
expect object KrcInflater {
    /** [input] inflated to at most [maxBytes], or null on any error or overflow. */
    fun inflate(
        input: ByteArray,
        maxBytes: Int,
    ): ByteArray?
}