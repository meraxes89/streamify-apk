package com.maxrave.simpmusic.data.lyrics

/**
 * Browser decompression is async-only (`DecompressionStream`), so KuGou keeps
 * its line-synced LRC on wasmJs instead of blocking the race on an inflate.
 */
actual object KrcInflater {
    actual fun inflate(
        input: ByteArray,
        maxBytes: Int,
    ): ByteArray? = null
}