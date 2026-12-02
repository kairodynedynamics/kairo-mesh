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
class Profile(context: Context) {
    private val prefs = context.getSharedPreferences("kairo", Context.MODE_PRIVATE)
    val identity: Identity

    init {
        val wrapped = prefs.getString("secret_enc", null)
        // builds before the Keystore move kept the key in the clear under "secret": migrate it once
        val secret = wrapped?.let { unwrap(b64(it)) } ?: prefs.getString("secret", null)?.let(::b64)
        identity = Identity.create(secret)
        if (wrapped == null) prefs.edit().putString("secret_enc", b64(wrap(identity.secret))).remove("secret").commit()
        // demo builds come with the operator demo's code, set here so the screen never says "no authority" in a demo
        // (an older build's demo authority had no server: it moves to the operator demo)
        val k = prefs.getString("kurum", null)
        // a handed-out build has no way to set another code, so its built-in authority always wins (an installed demo
        // updated to a municipality's build moves to that municipality); debug keeps codes set by the emulator test
        if (BuildConfig.DEMO_KURUM.isNotEmpty() && k != BuildConfig.DEMO_KURUM &&
            (k == null || !BuildConfig.DEBUG || k.contains("demo.kairodynedynamics.com")))
            prefs.edit().putString("kurum", BuildConfig.DEMO_KURUM).commit()
    }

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
        set(value) { prefs.edit().putString("bekleyen_acil", value).putStringSet("bekleyen_idler", emptySet()).commit() }

    /** When the pending report was last handed to the mesh (ms), to send it again before the mesh lets it expire. */
    var bekleyenZaman: Long
        get() = prefs.getLong("bekleyen_zaman", 0)
        set(value) { prefs.edit().putLong("bekleyen_zaman", value).commit() }

    /** Message ids of every envelope sent for the pending report: a receipt for any of them confirms it. */
    val bekleyenIdler: Set<String> get() = prefs.getStringSet("bekleyen_idler", emptySet())!!
    fun bekleyenIdEkle(id: String) { prefs.edit().putStringSet("bekleyen_idler", bekleyenIdler + id).commit() }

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
