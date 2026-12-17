package com.streamify.sync.blend

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.zlib.MAX_WBITS
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream

actual object GzipCodec {
    private const val GZIP_WINDOW_BITS = MAX_WBITS + 16
    private const val CHUNK_SIZE = 8192

    @OptIn(ExperimentalForeignApi::class)
    actual fun compress(raw: ByteArray): ByteArray {
        if (raw.isEmpty()) return raw
        return memScoped {
            val stream = alloc<z_stream>()
            memset(stream.ptr, 0, sizeOf<z_stream>().convert())
            val initRc =
                deflateInit2(
                    stream.ptr,
                    Z_DEFAULT_COMPRESSION,
                    Z_DEFLATED,
                    GZIP_WINDOW_BITS,
                    8,
                    Z_DEFAULT_STRATEGY,
                )
            if (initRc != Z_OK) return@memScoped raw

            try {
                val outChunks = mutableListOf<ByteArray>()
                val outBuf = ByteArray(CHUNK_SIZE)
                raw.usePinned { inPinned ->
                    stream.next_in = inPinned.addressOf(0).reinterpret()
                    stream.avail_in = raw.size.toUInt()
                    do {
                        outBuf.usePinned { outPinned ->
                            stream.next_out = outPinned.addressOf(0).reinterpret()
                            stream.avail_out = outBuf.size.toUInt()
                            val rc = deflate(stream.ptr, Z_FINISH)
                            val produced = outBuf.size - stream.avail_out.toInt()
                            if (produced > 0) {
                                outChunks += outBuf.copyOf(produced)
                            }
                            if (rc == Z_STREAM_END) return@usePinned
                        }
                    } while (stream.avail_out == 0u)
                }
                concatChunks(outChunks)
            } finally {
                deflateEnd(stream.ptr)
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    actual fun decompress(compressed: ByteArray): ByteArray {
        if (compressed.size < 2 || compressed[0] != 0x1f.toByte() || compressed[1] != 0x8b.toByte()) {
            return compressed
        }
        return memScoped {
            val stream = alloc<z_stream>()
            memset(stream.ptr, 0, sizeOf<z_stream>().convert())
            val initRc = inflateInit2(stream.ptr, GZIP_WINDOW_BITS)
            if (initRc != Z_OK) throw IllegalStateException("zlib inflateInit2 failed: rc=$initRc")

            try {
                val outChunks = mutableListOf<ByteArray>()
                val outBuf = ByteArray(CHUNK_SIZE)
                compressed.usePinned { inPinned ->
                    stream.next_in = inPinned.addressOf(0).reinterpret()
                    stream.avail_in = compressed.size.toUInt()
                    while (true) {
                        var rc = Z_OK
                        outBuf.usePinned { outPinned ->
                            stream.next_out = outPinned.addressOf(0).reinterpret()
                            stream.avail_out = outBuf.size.toUInt()
                            rc = inflate(stream.ptr, Z_NO_FLUSH)
                            val produced = outBuf.size - stream.avail_out.toInt()
                            if (produced > 0) {
                                outChunks += outBuf.copyOf(produced)
                            }
                        }
                        if (rc == Z_STREAM_END) break
                        if (rc != Z_OK) throw IllegalStateException("zlib inflate failed: rc=$rc")
                    }
                }
                concatChunks(outChunks)
            } finally {
                inflateEnd(stream.ptr)
            }
        }
    }

    private fun concatChunks(chunks: List<ByteArray>): ByteArray {
        val total = chunks.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(result, offset)
            offset += chunk.size
        }
        return result
    }
}