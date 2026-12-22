package com.maxrave.simpmusic.data.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

actual object KrcInflater {
    actual fun inflate(
        input: ByteArray,
        maxBytes: Int,
    ): ByteArray? =
        runCatching {
            val inflater = Inflater()
            try {
                inflater.setInput(input)
                val out = ByteArrayOutputStream(minOf(maxBytes, input.size * 4))
                val buffer = ByteArray(1024)
                while (!inflater.finished()) {
                    val count = inflater.inflate(buffer)
                    if (count == 0) {
                        // Zero progress: either the stream finished mid-call or
                        // it can never advance again (needs input, needs a
                        // dictionary, corrupt) — spinning is not an option.
                        if (inflater.finished()) break
                        return null
                    } else {
                        if (out.size() + count > maxBytes) return null
                        out.write(buffer, 0, count)
                    }
                }
                out.toByteArray()
            } finally {
                inflater.end()
            }
        }.getOrNull()
}