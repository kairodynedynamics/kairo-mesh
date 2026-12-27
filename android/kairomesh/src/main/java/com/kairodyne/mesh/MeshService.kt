package com.kairodyne.mesh

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import com.kairodyne.mesh.core.Node
import com.kairodyne.mesh.core.KitKodu
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runs the mesh as a foreground service so the phone keeps carrying mail with the screen off or the app closed.
 * Takes its orders as intent extras from [KairoMesh] and tells it what a screen should show.
 *
 * Emergency relay: with an authority code set, the phone carries everyone's emergency calls, and whenever it has a
 * validated internet connection it uploads them to the authority in the background and fetches the authority's
 * signed announcements to pass on. Uploads and fetches run on worker threads; their results come back under the
 * same lock as every other call into the node.
 */
internal class MeshService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val ayar by lazy { Ayar(this) }
    private lateinit var profile: Profile
    private lateinit var node: Node
    private lateinit var transport: BleTransport
    private var kurum: Kurum? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Afet ağı", NotificationManager.IMPORTANCE_LOW))
        // connectedDevice may start before the Bluetooth permission (CHANGE_NETWORK_STATE also qualifies): a phone
        // with internet sends its own call even if "Nearby devices" was refused
        try {
            startForeground(BILDIRIM, bildirim(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            // Android 12+ may refuse a start from the background (the Doze alarm after the process was killed): no
            // crash; the next opening of the app, the next alarm or a reboot starts it again
            Log.w(BleTransport.TAG, "ön plan hizmeti başlatılamadı: ${e.message}")
            KairoMesh.guncelle { it.copy(hazirlaniyor = false) }
            stopSelf()
            return
        }
        profile = Profile(this)
        if (!profile.acik) return stopSelf() // switched off meanwhile (an alarm of before)
        hazir = true
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(UYARI, "Kurum ve çağrı", NotificationManager.IMPORTANCE_HIGH))
        transport = BleTransport(this) { frame -> synchronized(this) { node.receive(frame) } }
        transport.onDurum = { acik -> KairoMesh.guncelle { it.copy(bluetoothAcik = acik) } }
        if (profile.cagri == null) profile.bekleyenAcil?.let { profile.cagri = SonCagri.rapordan(it, profile.bekleyenZaman) } // left by an older version
        buildNode()
        show("READY code=${profile.code}")
        kurum?.let { show("KURUM ${it.url} ad=${it.ad}") }
        profile.cagri.let { c -> KairoMesh.guncelle { it.copy(calisiyor = true, cagri = c, geriAlinabilir = profile.oncekiAcil != null) } }
        // a newly met phone is greeted at once, but never more often than the node's 2-second budget allows
        transport.onPeer = { main.post { if (SystemClock.elapsedRealtime() - lastTick >= BUSY_MS) { main.removeCallbacks(ticker); ticker.run() } } }
        bluetoothBaslat()
        main.post(ticker)
        // a call that was being prepared when the app died goes out now; once only (if preparing it is what kills
        // the app, it must not crash for ever), and only if it is recent (never an old form as a new call)
        profile.bekleyenForm?.let { f ->
            if (!profile.formTekrarlandi && System.currentTimeMillis() - profile.bekleyenFormZaman < 3_600_000L) {
                profile.formTekrarlandi = true
                emergency(f, tekrar = true)
            } else profile.bekleyenForm = null
        }
    }

    private var hazir = false
    private var yukleniyor = false

    /** The announcements in force, newest first: one that expired or was withdrawn is gone. Call under the node lock. */
    private fun duyurulariGoster() {
        val l = node.duyurular.map { Duyuru(it.issued, it.text) }
        KairoMesh.guncelle { it.copy(duyurular = l) }
    }

    private fun bildirim() = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle(ayar.ad).setContentText("Acil çağrılar için hazır").setOngoing(true).build()

    private var bluetoothBasladi = false

    private fun bluetoothBaslat() {
        if (bluetoothBasladi) return
        val izin = BleTransport.IZINLER.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (!izin) return show("BLUETOOTH_IZNI_YOK")
        bluetoothBasladi = true
        transport.start()
    }

    // AtomicFile: fsync before the rename, so a battery dying mid-write leaves the previous copy, never an empty one
    private val kayitDosyasi by lazy { android.util.AtomicFile(java.io.File(filesDir, "tasinan.txt")) }
    private val yazici = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** The caller's orders (a call, a correction, a resend), one after another: what was tapped last is what counts. */
    private val isler = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var sonKayitIzi = -1L
    private var sonYazim = 0L

    /** Writes what the node carries when it changed (see Node.kayit), off the main thread. Call under the node lock. */
    private fun kaydet(hemen: Boolean = false) {
        val iz = node.kayitIzi
        if (iz == sonKayitIzi) return
        // shortcut: the whole store is rewritten on a change; a kit holding thousands of calls does so at most every
        // 10 s (a crash loses at most what came in meanwhile). An append-only file if a kit ever needs less than that.
        if (!hemen && node.carrying > 200 && SystemClock.elapsedRealtime() - sonYazim < 10_000) return
        sonYazim = SystemClock.elapsedRealtime()
        sonKayitIzi = iz
        val metin = node.kayit().toByteArray()
        val yaz = Runnable {
            val akis = runCatching { kayitDosyasi.startWrite() }.getOrNull()
            if (akis == null) { sonKayitIzi = -1L; return@Runnable } // written again on the next tick
            try { akis.write(metin); kayitDosyasi.finishWrite(akis) }
            catch (e: java.io.IOException) { kayitDosyasi.failWrite(akis); sonKayitIzi = -1L; Log.w(BleTransport.TAG, "kayıt yazılamadı: ${e.message}") }
        }
        // the service is shutting down: written here, now, rather than lost with the call being prepared
        try { yazici.execute(yaz) } catch (e: java.util.concurrent.RejectedExecutionException) { yaz.run() }
    }

    /** (Re)creates the node, e.g. when the authority code changes, with what was carried before. */
    private fun buildNode() = synchronized(this) {
        // from the old node itself if there is one (the file may still be being written), else from disk
        val onceki = if (::node.isInitialized) node.kayit() else runCatching { String(kayitDosyasi.readFully()) }.getOrNull()
        kurum = profile.kurum?.let { Kurum.parse(it, ayar) }
        val k = kurum
        // a field kit: only with the authority's signature over it (a stranger cannot point kits at his laptop), and
        // only until its end date; an expired code is forgotten, so the phone is an ordinary phone again
        kit = k?.let { kk -> profile.kit?.let { KitKodu.ac(it, kk.signPub, simdi()) } }
        // why a stored code no longer works: the old format (no end date), past its end date, or not this authority's
        val kitNeden = if (profile.kit != null && kit == null && k != null) when {
            profile.kit!!.startsWith("KAIROKIT1;") -> "KIT_ESKI"
            KitKodu.ac(profile.kit!!, k.signPub, simdi = 0) != null -> "KIT_SURESI_DOLDU"
            else -> "KIT_GECERSIZ"
        } else null
        if (kitNeden != null) profile.kit = null
        k?.yerel = kit?.yerel?.takeIf { it.isNotEmpty() }
        val kitMi = kit != null
        node = Node(profile.identity, transport::send, { from, text ->
            profile.delivered = node.delivered // on disk before it is shown, so a restart cannot be used to replay it
            show("RECV from=$from text=$text")
        }, delivered = profile.delivered,
            authority = k?.pub, online = { online() || (kitMi && k?.yerelErisilebilir() == true) },
            uplink = k?.let { kk -> { env: ByteArray, done: (ByteArray?) -> Unit -> kk.upload(env) { r -> synchronized(this) { done(r) } } } },
            onEmergencyDelivered = { id ->
                // only a receipt for this caller's pending call says "the authority has your call"; a location
                // follow-up, a correction or an older call arriving is not that
                val c = profile.cagri
                cagriYaz { it?.ulasti(id, System.currentTimeMillis()) }
                if (c != null && id in c.idler && c.iptal.isEmpty()) {
                    profile.bekleyenAcil = null
                    show("ACIL_ULASTI id=$id saat=${saat()}")
                    KairoMesh.olay(Olay.KURUM_ALDI, "Kurum çağrınızı aldı")
                    bildir("Kurum çağrınızı aldı", "Yardım çağrınız ${saat()} itibarıyla kurumda.")
                } else show("EK_ULASTI id=$id saat=${saat()}")
            },
            authoritySign = k?.signPub,
            downlink = k?.let { kk -> { done: (List<ByteArray>) -> Unit -> kk.announcements { f -> synchronized(this) { done(f) } } } },
            onAnnouncement = { n ->
                // machine notices (a ÇİM's key, withdrawn kit codes) are read here, never shown; the node calls this
                // under its lock, so turning the kit off waits for the main thread
                if (n.issued > profile.imzaliZaman) profile.imzaliZaman = n.issued
                if (n.text.startsWith("#")) { if (kit?.iptalMi(n.text) == true) main.post { kitKapat("KIT_IPTAL") } }
                else { show("DUYURU ${n.text}"); if (!yukleniyor) bildir("Kurum duyurusu", n.text) } // restored ones were notified before
            },
            cevapHatti = k?.let { kk -> { q: ByteArray, done: (List<ByteArray>?) -> Unit -> kk.cevaplar(q) { l -> synchronized(this) { done(l) } } } },
            onKurum = { c ->
                profile.delivered = node.delivered
                cagriYaz { it?.yanit(c) }
                show("KURUM_YANITI durum=${c.durum.ifEmpty { "-" }} ses=${c.ses}")
                KairoMesh.olay(Olay.KURUM_YANITI, c.metin)
                bildir("Kurumdan yanıt", c.metin)
                // rings only for a fresh request: one that travelled for hours finds no rescuers listening any more
                if (c.ses && System.currentTimeMillis() - c.zaman < SES_TAZE_MS) main.post { sirenAc(SES_SURE_MS) }
            },
            acilKota = if (kitMi) Node.KIT_ACIL else 24, maxStore = if (kitMi) Node.KIT_DEPO else 40)
        kit?.let { show("KIT bitis=${it.bitis} yerel=${it.yerel.ifEmpty { "-" }} ad=${it.ad}") }
        val (kurumAd, kitDurumu) = k?.ad to kit?.let { Kit(it.ad, it.bitis, it.yerel.isNotEmpty()) }
        KairoMesh.guncelle { it.copy(kurum = kurumAd, kit = kitDurumu) }
        kitNeden?.let(::kitBitti)
        for ((name, pub) in profile.contacts) node.addContact(name, pub)
        yukleniyor = true
        onceki?.let { runCatching { node.yukle(it) } }
        yukleniyor = false
        duyurulariGoster()
        sonKayitIzi = -1L
        kaydet(hemen = true)
        // A call the authority has not confirmed survives a restart of the app or the phone: its envelope comes back
        // from disk, or, if that is gone, it is sent again.
        if (k != null && profile.bekleyenAcil != null && node.kendiAcil == 0) yenidenGonder()
    }

    /**
     * Sends the pending call again. Runs after a restart, and every [YENIDEN_MS] while unconfirmed: the mesh drops an
     * envelope after a day, and the caller must not be left believing a call is on its way when it is not. The
     * authority may receive it twice; a duplicate costs less than a lost call.
     */
    private fun yenidenGonder(satir: String = "ACIL_YENIDEN") {
        val bekleyen = profile.bekleyenAcil ?: return
        profile.bekleyenZaman = System.currentTimeMillis()
        isler.execute {
            try {
                // the screen's record in the same lock as the envelope: a receipt may come within milliseconds
                val id = synchronized(this) {
                    acil(bekleyen).also { id ->
                        cagriYaz { c ->
                            // "Geri al" puts back the withdrawn call, or the one "I am safe" had replaced: a new call to the authority
                            if (c == null || satir == "GERI_ALINDI") SonCagri.rapordan(bekleyen, System.currentTimeMillis(), listOf(id))
                            else c.copy(idler = c.idler + id)
                        }
                    }
                }
                show("$satir id=$id saat=${saat()}")
            } catch (e: RuntimeException) { hata("Çağrı yeniden gönderilemedi: ${e.message}") }
        }
    }

    private fun kitBitti(neden: String) { show(neden); KairoMesh.olay(Olay.KIT_BITTI, KIT_BITTI[neden]!!) }

    private fun bildir(baslik: String, metin: String) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // a touch opens the host app
        val ac = packageManager.getLaunchIntentForPackage(packageName)?.let { android.app.PendingIntent.getActivity(this, BILDIRIM, it, android.app.PendingIntent.FLAG_IMMUTABLE) }
        getSystemService(NotificationManager::class.java).notify((baslik + metin).hashCode(),
            Notification.Builder(this, UYARI).setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle(baslik)
                .setContentText(metin).setStyle(Notification.BigTextStyle().bigText(metin)).setContentIntent(ac).setAutoCancel(true).build())
    }

    private fun online(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hazir) return START_NOT_STICKY
        intent?.getStringExtra("add")?.split("=", limit = 2)?.takeIf { it.size == 2 }?.let { addContact(it[0], it[1]) }
        intent?.getStringExtra("send")?.split("=", limit = 2)?.takeIf { it.size == 2 }?.let { send(it[0], it[1]) }
        intent?.getStringExtra("kurum")?.let(::setKurum)
        intent?.getStringExtra("kit")?.let(::setKit)
        intent?.getStringExtra("acil")?.let { emergency(it) }
        intent?.getStringExtra("iptal")?.let(::duzelt)
        if (intent?.hasExtra("geriAl") == true) geriAl()
        intent?.getStringExtra("siren")?.let { if (it == "ac") sirenAc(Long.MAX_VALUE) else sirenKapat() }
        bluetoothBaslat() // the permission may have been granted since
        if (intent?.hasExtra("uyan") == true) {
            // the alarm below: the CPU stays up long enough for a round of greetings, uploads and the resend check
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kairo:uyan").acquire(15_000)
            main.post { main.removeCallbacks(ticker); ticker.run() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (hazir) {
            synchronized(this) { kaydet(hemen = true) }; transport.stop()
            getSystemService(android.app.AlarmManager::class.java).cancel(uyanma())
            KairoMesh.guncelle { it.copy(calisiyor = false, hazirlaniyor = false, internet = false, yakin = 0) }
        }
        sirenKapat()
        isler.execute { yazici.shutdown() } // after the last order, so what it wrote is written in order
        isler.shutdown() // what is queued is still done
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    private fun addContact(name: String, code: String) {
        try {
            synchronized(this) { node.addContact(name, Base64.decode(code, Base64.NO_WRAP)) }
            profile.addContact(name, code)
            show("PAIRED $name")
        } catch (e: IllegalArgumentException) { show("ERROR bad pairing code for $name") }
    }

    private fun send(name: String, text: String) {
        try {
            synchronized(this) { node.sendMessage(name, text) }
            show("QUEUED to=$name")
        } catch (e: RuntimeException) { show("ERROR ${e.message}") }
    }

    @Volatile private var kit: KitKodu? = null

    /** Makes this phone a field kit (or an ordinary phone again with "kapat"). The code must carry the authority's
     *  signature and be within its end date; a wrong one changes nothing. */
    private fun setKit(code: String) {
        if (code == "kapat") return if (profile.kit != null) kitKapat("KIT_KAPALI") else hata("Kit modu zaten kapalı.")
        val k = kurum ?: return hata("Kit kodu için önce kurum kodu gerekli.")
        if (code.isBlank()) return hata("Kit kodu boş: AFAD panelinden alınan kodu yapıştırın.")
        if (KitKodu.ac(code, k.signPub, simdi()) == null) return hata(
            if (code.trim().startsWith("KAIROKIT1;")) "Kit kodu eski biçimde (süresiz): AFAD'dan yeni kod isteyin" else
            if (KitKodu.ac(code, k.signPub, simdi = 0) != null) "Kit kodunun süresi dolmuş: AFAD'dan yeni kod isteyin (telefonun tarih ve saati yanlışsa önce onu düzeltin)"
            else "Kit kodu geçersiz: kurumun imzası tutmuyor ya da kod eksik kopyalandı")
        profile.kit = code.trim()
        buildNode()
    }

    /** Back to an ordinary phone: turned off by hand, withdrawn by the authority, or past its end date. */
    private fun kitKapat(neden: String) {
        profile.kit = null
        buildNode()
        kitBitti(neden)
        kurum?.let { show("KURUM ${it.url} ad=${it.ad}") }
    }

    private var sonCim: ByteArray? = null

    /** The time a kit code's end date is checked against: the phone's clock, but never earlier than the newest
     *  notice the authority signed (see Profile.imzaliZaman). */
    private fun simdi() = maxOf(System.currentTimeMillis(), profile.imzaliZaman)

    /** Sends an emergency report: to the authority and, in a ÇİM's area, to that ÇİM as well. If no ÇİM is known
     *  for the place yet, the node is given the location, so a ÇİM announced later still gets a copy. */
    private fun acil(json: String, takip: Boolean = false): String {
        val k = runCatching { JSONObject(json).optJSONObject("konum") }.getOrNull()
        val konum = k?.let { doubleArrayOf(it.optDouble("enlem"), it.optDouble("boylam")) }?.takeIf { d -> d.all { it.isFinite() } }
        return node.sendEmergency(json, cimAnahtari(json, takip), konum)
    }

    /**
     * The ÇİM to seal this call to as well: the one whose area the report's location is in. A follow-up without a
     * location (a correction) goes to the ÇİM of the call before it. Call under the node lock.
     */
    private fun cimAnahtari(json: String, takip: Boolean = false): ByteArray? {
        val k = runCatching { JSONObject(json).optJSONObject("konum") }.getOrNull()
            ?: return if (takip) sonCim else null
        return Node.cimBul(node.cimler, k.optDouble("enlem"), k.optDouble("boylam"))?.pub.also { sonCim = it }
    }

    private fun setKurum(code: String) {
        val k = Kurum.parse(code, ayar) ?: return show("ERROR kurum kodu geçersiz ya da yetkili makamca onaylanmamış")
        profile.kurum = k.code
        buildNode()
        show("KURUM ${k.url} ad=${k.ad}")
    }

    /**
     * `form`: "tur|kisi|ozel1,ozel2|metin" from the emergency screen; `tur` may be empty when only text was written.
     * Then it goes as "another emergency" and people at the authority read the text. Location is added here, if permitted.
     */
    private fun emergency(form: String, tekrar: Boolean = false) {
        val p = form.split("|", limit = 4)
        if (p.size < 4 || (p[0] !in Cagri.TURLER && p[3].isBlank())) return hata("Çağrının türü ya da metni gerekli.")
        if (kurum == null) return hata("Bu sürümde çağrıların gideceği kurum tanımlı değil.")
        // the same form again within a few seconds is a second tap, not a new call. A different one always goes: "I am
        // safe" tapped by mistake must never swallow the call for help made right after it, nor the other way round
        if (form == sonForm && SystemClock.elapsedRealtime() - sonCagri < 10_000) {
            show("ACIL_ZATEN id=- saat=${saat()}")
            if (profile.bekleyenForm == null) KairoMesh.guncelle { it.copy(hazirlaniyor = false) } // else the first tap is still being prepared
            return KairoMesh.olay(Olay.CAGRI_ZATEN_YOLDA, "Çağrınız zaten yolda; tekrar göndermeniz gerekmez.")
        }
        sonForm = form
        sonCagri = SystemClock.elapsedRealtime()
        KairoMesh.guncelle { it.copy(hazirlaniyor = true) }
        if (!tekrar) { profile.bekleyenForm = form; profile.formTekrarlandi = false }
        // a fresh GPS fix and the proof of work take a moment: off the main thread, then queued
        // under the node lock
        isler.execute {
            try {
                show("KONUM_ALINIYOR")
                val loc = konum()
                val secilen = p[0].takeIf { it in Cagri.TURLER }
                val kisi = p[1].toIntOrNull()
                val ozel = p[2].split(",").filter { it in Cagri.OZEL }
                val secim = JSONObject().apply { secilen?.let { put("tur", it) }; kisi?.let { put("kisi", it) }; put("ozel", JSONArray(ozel)) }
                val tur = secilen ?: "yardim"
                val json = Cagri.rapor(tur, kisi, ozel.toSet(), p[3], loc?.latitude, loc?.longitude, loc?.accuracy, loc?.time ?: System.currentTimeMillis(),
                    secim = secim, cihaz = cihaz())
                // "I am safe" (or a new call) replaces the pending call: kept, so a mistaken tap can be undone
                val onceki = profile.bekleyenAcil.takeIf { tur == "guvende" }
                // all in one lock: with internet the receipt may come within milliseconds, and it must find this call
                val id = synchronized(this) {
                    acil(json).also { id ->
                        kaydet(hemen = true)
                        profile.oncekiAcil = onceki
                        profile.bekleyenAcil = json // on disk before the screen says it was sent
                        profile.bekleyenZaman = System.currentTimeMillis()
                        cagriYaz { SonCagri(tur, kisi, System.currentTimeMillis(), listOf(id), if (loc != null) "var" else if (konumIzni()) "aranıyor" else "izin yok") }
                    }
                }
                if (profile.bekleyenForm == form) profile.bekleyenForm = null // else the next one, waiting its turn
                if (tur != "guvende") konumTakip(loc) // someone safe is not searched for
                show("ACIL_GONDERILDI id=$id tur=$tur konum=${if (loc != null) "var" else "yok"} saat=${saat()}" +
                    (if (!transport.acik) " bluetooth=kapali" else "") + (if (onceki != null) " onceki=var" else ""))
                if (profile.bekleyenForm == null) KairoMesh.guncelle { it.copy(hazirlaniyor = false) }
                KairoMesh.olay(Olay.CAGRI_GONDERILDI, "Çağrınız yola çıktı")
            } catch (e: Throwable) { // the next tap is a new try
                if (profile.bekleyenForm == form) profile.bekleyenForm = null
                sonForm = ""
                hata("Çağrı gönderilemedi: ${e.message}")
            }
        }
    }

    /** Undoes a correction or "I am safe": the call it replaced is pending again and goes out once more at once. */
    private fun geriAl() {
        val onceki = profile.oncekiAcil ?: return KairoMesh.guncelle { it.copy(geriAlinabilir = false) } // older than a day
        profile.oncekiAcil = null
        profile.bekleyenAcil = onceki
        yenidenGonder("GERI_ALINDI")
    }

    /** The last form sent and when (elapsed time: the phone's clock may be set back). */
    @Volatile private var sonForm = ""
    @Volatile private var sonCagri = 0L

    /** The caller sent a call by mistake, or no longer needs help: a correction for the earlier call [ref]. */
    private fun duzelt(ref: String) {
        if (kurum == null) return hata("Bu sürümde çağrıların gideceği kurum tanımlı değil.")
        main.post { konumTakipBitir() } // no help needed: the location is no longer looked for or sent
        isler.execute {
            try {
                val onceki = profile.bekleyenAcil
                val id = synchronized(this) {
                    val d = Cagri.duzeltme(ref, System.currentTimeMillis())
                    acil(d, takip = true).also { id ->
                        kaydet(hemen = true)
                        profile.oncekiAcil = onceki
                        profile.bekleyenAcil = null // the earlier call is no longer resent (unless the correction is undone)
                        cagriYaz { it?.copy(iptal = id, aldi = 0) }
                    }
                }
                show("DUZELTME_GONDERILDI id=$id ref=$ref saat=${saat()}" + if (onceki != null) " onceki=var" else "")
            } catch (e: RuntimeException) { hata("Düzeltme gönderilemedi: ${e.message}") }
        }
    }

    private fun konumIzni() = KairoMesh.konumIzniVar(this)

    /** The sending phone, for the dispatcher: model, system, app version, battery. */
    private fun cihaz() = JSONObject().apply {
        put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim()); put("sistem", "Android ${Build.VERSION.RELEASE}")
        put("uygulama", ayar.surum)
        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            put("pil", 100 * it.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
            put("sarj", it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
        }
    }

    /**
     * A call must never stay without a location. If it went with none, an old one or a coarse one, the phone keeps
     * listening to GPS for a few minutes and sends the first good fix as a follow-up the dashboard shows with the call.
     */
    private var konumDinleyici: android.location.LocationListener? = null

    private fun konumTakipBitir() {
        getSystemService(LocationManager::class.java).removeUpdates(konumDinleyici ?: return)
        konumDinleyici = null
        runCatching { startForeground(BILDIRIM, bildirim(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }
    }

    private fun konumTakip(ilk: Location?) {
        if (!konumIzni()) { show("KONUM_IZNI_YOK"); return KairoMesh.olay(Olay.KONUM_IZNI_YOK, "Konum izni kapalı: kurtarıcılar yerinizi bilemez.") }
        if (ilk == null) show("KONUM_YOK")
        val taze = ilk != null && System.currentTimeMillis() - ilk.time < 60_000 && ilk.hasAccuracy()
        if (taze && ilk!!.accuracy <= 50f) return
        // decided now, not when a fix arrives: only a clearly more precise fix is worth a follow-up (the same
        // network fix again and again was sent as "updates")
        val esik = if (taze) ilk!!.accuracy * 0.7f else Float.MAX_VALUE
        val lm = getSystemService(LocationManager::class.java)
        konumDinleyici?.let { lm.removeUpdates(it) } // a new call replaces the previous follow-up
        // a location service for these minutes: without it, locking the screen stops the updates. Started while the
        // caller is on the screen (the while-in-use permission allows it then); refused, the search goes on as far
        // as Android lets it.
        runCatching { startForeground(BILDIRIM, bildirim(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) }
        val bitti = { runCatching { startForeground(BILDIRIM, bildirim(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) } }
        val dinleyici = object : android.location.LocationListener {
            override fun onLocationChanged(l: Location) {
                if (!l.hasAccuracy() || l.accuracy >= esik) return
                lm.removeUpdates(this)
                konumDinleyici = null
                bitti()
                Thread {
                    try {
                        synchronized(this@MeshService) {
                            val g = Cagri.konumGuncel(l.latitude, l.longitude, l.accuracy, l.time)
                            acil(g)
                        }
                        cagriYaz { it?.copy(konum = "var") }
                        show("KONUM_GUNCELLENDI saat=${saat()}")
                    } catch (e: RuntimeException) { show("ERROR konum güncellemesi gönderilemedi: ${e.message}") }
                }.start()
            }
        }
        try {
            for (s in listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER))
                if (runCatching { lm.isProviderEnabled(s) }.getOrDefault(false)) lm.requestLocationUpdates(s, 2000L, 0f, dinleyici, main.looper)
            konumDinleyici = dinleyici
            main.postDelayed({ lm.removeUpdates(dinleyici); if (konumDinleyici === dinleyici) { konumDinleyici = null; bitti() } }, KONUM_TAKIP_MS)
        } catch (e: SecurityException) { bitti(); show("KONUM_IZNI_YOK") }
    }

    /**
     * A fresh fix when one comes within [KONUM_MS] (GPS works without a network; under rubble it may not come at all),
     * otherwise the freshest last known fix from any provider. Blocks: call off the main thread.
     */
    private fun konum(): Location? {
        if (!konumIzni()) return null
        val lm = getSystemService(LocationManager::class.java)
        val son = try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        } catch (e: SecurityException) { null }
        if (son != null && System.currentTimeMillis() - son.time < 60_000) return son
        val saglayici = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
            ?: return son
        val bekle = java.util.concurrent.CountDownLatch(1)
        var taze: Location? = null
        val iptal = android.os.CancellationSignal()
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(saglayici, iptal, mainExecutor) { taze = it; bekle.countDown() }
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(saglayici, { taze = it; bekle.countDown() }, main.looper)
            bekle.await(KONUM_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: SecurityException) { return son } finally { iptal.cancel() }
        return taze ?: son
    }

    private var lastTick = 0L
    private var sonAg = ""

    private val ticker = object : Runnable {
        override fun run() {
            lastTick = SystemClock.elapsedRealtime()
            val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.let { 100 * it.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100) } ?: 100
            val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val power = getSystemService(PowerManager::class.java)
            // Carrying for others is a favour: it stops when the owner needs the battery, and resumes on the charger.
            // a field kit runs on mains or solar power and exists to carry: it never stops
            val relay = kit != null || charging || (!power.isPowerSaveMode && level >= LOW_BATTERY)
            // fastest discovery only while someone is looking at the screen and the battery can afford it: under
            // rubble the caller's phone must last for hours
            transport.setLowPower(!charging && (!power.isInteractive || !relay || level < 50))
            val (carrying, duyulan) = synchronized(this@MeshService) { node.relay = relay; node.tick(); kaydet(); duyurulariGoster(); node.carrying to node.yakin() }
            transport.temizle()
            // a time in the future: the clock was set back, and waiting for it to catch up could take days
            if (kurum != null && profile.bekleyenAcil != null && System.currentTimeMillis() - profile.bekleyenZaman !in 0..YENIDEN_MS) yenidenGonder()
            kit?.let { if (it.bitis <= simdi()) kitKapat("KIT_SURESI_DOLDU") }
            if (carrying > 0 || profile.bekleyenAcil != null) uyandir()
            val peers = transport.peerCount
            // phones heard (their HELLO) or connected to, whichever is more: a phone we write to that has not yet
            // connected back to us is still a carrier in reach
            val yakin = maxOf(duyulan, peers)
            // HELLOs only matter to phones in range, and only often while there is mail to offer them
            val next = if (peers > 0 && carrying > 0) BUSY_MS else IDLE_MS
            val net = online()
            Log.i(BleTransport.TAG, "STATUS peers=$peers carrying=$carrying relay=$relay battery=$level online=$net next=${next / 1000}s")
            // before Android 12 the system finds no nearby phone while the location switch is off
            val konumGerek = Build.VERSION.SDK_INT < 31 && !getSystemService(LocationManager::class.java).isLocationEnabled
            val ag = "AG yakin=$yakin internet=$net bluetooth=${transport.acik}" + if (konumGerek) " konum=kapali" else ""
            if (ag != sonAg) { sonAg = ag; show(ag) } // logged only when it changes
            KairoMesh.guncelle { it.copy(internet = net, yakin = yakin, bluetoothAcik = transport.acik || !bluetoothBasladi, konumAcik = !konumGerek) }
            main.postDelayed(this, next)
        }
    }

    private var sonAlarm = 0L

    /**
     * With the screen off the CPU sleeps and this service's timer stops with it: while there is a call to carry or
     * resend, an alarm that fires even in Doze (at most every ~9 minutes there) wakes it for a round. Inexact, so it
     * needs no special permission.
     */
    private fun uyandir() {
        if (sonAlarm != 0L && SystemClock.elapsedRealtime() - sonAlarm < 5 * 60_000L) return
        sonAlarm = SystemClock.elapsedRealtime()
        getSystemService(android.app.AlarmManager::class.java).setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + UYANMA_MS, uyanma())
    }

    private fun uyanma() = android.app.PendingIntent.getService(this, 7, Intent(this, MeshService::class.java).putExtra("uyan", 1),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)

    /** Changes what the screen shows about the caller's call, on disk first. */
    private fun cagriYaz(f: (SonCagri?) -> SonCagri?) {
        synchronized(cagriKilidi) {
            val eski = profile.cagri
            val yeni = f(eski)
            if (yeni == eski) return
            profile.cagri = yeni
            val geri = profile.oncekiAcil != null
            KairoMesh.guncelle { it.copy(cagri = yeni, geriAlinabilir = geri) }
        }
    }
    private val cagriKilidi = Any()

    // --- the sound signal: rescuers hear a person they cannot see. In the service, so it goes on with the screen off. ---

    private var ton: ToneGenerator? = null
    private var sirenBasi = 0L
    private var sirenSonu = 0L
    private var eskiSes = -1
    private val sirenKilidi by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kairo:siren").apply { setReferenceCounted(false) } }
    private val sirenAdimi = object : Runnable {
        override fun run() {
            val t = SystemClock.elapsedRealtime()
            if (t >= sirenSonu) return sirenKapat()
            // rung by the authority: half a minute on, half a minute off, so the team can listen for an answer in between
            if (sirenSonu == Long.MAX_VALUE || (t - sirenBasi) % 60_000 < 30_000) ton?.startTone(ToneGenerator.TONE_CDMA_HIGH_L, 700)
            main.postDelayed(this, 1600)
        }
    }

    /** [sure]: milliseconds, or Long.MAX_VALUE until the caller stops it (the authority never shortens that one). */
    @android.annotation.SuppressLint("WakelockTimeout") // the caller's own signal lasts until they stop it
    private fun sirenAc(sure: Long) {
        if (ton != null && sirenSonu == Long.MAX_VALUE) return
        val ses = getSystemService(AudioManager::class.java)
        if (ton == null) {
            ton = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME) }.getOrNull() ?: return hata("Ses çalınamadı.")
            eskiSes = ses.getStreamVolume(AudioManager.STREAM_ALARM)
            runCatching { ses.setStreamVolume(AudioManager.STREAM_ALARM, ses.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        }
        sirenBasi = SystemClock.elapsedRealtime()
        sirenSonu = if (sure == Long.MAX_VALUE) sure else sirenBasi + sure
        if (sure == Long.MAX_VALUE) sirenKilidi.acquire() else sirenKilidi.acquire(sure + 5000)
        main.removeCallbacks(sirenAdimi)
        sirenAdimi.run()
        KairoMesh.guncelle { it.copy(sesCaliyor = true) }
    }

    private fun sirenKapat() {
        main.removeCallbacks(sirenAdimi)
        ton?.release() ?: return
        ton = null
        runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, eskiSes, 0) }
        if (sirenKilidi.isHeld) sirenKilidi.release()
        KairoMesh.guncelle { it.copy(sesCaliyor = false) }
    }

    private fun saat() = SimpleDateFormat("HH:mm", Locale.forLanguageTag("tr")).format(Date())

    /** The log the emulator and field tests read (docs/12); the public build has none (gunluksuz.pro). */
    private fun show(line: String) { Log.i(BleTransport.TAG, line) }

    /** Something the user asked for did not happen: the screen says so. */
    private fun hata(metin: String) {
        show("ERROR $metin")
        KairoMesh.guncelle { it.copy(hazirlaniyor = false) }
        KairoMesh.olay(Olay.HATA, metin)
    }

    companion object {
        private const val CHANNEL = "kairomesh"
        private const val UYARI = "kairomesh-uyari"
        private const val BILDIRIM = 0x4B41 // a number the host app is unlikely to use for its own notifications
        private const val SES_TAZE_MS = 30 * 60_000L // the authority's request to ring is obeyed only this fresh
        private const val SES_SURE_MS = 5 * 60_000L
        private const val YENIDEN_MS = 6 * 3600_000L // well inside the mesh's one-day envelope lifetime
        private const val KONUM_MS = 6_000L // under rubble GPS rarely answers: never hold a call long for it
        private const val BUSY_MS = 2000L
        private const val IDLE_MS = 10_000L
        private const val LOW_BATTERY = 10 // percent: below this the phone carries only its own mail
        private const val KONUM_TAKIP_MS = 5 * 60_000L
        private const val UYANMA_MS = 10 * 60_000L
        val KIT_BITTI = mapOf(
            "KIT_KAPALI" to "Kit modu kapatıldı.",
            "KIT_IPTAL" to "AFAD bu kit kodunu iptal etti: telefon artık saha kiti değil.",
            "KIT_SURESI_DOLDU" to "Kit kodunun süresi doldu: telefon artık saha kiti değil. Yeni kod için AFAD'a başvurun. Telefonun tarih ve saati yanlışsa önce onu düzeltin.",
            "KIT_ESKI" to "Kit kodu eski biçimde (süresiz) ve artık geçmiyor: AFAD'dan yeni kod isteyin.",
            "KIT_GECERSIZ" to "Kit kodu bu kurumun değil ya da bozuk: telefon artık saha kiti değil.",
        )
    }
}
