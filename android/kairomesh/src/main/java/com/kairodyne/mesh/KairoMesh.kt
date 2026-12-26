package com.kairodyne.mesh

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/** An announcement of the authority, already checked against its signature. */
public data class Duyuru(val zaman: Long, val metin: String)

/** This phone is a field kit of the authority until [bitis]. */
public data class Kit(val ad: String, val bitis: Long, val yerelMerkez: Boolean)

/** Everything a screen needs, as one value: draw it, and draw it again whenever [KairoMesh.dinle] gives a new one. */
public data class Durum(
    /** Is the mesh running on this phone? */
    val calisiyor: Boolean = false,
    /** Name of the authority the calls go to, or null when the host app has no valid authority code. */
    val kurum: String? = null,
    /** The caller's latest call and how far it has come, or null. */
    val cagri: SonCagri? = null,
    /** A call is being prepared: the location is read, the text understood. */
    val hazirlaniyor: Boolean = false,
    /** A withdrawn call (or one "Güvendeyim" replaced) can be put back with [KairoMesh.geriAl]. */
    val geriAlinabilir: Boolean = false,
    val internet: Boolean = false,
    val bluetoothAcik: Boolean = true,
    /** Android 10 and 11 find no nearby phone while the location switch is off. */
    val konumAcik: Boolean = true,
    /** Phones in reach that can carry the call. */
    val yakin: Int = 0,
    val sesCaliyor: Boolean = false,
    val duyurular: List<Duyuru> = emptyList(),
    val kit: Kit? = null,
)

/** Something that happened once. The text is Turkish and fit to be shown. */
public enum class Olay {
    CAGRI_GONDERILDI, KURUM_ALDI, KURUM_YANITI,
    /** A second tap within seconds: the call is on its way already. */
    CAGRI_ZATEN_YOLDA,
    /** The call went without a location because the permission is missing: a good moment to ask for it. */
    KONUM_IZNI_YOK,
    KIT_BITTI,
    HATA,
}

/** Called on the main thread. */
public interface Dinleyici {
    /** At once on [KairoMesh.dinle], then on every change. */
    public fun durum(d: Durum)
    public fun olay(o: Olay, metin: String) {}
}

/**
 * KairoMesh for another app: calls for help that travel from phone to phone when there is no network, sealed to one
 * authority. The host app names that authority in its manifest and needs no other setup:
 *
 *     <meta-data android:name="com.kairodyne.mesh.KURUM" android:value="…approved authority code…" />
 *
 *     KairoMesh.baslat(context)                                   // once the user agreed; carries on after a reboot
 *     KairoMesh.dinle(context, dinleyici)                         // onStart; birak(dinleyici) in onStop
 *     KairoMesh.cagriGonder(context, "enkaz", kisi = 3, metin = "Ürgenpaşa Mh. 3. kat")
 *
 * Call from the main thread.
 */
public object KairoMesh {
    private val ana = Handler(Looper.getMainLooper())
    private val dinleyenler = ArrayList<Dinleyici>()
    private var durum: Durum? = null

    /** False before Android 10: hide the mesh there. A phone without Bluetooth LE still sends its own call over the internet. */
    public fun destekleniyor(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 29

    /** Runtime permissions to ask for. Without them a phone with internet still sends its own call. */
    public val izinler: List<String> = (BleTransport.IZINLER.toList() + Manifest.permission.ACCESS_FINE_LOCATION + Manifest.permission.ACCESS_COARSE_LOCATION +
        (if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())).distinct()

    /** May this app reach nearby phones? */
    public fun yakinIzniVar(context: Context): Boolean = BleTransport.IZINLER.all { izin(context, it) }

    /** May this app add the location to a call? */
    public fun konumIzniVar(context: Context): Boolean =
        izin(context, Manifest.permission.ACCESS_FINE_LOCATION) || izin(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    internal fun izin(c: Context, ad: String) = c.checkSelfPermission(ad) == PackageManager.PERMISSION_GRANTED

    /** Starts the mesh, and keeps it on across reboots until [durdur]. Call it again after a permission was granted. */
    public fun baslat(context: Context) {
        if (!destekleniyor(context)) return
        Profile(context).acik = true
        istek(context, Intent())
    }

    /** Stops the mesh: nothing is carried, and it stays off across reboots. An unconfirmed call goes on at the next [baslat]. */
    public fun durdur(context: Context) {
        Profile(context).acik = false
        context.stopService(Intent(context, MeshService::class.java))
    }

    /**
     * Sends a call for help. [tur]: a key of [Cagri.TURLER], or null when only [metin] says what happened (the phone
     * reads it). [ozel]: keys of [Cagri.OZEL]. The location is added when permitted. The result comes to the listener.
     */
    public fun cagriGonder(context: Context, tur: String?, kisi: Int? = null, ozel: Set<String> = emptySet(), metin: String = "") {
        val uygun = destekleniyor(context) && (tur in Cagri.TURLER || (tur == null && metin.isNotBlank()))
        if (!uygun) return olay(Olay.HATA, if (destekleniyor(context)) "Çağrının türü ya da metni gerekli." else "Bu telefon desteklenmiyor.")
        Profile(context).acik = true // a call needs the mesh
        yukle(context)
        guncelle { it.copy(hazirlaniyor = true) }
        istek(context, Intent().putExtra("acil", "${tur ?: ""}|${kisi ?: ""}|${ozel.joinToString(",")}|${metin.replace("|", " ")}"))
    }

    /** "I am safe": replaces the pending call; [geriAl] puts it back. */
    public fun guvendeyim(context: Context): Unit = cagriGonder(context, "guvende")

    /** The latest call was a mistake, or help is no longer needed. */
    public fun geriCek(context: Context) {
        Profile(context).cagri?.idler?.lastOrNull()?.let { istek(context, Intent().putExtra("iptal", it)) }
    }

    /** Undoes [geriCek] or [guvendeyim]. */
    public fun geriAl(context: Context): Unit = istek(context, Intent().putExtra("geriAl", "1"))

    /** The loud signal rescuers listen for: goes on with the screen off until switched off. */
    public fun sesliSinyal(context: Context, acik: Boolean): Unit = istek(context, Intent().putExtra("siren", if (acik) "ac" else "kapat"))

    /** Authority staff: makes this phone a field kit with the authority's code, or with null an ordinary phone again. */
    public fun kitKodu(context: Context, kod: String?): Unit = istek(context, Intent().putExtra("kit", kod ?: "kapat"))

    public fun durum(context: Context): Durum = yukle(context)

    public fun dinle(context: Context, d: Dinleyici) {
        if (d !in dinleyenler) dinleyenler += d
        d.durum(yukle(context))
    }

    public fun birak(d: Dinleyici) { dinleyenler -= d }

    /** Test automation (add, send, kurum, kit, acil extras); does nothing unless the host app is debuggable. */
    public fun otomasyon(context: Context, ekler: Bundle?) {
        if (ekler != null && Ayar(context).hataAyiklama) istek(context, Intent().putExtras(ekler))
    }

    // --- the service's side -------------------------------------------------------------------------------------------

    private fun istek(context: Context, i: Intent) {
        i.setClass(context, MeshService::class.java)
        // from the background Android 12+ may refuse a foreground start; a service already running still takes the request
        if (runCatching { context.startForegroundService(i) }.isSuccess || runCatching { context.startService(i) }.isSuccess) return
        guncelle { it.copy(hazirlaniyor = false) }
        olay(Olay.HATA, "Android arka planda başlatmaya izin vermedi; uygulamayı açıp yeniden deneyin.")
    }

    /** What the disk says before the service has spoken, so the first screen after a restart is already right. */
    private fun yukle(context: Context): Durum = durum ?: Profile(context).let { p ->
        Durum(kurum = p.kurum?.let { Kurum.parse(it, Ayar(context))?.ad }, cagri = p.cagri, geriAlinabilir = p.oncekiAcil != null)
    }.also { durum = it }

    internal fun guncelle(f: (Durum) -> Durum) = anada {
        val eski = durum ?: Durum()
        val yeni = f(eski)
        if (yeni != eski) { durum = yeni; dinleyenler.toList().forEach { it.durum(yeni) } }
    }

    internal fun olay(o: Olay, metin: String) = anada { dinleyenler.toList().forEach { it.olay(o, metin) } }

    private fun anada(is_: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) is_() else ana.post(is_) }
}

/** What the host app's manifest says. Read from there, so it is known however Android restarts the service. */
internal class Ayar(context: Context) {
    private val app = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
    val hataAyiklama = app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val kurum: String = app.metaData?.getString("com.kairodyne.mesh.KURUM")?.trim() ?: ""
    /** A root trusted besides the production root: tests and demos only. */
    val ekKok: String = app.metaData?.getString("com.kairodyne.mesh.EK_KOK")?.trim() ?: ""
    val ad: String = app.loadLabel(context.packageManager).toString()
    val surum: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
}
