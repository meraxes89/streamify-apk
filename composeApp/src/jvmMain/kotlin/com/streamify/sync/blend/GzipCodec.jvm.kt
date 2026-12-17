package com.streamify.sync.blend

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

actual object GzipCodec {
    actual fun compress(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(raw.size.coerceAtLeast(64))
        GZIPOutputStream(out).use { gzip ->
            gzip.write(raw)
        }
        return out.toByteArray()
    }

    actual fun decompress(compressed: ByteArray): ByteArray {
        if (compressed.size < 2 || compressed[0] != 0x1f.toByte() || compressed[1] != 0x8b.toByte()) {
            return compressed
        }
        return GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
            gzip.readBytes()
        }
    }
}