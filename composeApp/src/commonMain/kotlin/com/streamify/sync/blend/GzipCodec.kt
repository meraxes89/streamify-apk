package com.streamify.sync.blend

/**
 * Cross-platform GZIP codec for Plane H `TasteCapsuleV1` Storage upload/download.
 */
expect object GzipCodec {
    fun compress(raw: ByteArray): ByteArray

    fun decompress(compressed: ByteArray): ByteArray
}