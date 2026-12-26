package com.kairodyne.mesh.core

/**
 * X25519 (RFC 7748) for phones whose system has none (Android 10-12). Where the platform offers it, the platform's is
 * used; both give the same bytes. The field arithmetic follows TweetNaCl: sixteen 16-bit limbs, no branch and no
 * array index that depends on the secret.
 */
internal object X25519 {
    private val A24 = LongArray(16).also { it[0] = 0xDB41; it[1] = 1 } // 121665

    private fun tasi(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            o[if (i < 15) i + 1 else 0] += c - 1 + (if (i == 15) 37 * (c - 1) else 0)
            o[i] -= c shl 16
        }
    }

    private fun degistir(p: LongArray, q: LongArray, b: Int) {
        val m = (b - 1).toLong().inv()
        for (i in 0 until 16) { val t = m and (p[i] xor q[i]); p[i] = p[i] xor t; q[i] = q[i] xor t }
    }

    private fun ac(n: ByteArray) = LongArray(16) { (n[2 * it].toLong() and 255) + ((n[2 * it + 1].toLong() and 255) shl 8) }.also { it[15] = it[15] and 0x7fff }

    private fun paketle(n: LongArray): ByteArray {
        val t = n.copyOf()
        val m = LongArray(16)
        repeat(3) { tasi(t) }
        repeat(2) {
            m[0] = t[0] - 0xffed
            for (i in 1 until 15) { m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1); m[i - 1] = m[i - 1] and 0xffff }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1)
            val b = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xffff
            degistir(t, m, 1 - b)
        }
        return ByteArray(32) { (t[it / 2] shr (8 * (it % 2))).toByte() }
    }

    private fun topla(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] + b[i] }
    private fun cikar(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] - b[i] }
    private fun carp(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) for (j in 0 until 16) t[i + j] += a[i] * b[j]
        for (i in 0 until 15) t[i] += 38 * t[i + 16]
        t.copyInto(o, 0, 0, 16)
        tasi(o); tasi(o)
    }

    private fun tersi(i: LongArray): LongArray { // i^(p-2)
        val c = i.copyOf()
        for (a in 253 downTo 0) { carp(c, c, c); if (a != 2 && a != 4) carp(c, c, i) }
        return c
    }

    /** scalar * point; both 32 bytes. Throws when the result is all zero (a point of small order), as the platform does. */
    fun carpim(gizli: ByteArray, nokta: ByteArray): ByteArray {
        require(gizli.size == 32 && nokta.size == 32) { "bad key length" }
        val z = gizli.copyOf()
        z[31] = ((gizli[31].toInt() and 127) or 64).toByte()
        z[0] = (z[0].toInt() and 248).toByte()
        val x = ac(nokta)
        val a = LongArray(16); val b = x.copyOf(); val c = LongArray(16); val d = LongArray(16); val e = LongArray(16); val f = LongArray(16)
        a[0] = 1; d[0] = 1
        for (i in 254 downTo 0) {
            val r = (z[i ushr 3].toInt() ushr (i and 7)) and 1
            degistir(a, b, r); degistir(c, d, r)
            topla(e, a, c); cikar(a, a, c); topla(c, b, d); cikar(b, b, d)
            carp(d, e, e); carp(f, a, a); carp(a, c, a); carp(c, b, e)
            topla(e, a, c); cikar(a, a, c); carp(b, a, a); cikar(c, d, f)
            carp(a, c, A24); topla(a, a, d); carp(c, c, a); carp(a, d, f)
            carp(d, b, x); carp(b, e, e)
            degistir(a, b, r); degistir(c, d, r)
        }
        carp(a, a, tersi(c))
        val o = paketle(a)
        check(o.fold(0) { s, v -> s or v.toInt() } != 0) { "point of small order" }
        return o
    }
}
