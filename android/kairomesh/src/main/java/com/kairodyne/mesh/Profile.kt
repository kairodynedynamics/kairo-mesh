package com.kairodyne.mesh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kairodyne.mesh.core.Identity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Identity, contacts and delivered set in app-private storage. The private key is stored encrypted under an AES key
 * that lives in the Android Keystore and cannot be exported, so a copy of the app's files does not reveal it.
 */
internal class Profile(context: Context) {
    private val ayar = Ayar(context)
    private val prefs = context.getSharedPreferences("kairo", Context.MODE_PRIVATE)
    /** Made (and moved into the Keystore) at the first use, by the service: the screen reads the rest without it. */
    val identity: Identity by lazy {
        val wrapped = prefs.getString("secret_enc", null)
        // builds before the Keystore move kept the key in the clear under "secret": migrate it once
        // An emergency app must open whatever state the Keystore is in: after a system restore, a moved phone or a
        // damaged Keystore the stored key cannot be opened again, and the phone goes on with a new identity (calls
        // already on their way stay valid). Only a lasting failure counts; a busy Keystore is asked again.
        val secret = wrapped?.let { w -> dene { unwrap(b64(w)) } } ?: prefs.getString("secret", null)?.let { s -> runCatching { b64(s) }.getOrNull() }
        val kimlik = Identity.create(secret?.takeIf { it.size == 32 })
        if (wrapped == null || secret == null) {
            val kutu = dene { wrap(kimlik.secret) } ?: run { anahtarSil(); dene { wrap(kimlik.secret) } }
            // no working Keystore at all: kept in the app's private storage, and wrapped at a later start if it recovers
            if (kutu != null) prefs.edit().putString("secret_enc", b64(kutu)).remove("secret").commit()
            else prefs.edit().putString("secret", b64(kimlik.secret)).remove("secret_enc").commit()
        }
        kimlik
    }

    init {
        val k = prefs.getString("kurum", null)
        // the authority in the host app's manifest always wins, so an update moves the phone to a new one; a debuggable
        // app keeps a code set by the emulator test (an old demo code without a server excepted)
        if (ayar.kurum.isNotEmpty() && k != ayar.kurum &&
            (k == null || !ayar.hataAyiklama || k.contains("demo.kairodynedynamics.com")))
            prefs.edit().putString("kurum", ayar.kurum).commit()
    }

    /** Should the mesh run (also after a reboot)? A phone from before this setting existed was running if it has a key. */
    var acik: Boolean
        get() = prefs.getBoolean("acik", prefs.contains("secret_enc") || prefs.contains("secret"))
        set(value) { prefs.edit().putBoolean("acik", value).commit() }

    /** The emergency form as tapped, on disk the moment it reaches the service: a call being prepared (location,
     *  reading the text, proof of work) is not lost if the app dies meanwhile. Null once the call is queued. */
    var bekleyenForm: String?
        get() = prefs.getString("bekleyen_form", null)
        set(value) { prefs.edit().putString("bekleyen_form", value).putLong("bekleyen_form_zaman", System.currentTimeMillis()).commit() }
    /** When the form was written: an old one is never sent as if it were new. */
    val bekleyenFormZaman: Long get() = prefs.getLong("bekleyen_form_zaman", 0)
    /** The form was already sent again once after a restart: if that crashed too, it is not tried a third time. */
    var formTekrarlandi: Boolean
        get() = prefs.getBoolean("form_tekrar", false)
        set(value) { prefs.edit().putBoolean("form_tekrar", value).commit() }

    /** The call a correction or "I am safe" replaced, so a mistaken tap can be undone with one more tap. Kept for a
     *  day: an undo days later would send an old call (and an old location) as if it were new. */
    var oncekiAcil: String?
        get() = prefs.getString("onceki_acil", null)?.takeIf { System.currentTimeMillis() - prefs.getLong("onceki_zaman", 0) < 86_400_000L }
        set(value) { prefs.edit().putString("onceki_acil", value).putLong("onceki_zaman", System.currentTimeMillis()).commit() }

    val code: String get() = b64(identity.pub)

    val contacts: List<Pair<String, ByteArray>>
        get() = prefs.getStringSet("contacts", emptySet())!!.map { it.split("=", limit = 2) }.map { it[0] to b64(it[1]) }

    fun addContact(name: String, code: String) {
        prefs.edit().putStringSet("contacts", prefs.getStringSet("contacts", emptySet())!! + "$name=$code").apply()
    }

    /** The caller's own emergency report the authority has not yet confirmed, or null. */
    var bekleyenAcil: String?
        get() = prefs.getString("bekleyen_acil", null)
        set(value) { prefs.edit().putString("bekleyen_acil", value).commit() }

    /** When the pending report was last handed to the mesh (ms), to send it again before the mesh lets it expire. */
    var bekleyenZaman: Long
        get() = prefs.getLong("bekleyen_zaman", 0)
        set(value) { prefs.edit().putLong("bekleyen_zaman", value).commit() }

    /** The caller's latest call as the screen shows it, or null. */
    var cagri: SonCagri?
        get() = SonCagri.oku(prefs.getString("cagri", null))
        set(value) { prefs.edit().putString("cagri", value?.json()).commit() }

    /** A field-kit code signed by the authority (KitKodu), or null on an ordinary phone. */
    var kit: String?
        get() = prefs.getString("kit", null)
        set(value) { prefs.edit().putString("kit", value).commit() }

    /** Newest issue time of a notice the authority signed (ms): the clock never counts as earlier than this, so a
     *  phone's clock turned back cannot keep an expired kit code alive. */
    var imzaliZaman: Long
        get() = prefs.getLong("imzali_zaman", 0)
        set(value) { prefs.edit().putLong("imzali_zaman", value).apply() }

    /** The authority code (see Kurum), or null before the authority has given one. */
    var kurum: String?
        get() = prefs.getString("kurum", null)
        set(value) { prefs.edit().putString("kurum", value).commit() }

    var delivered: List<Pair<String, String>>
        get() = prefs.getString("delivered", "")!!.split(",").filter { it.isNotEmpty() }.map { it.substringBefore(":") to it.substringAfter(":") }
        // commit, not apply: the message is shown only once its id is on disk, so a crash cannot reopen a replay
        set(value) { prefs.edit().putString("delivered", value.joinToString(",") { "${it.first}:${it.second}" }).commit() }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun <T> dene(is_: () -> T): T? {
        for (i in 1..3) runCatching(is_).onSuccess { return it }.onFailure { if (i < 3) Thread.sleep(60L * i) }
        return null
    }

    private fun anahtarSil() { runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) } }

    private fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun unwrap(box: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, box, 0, 12))
            doFinal(box, 12, box.size - 12)
        }

    private companion object {
        const val ALIAS = "kairo-identity-wrap"
        fun b64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
        fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    }
}
