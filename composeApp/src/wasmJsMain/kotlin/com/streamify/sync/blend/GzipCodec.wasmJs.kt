package com.streamify.sync.blend

/**
 * Browser `CompressionStream("gzip")` is async-only; on wasmJs we pass canonical UTF-8 JSON
 * through synchronously (B3 `BlendAssemblyCoordinator` and B4 `storage_sync.py` both accept
 * uncompressed JSON alongside `.json.gz`).
 */
actual object GzipCodec {
    actual fun compress(raw: ByteArray): ByteArray = raw

    actual fun decompress(compressed: ByteArray): ByteArray = compressed
}