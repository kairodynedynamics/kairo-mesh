package com.kairodyne.mesh

import com.kairodyne.mesh.core.Cevap
import org.json.JSONArray
import org.json.JSONObject

/**
 * The caller's latest call as a screen shows it, kept on disk (Profile.cagri) so a restart shows the same. Four
 * steps, the ones AFAD's panels use too: Çağrı yolda → Kurum aldı → Ekip yolda → Ekip arıyor.
 */
@ConsistentCopyVisibility
public data class SonCagri internal constructor(
    val tur: String, val kisi: Int?, val zaman: Long,
    /** Ids of every envelope sent for this call: a receipt or an answer for any of them is about it. */
    val idler: List<String>,
    /** "var", "aranıyor" or "izin yok". */
    val konum: String = "aranıyor",
    /** When the authority took it (or, once withdrawn, the correction); 0 before. */
    val aldi: Long = 0,
    /** The authority's latest word on this call ("ekip", "yolda", "arama"), its text and its time. */
    val asama: String = "", val asamaMetin: String = "", val asamaZaman: Long = 0,
    /** Id of the correction that withdrew the call, or empty. */
    val iptal: String = "",
    /** What people at the authority wrote, oldest first. */
    val mesajlar: List<Pair<Long, String>> = emptyList(),
) {
    /** 0 on its way, 1 taken, 2 team on its way, 3 team searching. */
    public val adim: Int get() = when { asama == "arama" -> 3; asama == "yolda" -> 2; aldi > 0 || asama.isNotEmpty() -> 1; else -> 0 }

    /** Shown for as long as its answer is asked for; a withdrawn one only for an hour. */
    public fun gecerli(simdi: Long = System.currentTimeMillis()): Boolean = simdi - zaman < if (iptal.isEmpty()) 3 * 86_400_000L else 3_600_000L

    internal fun ulasti(id: String, simdi: Long) = if (if (iptal.isEmpty()) id in idler else id == iptal) copy(aldi = simdi) else this

    /** An answer to another call of the same phone never moves this one's steps. */
    internal fun yanit(c: Cevap): SonCagri = when {
        c.cagri !in idler -> copy(mesajlar = (mesajlar + (c.zaman to "Önceki çağrınız için: ${c.metin}")).takeLast(MESAJ))
        c.durum.isEmpty() -> copy(aldi = maxOf(aldi, c.zaman), mesajlar = (mesajlar + (c.zaman to c.metin)).takeLast(MESAJ))
        c.zaman <= asamaZaman -> this // an older word that a slower courier brought
        else -> copy(aldi = maxOf(aldi, c.zaman), asama = c.durum, asamaMetin = c.metin, asamaZaman = c.zaman)
    }

    internal fun json(): String = JSONObject().apply {
        put("tur", tur); kisi?.let { put("kisi", it) }; put("zaman", zaman); put("idler", JSONArray(idler)); put("konum", konum); put("aldi", aldi)
        put("asama", asama); put("asamaMetin", asamaMetin); put("asamaZaman", asamaZaman); put("iptal", iptal)
        put("mesajlar", JSONArray(mesajlar.map { JSONArray(listOf(it.first, it.second)) }))
    }.toString()

    internal companion object {
        private const val MESAJ = 20

        fun oku(s: String?): SonCagri? = runCatching {
            JSONObject(s!!).run {
                val m = getJSONArray("mesajlar")
                SonCagri(getString("tur"), if (has("kisi")) getInt("kisi") else null, getLong("zaman"),
                    getJSONArray("idler").let { a -> (0 until a.length()).map(a::getString) }, getString("konum"), getLong("aldi"),
                    getString("asama"), getString("asamaMetin"), getLong("asamaZaman"), getString("iptal"),
                    (0 until m.length()).map { i -> m.getJSONArray(i).let { it.getLong(0) to it.getString(1) } })
            }
        }.getOrNull()

        /** From the report itself (Cagri.rapor): a call put back by "Geri al", or one an older version left pending. */
        fun rapordan(rapor: String, zaman: Long, idler: List<String> = emptyList()): SonCagri? = runCatching {
            JSONObject(rapor).run { SonCagri(getString("tur"), if (has("kisi")) getInt("kisi") else null, zaman, idler, if (has("konum")) "var" else "aranıyor") }
        }.getOrNull()
    }
}
