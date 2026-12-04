/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verification (zero platform/JCA dependencies).
 *
 * Ensures identical cryptographic behavior across Android (API 26–35+), JVM, iOS, and WasmJS
 * without depending on Android Conscrypt's API 33+ Ed25519 provider or Swift init order.
 */
package com.streamify.sdui.core.crypto

object PureKotlinEd25519 {

    private const val PUBKEY_BYTES = 32
    private const val SIGNATURE_BYTES = 64

    // Curve constant d = -121665 / 121666 mod (2^255 - 19) in 16-bit limbs
    private val D = longArrayOf(
        0x78a3, 0x1359, 0x4dca, 0x75eb, 0xd8ab, 0x4141, 0x0a4d, 0x0070,
        0xe898, 0x7779, 0x4079, 0x8cc7, 0xfe73, 0x2b6f, 0x6cee, 0x5203,
    )

    // 2 * d mod p
    private val D2 = longArrayOf(
        0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0,
        0xd130, 0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406,
    )

    // Base point X coordinate in 16-bit limbs
    private val BX = longArrayOf(
        0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c,
        0xdc5c, 0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169,
    )

    // Base point Y coordinate (4/5 mod p) in 16-bit limbs
    private val BY = longArrayOf(
        0x6658, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666,
        0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666,
    )

    // sqrt(-1) mod p
    private val I = longArrayOf(
        0xa0b0, 0x4a0e, 0x1b27, 0xc4ee, 0xe478, 0xad2f, 0x1806, 0x2f43,
        0xd7a7, 0x3dfb, 0x0099, 0x2b4d, 0xdf0b, 0x4fc1, 0x2480, 0x2b83,
    )

    private val GF1 = LongArray(16).also { it[0] = 1L }

    // Group order L in little-endian bytes
    private val L = intArrayOf(
        0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58,
        0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10,
    )

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBKEY_BYTES || signature.size != SIGNATURE_BYTES) return false

        // Reject non-canonical S >= L (RFC 8032 Section 5.1.7)
        if (!isCanonicalScalar(signature, 32)) return false

        val a = Array(4) { LongArray(16) }
        if (!unpackNeg(a, publicKey)) return false

        val hInput = ByteArray(64 + message.size)
        signature.copyInto(hInput, destinationOffset = 0, startIndex = 0, endIndex = 32)
        publicKey.copyInto(hInput, destinationOffset = 32, startIndex = 0, endIndex = 32)
        message.copyInto(hInput, destinationOffset = 64)
        val hDigest = sha512(hInput)
        val h = reduceModL(hDigest)

        val p = Array(4) { LongArray(16) }
        val q = Array(4) { LongArray(16) }
        scalarMult(p, a, h)
        scalarMultBase(q, signature, 32)
        addPoints(p, q)

        val t = ByteArray(32)
        packPoint(t, p)

        var diff = 0
        for (i in 0 until 32) {
            diff = diff or ((t[i].toInt() and 0xFF) xor (signature[i].toInt() and 0xFF))
        }
        return diff == 0
    }

    private fun isCanonicalScalar(buf: ByteArray, offset: Int): Boolean {
        for (i in 31 downTo 0) {
            val sByte = buf[offset + i].toInt() and 0xFF
            val lByte = L[i]
            if (sByte < lByte) return true
            if (sByte > lByte) return false
        }
        return false // S == L is non-canonical
    }

    // ------------------------------------------------------------------ GF(2^255 - 19)

    private fun set(o: LongArray, a: LongArray) {
        for (i in 0 until 16) o[i] = a[i]
    }

    private fun add(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] + b[i]
    }

    private fun sub(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] - b[i]
    }

    private fun carry(o: LongArray) {
        for (i in 0 until 16) {
            val c = o[i] shr 16
            o[i] -= c shl 16
            if (i < 15) {
                o[i + 1] += c
            } else {
                o[0] += 38L * c
            }
        }
    }

    private fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) {
            for (j in 0 until 16) {
                t[i + j] += a[i] * b[j]
            }
        }
        for (i in 0 until 15) {
            t[i] += 38L * t[i + 16]
        }
        for (i in 0 until 16) o[i] = t[i]
        carry(o)
        carry(o)
    }

    private fun sqr(o: LongArray, a: LongArray) = mul(o, a, a)

    private fun inv(o: LongArray, i: LongArray) {
        val c = LongArray(16)
        set(c, i)
        for (a in 253 downTo 0) {
            sqr(c, c)
            if (a != 2 && a != 4) mul(c, c, i)
        }
        set(o, c)
    }

    private fun pow2523(o: LongArray, i: LongArray) {
        val c = LongArray(16)
        set(c, i)
        for (a in 250 downTo 0) {
            sqr(c, c)
            if (a != 1) mul(c, c, i)
        }
        set(o, c)
    }

    private fun sel(p: LongArray, q: LongArray, b: Int) {
        val c = -(b.toLong())
        for (i in 0 until 16) {
            val t = c and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun pack(o: ByteArray, n: LongArray) {
        val t = n.copyOf()
        carry(t)
        carry(t)
        carry(t)
        val m = LongArray(16)
        for (j in 0 until 2) {
            m[0] = t[0] - 0xffedL
            for (i in 1 until 15) {
                m[i] = t[i] - 0xffffL - ((m[i - 1] shr 16) and 1L)
                m[i - 1] = m[i - 1] and 0xffffL
            }
            m[15] = t[15] - 0x7fffL - ((m[14] shr 16) and 1L)
            val b = ((m[15] shr 16) and 1L).toInt()
            m[14] = m[14] and 0xffffL
            sel(t, m, 1 - b)
        }
        for (i in 0 until 16) {
            o[2 * i] = (t[i] and 0xffL).toByte()
            o[2 * i + 1] = (t[i] shr 8).toByte()
        }
    }

    private fun unpack(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) {
            o[i] = (n[2 * i].toLong() and 0xffL) + ((n[2 * i + 1].toLong() and 0xffL) shl 8)
        }
        o[15] = o[15] and 0x7fffL
    }

    private fun neq(a: LongArray, b: LongArray): Int {
        val c = ByteArray(32)
        val d = ByteArray(32)
        pack(c, a)
        pack(d, b)
        var r = 0
        for (i in 0 until 32) {
            r = r or ((c[i].toInt() and 0xff) xor (d[i].toInt() and 0xff))
        }
        return if (r == 0) 0 else 1
    }

    private fun par(a: LongArray): Int {
        val d = ByteArray(32)
        pack(d, a)
        return d[0].toInt() and 1
    }

    // ------------------------------------------------------------------ Edwards curve ops

    private fun cswap(p: Array<LongArray>, q: Array<LongArray>, b: Int) {
        for (i in 0 until 4) sel(p[i], q[i], b)
    }

    private fun addPoints(p: Array<LongArray>, q: Array<LongArray>) {
        val a = LongArray(16)
        val b = LongArray(16)
        val c = LongArray(16)
        val d = LongArray(16)
        val t = LongArray(16)
        val e = LongArray(16)
        val f = LongArray(16)
        val g = LongArray(16)
        val h = LongArray(16)

        sub(a, p[1], p[0])
        sub(t, q[1], q[0])
        mul(a, a, t)
        add(b, p[0], p[1])
        add(t, q[0], q[1])
        mul(b, b, t)
        mul(c, p[3], q[3])
        mul(c, c, D2)
        mul(d, p[2], q[2])
        add(d, d, d)
        sub(e, b, a)
        sub(f, d, c)
        add(g, d, c)
        add(h, b, a)

        mul(p[0], e, f)
        mul(p[1], h, g)
        mul(p[2], g, f)
        mul(p[3], e, h)
    }

    private fun scalarMult(p: Array<LongArray>, q: Array<LongArray>, s: ByteArray, offset: Int = 0) {
        p[0].fill(0L)
        set(p[1], GF1)
        set(p[2], GF1)
        p[3].fill(0L)
        for (i in 255 downTo 0) {
            val b = ((s[offset + (i ushr 3)].toInt() ushr (i and 7)) and 1)
            cswap(p, q, b)
            addPoints(q, p)
            addPoints(p, p)
            cswap(p, q, b)
        }
    }

    private fun scalarMultBase(p: Array<LongArray>, s: ByteArray, offset: Int = 0) {
        val q = Array(4) { LongArray(16) }
        set(q[0], BX)
        set(q[1], BY)
        set(q[2], GF1)
        mul(q[3], BX, BY)
        scalarMult(p, q, s, offset)
    }

    private fun packPoint(r: ByteArray, p: Array<LongArray>) {
        val tx = LongArray(16)
        val ty = LongArray(16)
        val zi = LongArray(16)
        inv(zi, p[2])
        mul(tx, p[0], zi)
        mul(ty, p[1], zi)
        pack(r, ty)
        r[31] = (r[31].toInt() xor (par(tx) shl 7)).toByte()
    }

    private fun unpackNeg(r: Array<LongArray>, p: ByteArray): Boolean {
        val t = LongArray(16)
        val chk = LongArray(16)
        val num = LongArray(16)
        val den = LongArray(16)
        val den2 = LongArray(16)
        val den4 = LongArray(16)
        val den6 = LongArray(16)

        set(r[2], GF1)
        unpack(r[1], p)
        sqr(num, r[1])
        mul(den, num, D)
        sub(num, num, r[2])
        add(den, r[2], den)

        sqr(den2, den)
        sqr(den4, den2)
        mul(den6, den4, den2)
        mul(t, den6, num)
        mul(t, t, den)

        pow2523(t, t)
        mul(t, t, num)
        mul(t, t, den)
        mul(t, t, den)
        mul(r[0], t, den)

        sqr(chk, r[0])
        mul(chk, chk, den)
        if (neq(chk, num) != 0) mul(r[0], r[0], I)

        sqr(chk, r[0])
        mul(chk, chk, den)
        if (neq(chk, num) != 0) return false

        if (par(r[0]) == ((p[31].toInt() ushr 7) and 1)) {
            val zero = LongArray(16)
            sub(r[0], zero, r[0])
        }
        mul(r[3], r[0], r[1])
        return true
    }

    // ------------------------------------------------------------------ mod L

    private fun reduceModL(r: ByteArray): ByteArray {
        val x = LongArray(64)
        for (i in 0 until 64) x[i] = r[i].toLong() and 0xffL
        for (i in 63 downTo 32) {
            var carry = 0L
            for (j in i - 32 until i - 12) {
                x[j] += carry - 16L * x[i] * L[j - (i - 32)]
                carry = (x[j] + 128L) shr 8
                x[j] -= carry shl 8
            }
            x[i - 12] += carry
            x[i] = 0L
        }
        var carry = 0L
        for (j in 0 until 32) {
            x[j] += carry - (x[31] shr 4) * L[j]
            carry = x[j] shr 8
            x[j] = x[j] and 0xffL
        }
        for (j in 0 until 32) x[j] -= carry * L[j]
        val out = ByteArray(32)
        for (i in 0 until 32) {
            x[i + 1] += x[i] shr 8
            out[i] = (x[i] and 0xffL).toByte()
        }
        return out
    }

    // ------------------------------------------------------------------ FIPS 180-4 SHA-512

    private val SHA512_K = longArrayOf(
        0x428a2f98d728ae22L, 0x7137449123ef65cdL, -0x4a3f043013b2c4d1L, -0x164a245a7e762444L,
        0x3956c25bf348b538L, 0x59f111f1b605d019L, -0x6dc07d5b50e6b065L, -0x54e3a12a25927ee8L,
        -0x27f855675cfcfdbeL, 0x12835b0145706fbeL, 0x243185be4ee4b28cL, 0x550c7dc3d5ffb4e2L,
        0x72be5d74f27b896fL, -0x7f214e01c4e9694fL, -0x6423f958da38edcbL, -0x3e640e8b3096d96cL,
        -0x1b64963e610eb3d9L, -0x1041b879c7b0da1dL, 0x0fc19dc68b8cd5b5L, 0x240ca1cc77ac9c65L,
        0x2de92c6f592b0275L, 0x4a7484aa6ea6e483L, 0x5cb0a9dcbd41fbd4L, 0x76f988da831153b5L,
        -0x67c1aeae96f14594L, -0x57ce3992d24bcdf0L, -0x4ffcd8376704dec1L, -0x40a680384110f11cL,
        -0x391ff40cc257703eL, -0x2a586eb86cf558dbL, 0x06ca6351e003826fL, 0x142929670a0e6e70L,
        0x27b70a8546d22ffcL, 0x2e1b21385c26c926L, 0x4d2c6dfc5ac42aedL, 0x53380d139d95b3dfL,
        0x650a73548baf63deL, 0x766a0abb3c77b2a8L, -0x7e3d36d1b812511aL, -0x6d8dd37aeb7dcac5L,
        -0x5d40175eb30efc9cL, -0x57e599b443bdc26cL, -0x3db4748f2f07686fL, -0x3893ae5cf9ab41d0L,
        -0x2e6d17e62910ade8L, -0x2966f9db9f946894L, -0x0bf1ca7aa88edfd6L, 0x106aa07032bbd1b8L,
        0x19a4c116b8d2d0c8L, 0x1e376c085141ab53L, 0x2748774cdf8eeb99L, 0x34b0bcb5e19b48a8L,
        0x391c0cb3c5c95a63L, 0x4ed8aa4ae3418acbL, 0x5b9cca4f7763e373L, 0x682e6ff3d6b2b8a3L,
        0x748f82ee5defb2fcL, 0x78a5636f43172f60L, -0x7b3787eb5e0f548eL, -0x7338fdf7e59bc614L,
        -0x6f410005dc9ce1d8L, -0x5baf9314217d4217L, -0x41065c084d3986ebL, -0x398e870d1c8b997aL,
        -0x35d8c1317a4d6265L, -0x2e79473802f70907L, -0x15258229f469103cL, -0x0a82b08064331d21L,
        0x06f067aa72176fbaL, 0x0a637dc5a2c898a6L, 0x113f9804bef90daeL, 0x1b710b35131c471bL,
        0x28db77f523047d84L, 0x32caab7b40c72493L, 0x3c9ebe0a15c9bebcL, 0x431d67c49c100d4cL,
        0x4cc5d4becb3e42b6L, 0x597f299cfc657e2aL, 0x5fcb6fab3ad6faecL, 0x6c44198c4a475817L,
    )

    private fun sha512(input: ByteArray): ByteArray {
        var h0 = 0x6a09e667f3bcc908L
        var h1 = -0x4498517a7b3558c5L
        var h2 = 0x3c6ef372fe94f82bL
        var h3 = -0x5ab00ac5a0e2c90fL
        var h4 = 0x510e527fade682d1L
        var h5 = -0x64fa9773d4c193e1L
        var h6 = 0x1f83d9abfb41bd6bL
        var h7 = 0x5be0cd19137e2179L

        val padLen = ((112 - (input.size + 1) % 128) + 128) % 128
        val padded = ByteArray(input.size + 1 + padLen + 16)
        input.copyInto(padded)
        padded[input.size] = 0x80.toByte()
        val bitLen = input.size.toLong() * 8L
        for (i in 0 until 8) {
            padded[padded.size - 1 - i] = ((bitLen ushr (8 * i)) and 0xffL).toByte()
        }

        val w = LongArray(80)
        var off = 0
        while (off < padded.size) {
            for (i in 0 until 16) {
                val b = off + i * 8
                w[i] = ((padded[b].toLong() and 0xffL) shl 56) or
                    ((padded[b + 1].toLong() and 0xffL) shl 48) or
                    ((padded[b + 2].toLong() and 0xffL) shl 40) or
                    ((padded[b + 3].toLong() and 0xffL) shl 32) or
                    ((padded[b + 4].toLong() and 0xffL) shl 24) or
                    ((padded[b + 5].toLong() and 0xffL) shl 16) or
                    ((padded[b + 6].toLong() and 0xffL) shl 8) or
                    (padded[b + 7].toLong() and 0xffL)
            }
            for (i in 16 until 80) {
                val s0 = w[i - 15].rotateRight(1) xor w[i - 15].rotateRight(8) xor (w[i - 15] ushr 7)
                val s1 = w[i - 2].rotateRight(19) xor w[i - 2].rotateRight(61) xor (w[i - 2] ushr 6)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }

            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7

            for (i in 0 until 80) {
                val s1 = e.rotateRight(14) xor e.rotateRight(18) xor e.rotateRight(41)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + SHA512_K[i] + w[i]
                val s0 = a.rotateRight(28) xor a.rotateRight(34) xor a.rotateRight(39)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj

                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }

            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            off += 128
        }

        val out = ByteArray(64)
        val hs = longArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in 0 until 8) {
            val v = hs[i]
            for (j in 0 until 8) {
                out[i * 8 + j] = ((v ushr (56 - j * 8)) and 0xffL).toByte()
            }
        }
        return out
    }
}
