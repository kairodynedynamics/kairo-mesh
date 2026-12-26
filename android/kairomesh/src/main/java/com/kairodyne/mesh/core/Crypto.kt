package com.kairodyne.mesh.core

import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// Port of src/crypto.js. The envelope is Noise_X_25519_ChaChaPoly_SHA256, checked against a published test vector. Unaudited.

internal const val EPOCH_MS = 15 * 60 * 1000L
internal const val DAY_MS = 86_400_000L

private val SPKI = "302a300506032b656e032100".unhex()
private val PKCS8 = "302e020100300506032b656e04220420".unhex()
private val NONCE = ByteArray(12) // Noise nonce n = 0: pattern X uses each key for exactly one encryption

internal class Identity private constructor(val pub: ByteArray, val secret: ByteArray) {
    companion object {
        fun create(secret: ByteArray? = null): Identity {
            // Android's XDH key generator takes no curve parameter, so new keys come from 32 random bytes everywhere.
            val raw = secret ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            return Identity(dh(raw, TABAN), raw) // the public key is DH(secret, basepoint)
        }
    }
}

private val TABAN = u8(9, *IntArray(31))

private fun sistemDh(secret: ByteArray, pub: ByteArray): ByteArray {
    val kf = KeyFactory.getInstance("XDH")
    val ozel = kf.generatePrivate(PKCS8EncodedKeySpec(cat(PKCS8, secret)))
    val acik = kf.generatePublic(X509EncodedKeySpec(cat(SPKI, pub)))
    return KeyAgreement.getInstance("XDH").run { init(ozel); doPhase(acik, true); generateSecret() }
}

/** Does this system have a working X25519 (Android 13 does, older ones may not)? Asked once, against our own. */
private val sistemdeXdh: Boolean by lazy {
    val gizli = ByteArray(32) { (it + 1).toByte() }
    runCatching { same(sistemDh(gizli, TABAN), X25519.carpim(gizli, TABAN)) }.getOrDefault(false)
}

internal fun dh(secret: ByteArray, pub: ByteArray): ByteArray = if (sistemdeXdh) sistemDh(secret, pub) else X25519.carpim(secret, pub)

private val NOISE_NAME = "Noise_X_25519_ChaChaPoly_SHA256".toByteArray(Charsets.US_ASCII).copyOf(32) // zero-padded to the hash length
internal val PROLOGUE = "kairo-mesh-1".toByteArray(Charsets.US_ASCII) // binds envelopes to this protocol version

/** Noise SymmetricState after the pre-message `<- s` (noiseprotocol.org, revision 34). */
private class Noise(prologue: ByteArray, recipientPub: ByteArray) {
    private var h = NOISE_NAME
    private var ck = NOISE_NAME
    private var k = ByteArray(0)
    init { mixHash(prologue); mixHash(recipientPub) }
    fun mixHash(data: ByteArray) { h = sha256(h, data) }
    fun mixKey(ikm: ByteArray) { // Noise HKDF with two outputs
        val temp = hmac(ck, ikm)
        ck = hmac(temp, u8(1))
        k = hmac(temp, ck, u8(2))
    }
    fun encryptAndHash(plain: ByteArray): ByteArray = aead(k, plain, h).also { mixHash(it) }
    fun decryptAndHash(box: ByteArray): ByteArray = unaead(k, box, h).also { mixHash(box) }
}

/** The Noise X message `-> e, es, s, ss` followed by the payload. `eph` is fixed only by tests. */
internal fun noiseXWrite(sender: Identity, recipientPub: ByteArray, payload: ByteArray,
                         prologue: ByteArray = PROLOGUE, eph: Identity = Identity.create()): ByteArray {
    val st = Noise(prologue, recipientPub)
    st.mixHash(eph.pub)
    st.mixKey(dh(eph.secret, recipientPub))
    val who = st.encryptAndHash(sender.pub)
    st.mixKey(dh(sender.secret, recipientPub))
    return cat(eph.pub, who, st.encryptAndHash(payload))
}

internal fun noiseXRead(recipient: Identity, message: ByteArray, prologue: ByteArray = PROLOGUE): Opened {
    require(message.size >= 32 + 48 + 16) { "short envelope" }
    val ephPub = message.sub(0, 32)
    val st = Noise(prologue, recipient.pub)
    st.mixHash(ephPub)
    st.mixKey(dh(recipient.secret, ephPub))
    val senderPub = st.decryptAndHash(message.sub(32, 80))
    st.mixKey(dh(recipient.secret, senderPub))
    return Opened(senderPub, st.decryptAndHash(message.sub(80, message.size)))
}

// Java's name for it; Android 10 knows it under its own name only
private val CHACHA: String by lazy {
    listOf("ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding").first { runCatching { Cipher.getInstance(it) }.isSuccess }
}
private fun cipher(mode: Int, key: ByteArray, aad: ByteArray): Cipher =
    Cipher.getInstance(CHACHA).apply {
        init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(NONCE))
        updateAAD(aad)
    }
private fun aead(key: ByteArray, plain: ByteArray, aad: ByteArray = ByteArray(0)) = cipher(Cipher.ENCRYPT_MODE, key, aad).doFinal(plain)
private fun unaead(key: ByteArray, box: ByteArray, aad: ByteArray = ByteArray(0)) = cipher(Cipher.DECRYPT_MODE, key, aad).doFinal(box)

private fun pad(body: ByteArray): ByteArray {
    var size = 256
    while (size < body.size + 4) size *= 2
    return cat(be32(body.size.toLong()), body).copyOf(size)
}

internal fun seal(sender: Identity, recipientPub: ByteArray, body: ByteArray): ByteArray = noiseXWrite(sender, recipientPub, pad(body))

// Proof of work on emergency envelopes (see src/crypto.js): sha256(sealed || nonce) starts with POW_BITS zero bits.
internal const val POW_BITS = 18
private fun zeroBits(h: ByteArray): Int {
    var n = 0
    for (b in h) { val v = b.toInt() and 255; if (v == 0) { n += 8; continue }; n += Integer.numberOfLeadingZeros(v) - 24; break }
    return n
}
// The nonce is [day u32][counter u32]: work counts only around the day it was made for, so junk cannot be piled up
// before a disaster (see src/crypto.js).
private fun isGunu(timeMs: Long) = Math.floorDiv(timeMs, DAY_MS).coerceIn(0L, 0xFFFFFFFFL)
internal fun addWork(sealed: ByteArray, bits: Int = POW_BITS, timeMs: Long = System.currentTimeMillis()): ByteArray {
    var i = isGunu(timeMs) shl 32
    while (true) { val nonce = be64(i++); if (zeroBits(sha256(sealed, nonce)) >= bits) return cat(sealed, nonce) }
}
internal fun workDay(env: ByteArray): Long = if (env.size > 8) env.u32(env.size - 8) else 0L
/** Work made for about the day of [timeMs]: clocks differ a little, and a call is carried into the next day. */
internal fun workFresh(env: ByteArray, timeMs: Long) = Math.abs(workDay(env) - isGunu(timeMs)) <= 1
internal fun hasWork(env: ByteArray, bits: Int = POW_BITS) =
    env.size > 8 && zeroBits(sha256(env.sub(0, env.size - 8), env.sub(env.size - 8, env.size))) >= bits

// The authority's Ed25519 key signs announcements; phones ship with its public half.
private val ED_SPKI = "302a300506032b6570032100".unhex()
internal fun verifySignature(pub: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
    if (pub.size != 32 || sig.size != 64) return false
    // the platform's Ed25519 when the provider has it, otherwise the built-in verifier: same answer either way
    return runCatching {
        val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(cat(ED_SPKI, pub)))
        java.security.Signature.getInstance("Ed25519").run { initVerify(key); update(msg); verify(sig) }
    }.getOrElse { Ed25519.dogrula(pub, msg, sig) }
}

internal class Opened(val senderPub: ByteArray, val body: ByteArray)

/** Throws if the envelope is not for us or was altered. */
internal fun open(recipient: Identity, envelope: ByteArray): Opened {
    require(envelope.size >= 32 + 48 + 16 + 256) { "short envelope" }
    val read = noiseXRead(recipient, envelope)
    val padded = read.body
    val len = padded.u32(0)
    require(len <= padded.size - 4) { "bad padding" }
    return Opened(read.senderPub, padded.sub(4, 4 + len.toInt()))
}

private fun period(timeMs: Long, ms: Long) = Math.floorDiv(timeMs, ms).toString().toByteArray(Charsets.UTF_8)

internal fun recipientTag(pub: ByteArray, timeMs: Long): ByteArray = hmac(sha256(pub), period(timeMs, DAY_MS)).sub(0, 16)
internal fun recognitionKey(pub: ByteArray): ByteArray = sha256("kairo-rk", pub)
internal fun ephemeralId(key: ByteArray, timeMs: Long): ByteArray = hmac(key, period(timeMs, EPOCH_MS)).sub(0, 8)

/** Which contact (by recognition key) is using `eid`, tolerating one epoch of clock skew. */
internal fun recognise(eid: ByteArray, contacts: Map<String, ByteArray>, timeMs: Long): String? {
    if (eid.size != 8) return null
    for ((name, key) in contacts) for (skew in longArrayOf(0, -EPOCH_MS, EPOCH_MS))
        if (same(eid, ephemeralId(key, timeMs + skew))) return name
    return null
}
