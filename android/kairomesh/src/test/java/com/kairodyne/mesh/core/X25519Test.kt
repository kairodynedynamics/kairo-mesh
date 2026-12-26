package com.kairodyne.mesh.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/** Our own X25519, used on Android 10-12: the RFC 7748 vectors, and byte-for-byte agreement with the JDK's. */
class X25519Test {
    private fun jdk(gizli: ByteArray, nokta: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("XDH")
        return KeyAgreement.getInstance("XDH").run {
            init(kf.generatePrivate(PKCS8EncodedKeySpec("302e020100300506032b656e04220420".unhex() + gizli)))
            doPhase(kf.generatePublic(X509EncodedKeySpec("302a300506032b656e032100".unhex() + nokta)), true); generateSecret()
        }
    }

    @Test fun rfc7748Vectors() {
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", X25519.carpim(
            "a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4".unhex(), "e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c".unhex()).hex())
        assertEquals("95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957", X25519.carpim(
            "4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d".unhex(), "e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493".unhex()).hex())
        // the iterated vector: 1000 rounds reach carries a single vector does not
        var k = ByteArray(32).also { it[0] = 9 }; var u = k
        repeat(1000) { val r = X25519.carpim(k, u); u = k; k = r }
        assertEquals("684cf59ba83309552800ef566f2f4d3c1c3887c49360e3875f2eb94d99532c51", k.hex())
    }

    @Test fun agreesWithThePlatformOnRandomAndEdgeKeys() {
        val r = SecureRandom()
        repeat(300) {
            val s = ByteArray(32).also(r::nextBytes); val p = ByteArray(32).also(r::nextBytes)
            assertArrayEquals(jdk(s, p), X25519.carpim(s, p))
        }
        val s = ByteArray(32) { 7 }
        for (p in listOf(ByteArray(32) { -1 }, "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff".unhex(), ByteArray(32).also { it[0] = 2 }))
            assertArrayEquals(runCatching { jdk(s, p) }.getOrNull(), runCatching { X25519.carpim(s, p) }.getOrNull())
        assertThrows(IllegalStateException::class.java) { X25519.carpim(s, ByteArray(32)) }
    }

    @Test fun isFastEnoughForAPhone() {
        val s = ByteArray(32) { 3 }; val p = ByteArray(32).also { it[0] = 9 }
        repeat(50) { X25519.carpim(s, p) }
        val t = System.nanoTime(); repeat(50) { X25519.carpim(s, p) }
        val ms = (System.nanoTime() - t) / 50e6
        println("X25519 $ms ms")
        assert(ms < 20)
    }
}
