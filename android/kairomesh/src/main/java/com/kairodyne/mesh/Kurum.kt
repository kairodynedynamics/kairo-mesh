package com.kairodyne.mesh

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.kairodyne.mesh.core.KurumKodu
import com.kairodyne.mesh.core.YerelHttp
import kotlin.concurrent.thread

/**
 * The authority this phone sends emergency calls to: its sealing key, its announcement-signing key, its server and
 * its name. Given as one "authority code", accepted only when approved by a root built into the app (KurumKodu).
 */
internal class Kurum(val pub: ByteArray, val signPub: ByteArray, val url: String, val ad: String, val code: String) {

    /** A field kit's local Çağrı İşlem Merkezi (KitKodu): when reachable, calls go there first, over the site's own
     *  network, and the ÇİM forwards them to the centre once it has a link. Envelopes are sealed and receipts are
     *  checked against their hash, so plain http on the local network reveals and forges nothing. */
    @Volatile var yerel: String? = null
    @Volatile private var yerelVar = false
    @Volatile private var sonYoklama = 0L

    /** Is the local ÇİM answering? Checked at most every 20 s, off the caller's thread. */
    fun yerelErisilebilir(): Boolean {
        val y = yerel ?: return false
        val simdi = android.os.SystemClock.elapsedRealtime() // the phone's clock may be set back
        if (sonYoklama == 0L || simdi - sonYoklama > 20_000) {
            sonYoklama = simdi
            thread(name = "kairo-cim-yokla") {
                yerelVar = runCatching { YerelHttp.istek(y, "/saglik", null).first == 200 }.getOrDefault(false)
            }
        }
        return yerelVar
    }

    private class Bekleyen(val env: ByteArray, val done: (ByteArray?) -> Unit)
    private val kuyruk = java.util.concurrent.LinkedBlockingQueue<Bekleyen>()
    @Volatile private var topluYok = false
    private val isci by lazy {
        thread(name = "kairo-uplink", isDaemon = true) {
            while (true) {
                val parti = ArrayList<Bekleyen>()
                parti += kuyruk.take()
                Thread.sleep(250) // what arrives meanwhile goes in the same request: one satellite round trip per batch
                kuyruk.drainTo(parti, 199)
                val hedef = if (yerelVar) yerel!! else url
                // a failed batch (no link) leaves every call for a later round; only a server without the batch
                // endpoint (404) gets them one by one
                val sonuc = if (topluYok && hedef == url) null
                    else runCatching { if (hedef == url) toplu(hedef, parti.map { it.env }) else yerelToplu(hedef, parti.map { it.env }) }
                        .getOrElse { parti.map { null } }
                if (sonuc != null) parti.forEachIndexed { i, b -> b.done(sonuc[i]) }
                else parti.forEach { b -> b.done(runCatching { tek(hedef, b.env) }.getOrNull()) }
            }
        }
    }

    /** Queues the envelope; calls back (on the uplink thread) with the 16-byte receipt, an empty array when the
     *  authority refused it for good, or null to retry later. Calls queued together go in one batch. */
    fun upload(env: ByteArray, done: (ByteArray?) -> Unit) { isci; kuyruk.put(Bekleyen(env, done)) }

    private fun tek(hedef: String, env: ByteArray): ByteArray? =
        (URL("$hedef/v1/acil").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("content-type", "application/octet-stream")
            outputStream.use { it.write(env) }
            // 422: refused for good, an empty receipt tells the node to drop it; otherwise null retries later
            if (responseCode == 422) ByteArray(0)
            else if (responseCode == 200) inputStream.use { it.readBytes() }.takeIf { it.size == 16 } else null
        }

    /** POST /v1/acil/toplu (src/kurum.js): [u32 length][envelope]... -> [status][receipt 16] per envelope. Null when
     *  the server has no batch endpoint (it then gets single posts) or the request failed as a whole. */
    private fun toplu(hedef: String, zarflar: List<ByteArray>): List<ByteArray?>? =
        (URL("$hedef/v1/acil/toplu").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 30_000
            setRequestProperty("content-type", "application/octet-stream")
            outputStream.use { o -> for (z in zarflar) { o.write(java.nio.ByteBuffer.allocate(4).putInt(z.size).array()); o.write(z) } }
            if (responseCode == 404 || responseCode == 405) { if (hedef == this@Kurum.url) topluYok = true; return null }
            if (responseCode != 200) return zarflar.map { null }
            val b = inputStream.use { it.readBytes() }
            if (b.size != zarflar.size * 17) return zarflar.map { null }
            zarflar.indices.map { i ->
                when (b[i * 17].toInt()) { 1 -> b.copyOfRange(i * 17 + 1, i * 17 + 17); 2 -> ByteArray(0); else -> null }
            }
        }

    private fun yerelToplu(hedef: String, zarflar: List<ByteArray>): List<ByteArray?> {
        val govde = java.io.ByteArrayOutputStream().apply { for (z in zarflar) { write(java.nio.ByteBuffer.allocate(4).putInt(z.size).array()); write(z) } }.toByteArray()
        val (kod, b) = YerelHttp.istek(hedef, "/v1/acil/toplu", govde)
        if (kod != 200 || b.size != zarflar.size * 17) return zarflar.map { null }
        return zarflar.indices.map { i -> when (b[i * 17].toInt()) { 1 -> b.copyOfRange(i * 17 + 1, i * 17 + 17); 2 -> ByteArray(0); else -> null } }
    }

    /** POST /v1/cevap (Node.cevapSor): the authority's answers to calls this phone made or carried. A kit asks its ÇİM. */
    fun cevaplar(sorgu: ByteArray, done: (List<ByteArray>?) -> Unit) = thread(name = "kairo-cevap") {
        done(runCatching {
            val y = yerel
            val (kod, b) = if (yerelVar && y != null) YerelHttp.istek(y, "/v1/cevap", sorgu)
            else (URL("$url/v1/cevap").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 15_000
                setRequestProperty("content-type", "application/octet-stream")
                outputStream.use { it.write(sorgu) }
                responseCode to (if (responseCode == 200) inputStream.use { it.readBytes() } else ByteArray(0))
            }
            if (kod != 200) null else JSONArray(b.toString(Charsets.UTF_8)).let { a -> (0 until a.length()).map { Base64.decode(a.getString(it), Base64.NO_WRAP) } }
        }.getOrNull())
    }

    /** GET the authority's current signed announcements: from the local ÇİM when a kit reaches it (the ÇİM keeps
     *  the centre's, its own key's and the kit withdrawals, from its last sync), else from the centre. */
    fun announcements(done: (List<ByteArray>) -> Unit) = thread(name = "kairo-downlink") {
        done(runCatching {
            val y = yerel
            val metin = if (yerelVar && y != null) YerelHttp.istek(y, "/v1/duyuru", null).let { (kod, b) ->
                if (kod != 200) return@runCatching emptyList<ByteArray>() else b.toString(Charsets.UTF_8) }
            else (URL("$url/v1/duyuru").openConnection() as HttpURLConnection).run {
                connectTimeout = 10_000; readTimeout = 15_000
                if (responseCode != 200) return@runCatching emptyList<ByteArray>()
                inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            }
            val a = JSONArray(metin)
            (0 until a.length()).map { hex(a.getString(it)) }
        }.getOrDefault(emptyList()))
    }

    companion object {
        /** The production root (src/kurum-cli.js kok): its private half is kept offline. */
        private const val KOK = "KMrne+ak0Iqr3rLzZ9uI7Qic8fWv6o/Na2H15FF25So="

        /** Null for a malformed code or one no trusted root approved (a fake code is never stored). */
        fun parse(code: String, ayar: Ayar): Kurum? =
            KurumKodu.ac(code, (listOf(KOK) + ayar.ekKok.split(",").filter { it.isNotEmpty() }).mapNotNull { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() })
                // authority servers only over https (a debuggable app: http too, for the emulator test)
                ?.takeIf { ayar.hataAyiklama || it.url.startsWith("https://") }
                ?.let { Kurum(it.pub, it.signPub, it.url, it.ad, code.trim()) }

        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}

/** The words of a call: what a caller can choose, as the authority's panels know them. */
public object Cagri {
    // KairoMesh is for natural disasters that take the network down, not everyday emergencies (those go to 112).
    // No urgency levels: every call is urgent. Two kinds, so the authority can give them to different operators:
    // rescue (the four life-threatening situations, docs/08-acil-ekran.md) and needs (shelter, food and water).
    public val TURLER: Map<String, String> = linkedMapOf(
        "enkaz" to "Enkaz altındayım", "saglik" to "Yaralı var", "yangin" to "Yangın / gaz",
        "yardim" to "Başka afet acili",
        "barinma" to "Barınak gerekiyor", "gida_su" to "Yiyecek / su gerekiyor",
        "kayip" to "Yakınımı arıyorum",
        "guvende" to "Güvendeyim",
    )
    public val HAYATI: List<String> = listOf("enkaz", "saglik", "yangin", "yardim")
    /** Requests for shelter, food and water: urgent too, but a separate kind the authority sorts after rescue. */
    public val IHTIYAC: List<String> = listOf("barinma", "gida_su")
    public val ALT_YAZI: Map<String, String> = mapOf("enkaz" to "Bina çöktü, çıkamıyorum", "saglik" to "Afette yaralandık, tıbbi yardım gerekiyor",
        "yangin" to "Afetten sonra yangın ya da gaz kaçağı", "yardim" to "Sel, heyelan, mahsur kalma: yazarak anlatın",
        "barinma" to "Evimiz kullanılamıyor, sığınacak yer yok", "gida_su" to "Yiyeceğimiz ya da içme suyumuz kalmadı")
    public val OZEL: Map<String, String> = linkedMapOf(
        "bebek" to "Bebek", "cocuk" to "Çocuk", "yasli" to "Yaşlı", "yarali" to "Yaralı",
        "hamile" to "Hamile", "engelli" to "Engelli",
    )
    /** A fresher GPS fix for the caller's last call, found after it was sent (not a call itself). */
    internal fun konumGuncel(enlem: Double, boylam: Double, dogruluk: Float?, zaman: Long) = JSONObject().apply {
        put("v", 1); put("tur", "konum")
        put("konum", JSONObject().apply {
            put("enlem", enlem); put("boylam", boylam); dogruluk?.let { put("dogruluk_m", it.toDouble()) }; put("zaman", zaman); put("kaynak", "gps")
        })
    }.toString()

    /** "I sent that by mistake / I am safe now": points the authority at the earlier call [ref]. */
    internal fun duzeltme(ref: String, zaman: Long) = JSONObject().apply {
        put("v", 1); put("tur", "iptal"); put("iptal_ref", ref); put("zaman", zaman)
        put("metin", "Önceki çağrı yanlışlıkla gönderildi ya da artık yardım gerekmiyor.")
    }.toString()

    internal fun rapor(tur: String, kisi: Int?, ozel: Set<String>, metin: String, enlem: Double?, boylam: Double?, dogruluk: Float?, zaman: Long,
              secim: JSONObject? = null, cihaz: JSONObject? = null) = // secim: what the caller tapped
        JSONObject().apply {
            put("v", 1); put("tur", tur)
            if (kisi != null) put("kisi", kisi)
            secim?.let { put("secim", it) }
            cihaz?.let { put("cihaz", it) }
            put("ozel", JSONArray(ozel.sorted()))
            if (metin.isNotBlank()) put("metin", metin.take(500))
            if (enlem != null && boylam != null) put("konum", JSONObject().apply {
                put("enlem", enlem); put("boylam", boylam); dogruluk?.let { put("dogruluk_m", it.toDouble()) }; put("zaman", zaman)
                // an old fix still helps rescuers, but the dispatcher must know it is old
                if (System.currentTimeMillis() - zaman > 60_000) put("kaynak", "son-bilinen")
            })
        }.toString()
}
