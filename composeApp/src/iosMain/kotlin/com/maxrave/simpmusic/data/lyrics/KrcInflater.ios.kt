package com.maxrave.simpmusic.data.lyrics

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
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream

actual object KrcInflater {
    private const val CHUNK_SIZE = 8192

    @OptIn(ExperimentalForeignApi::class)
    actual fun inflate(
        input: ByteArray,
        maxBytes: Int,
    ): ByteArray? =
        if (input.isEmpty()) {
            null
        } else {
            memScoped {
                val stream = alloc<z_stream>()
                memset(stream.ptr, 0, sizeOf<z_stream>().convert())
                if (inflateInit2(stream.ptr, MAX_WBITS) != Z_OK) return@memScoped null
                try {
                    val chunks = mutableListOf<ByteArray>()
                    var total = 0
                    val outBuf = ByteArray(CHUNK_SIZE)
                    input.usePinned { inPinned ->
                        stream.next_in = inPinned.addressOf(0).reinterpret()
                        stream.avail_in = input.size.toUInt()
                        while (true) {
                            var rc = Z_OK
                            outBuf.usePinned { outPinned ->
                                stream.next_out = outPinned.addressOf(0).reinterpret()
                                stream.avail_out = outBuf.size.toUInt()
                                rc = inflate(stream.ptr, Z_NO_FLUSH)
                                val produced = outBuf.size - stream.avail_out.toInt()
                                if (produced > 0) {
                                    total += produced
                                    if (total > maxBytes) return@memScoped null
                                    chunks += outBuf.copyOf(produced)
                                }
                            }
                            if (rc == Z_STREAM_END) break
                            if (rc != Z_OK) return@memScoped null
                            if (stream.avail_in == 0u && stream.avail_out == outBuf.size.toUInt()) return@memScoped null
                        }
                    }
                    val result = ByteArray(total)
                    var offset = 0
                    for (chunk in chunks) {
                        chunk.copyInto(result, offset)
                        offset += chunk.size
                    }
                    result
                } finally {
                    inflateEnd(stream.ptr)
                }
            }
        }
}