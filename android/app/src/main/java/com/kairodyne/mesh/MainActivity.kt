package com.kairodyne.mesh

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * KairoMesh's screen, for someone hurt, in the dark, in panic (docs/08-acil-ekran.md). One question or one state at a
 * time, and one large button that never scrolls away:
 *  - no call yet: "Ne oldu?", the details once something is chosen, and "Çağrıyı gönder" with exactly what will be sent
 *    written over it; five seconds with a large CANCEL, so a stray tap sends nothing;
 *  - a call on its way: which of the four steps it has reached (SonCagri), what the authority says, and the sound
 *    signal for rescuers; withdrawing it or making another call are small, below.
 * What is wrong with the phone (Bluetooth or location off, a permission refused) is one card on top with its fix.
 * Everything is drawn from KairoMesh's [Durum], so a restart shows the same screen. This app uses the library exactly as
 * any host app would: only its public API.
 *
 * In debuggable builds only (never in the demo or release build handed out), test automation drives the same actions through intent extras:
 *   adb shell am start -n com.kairodyne.mesh/.MainActivity --es add "bora=<pairing code>"
 *   adb shell am start -n com.kairodyne.mesh/.MainActivity --es send "bora=hello"
 *   adb shell am start -n com.kairodyne.mesh/.MainActivity --es kurum "<authority code>"
 *   adb shell am start -n com.kairodyne.mesh/.MainActivity --es acil "enkaz|3|bebek|antakya ürgenpaşa mh"
 * and reads the "Kairo" log tag: READY, PAIRED, QUEUED, RECV, KURUM, ACIL_GONDERILDI, ACIL_ULASTI, DUYURU, STATUS.
 */
class MainActivity : Activity(), Dinleyici {
    private var d = Durum()
    private val ana = Handler(Looper.getMainLooper())

    // the form
    private var secilenTur: String? = null
    private var kisi: Int? = null
    private val ozel = linkedSetOf<String>()
    /** The form is open although a call is on its way ("Başka bir çağrı yap"). */
    private var formAcik = false
    private var hata: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // no other app may draw over this screen: a fake button on top could send, or silently cancel, a call
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // under rubble the screen must not go dark
        buildUi()
        KairoMesh.dinle(this, this)
        state?.let(::geriYukle)
        ciz()
        KairoMesh.otomasyon(this, intent?.extras)
        requestPermissionsOnce()
    }

    // Activity recreated (font size, language): the form and a running countdown carry on where they were
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("tur", secilenTur); out.putInt("kisi", kisi ?: -1); out.putStringArrayList("ozel", ArrayList(ozel))
        out.putString("metin", metin.text.toString()); out.putInt("kalan", if (geriSayim.visibility == View.VISIBLE) kalan else -1)
        out.putLong("an", android.os.SystemClock.elapsedRealtime()); out.putBoolean("form", formAcik)
    }

    private fun geriYukle(b: Bundle) {
        secilenTur = b.getString("tur"); kisi = b.getInt("kisi", -1).takeIf { it >= 0 }
        ozel.clear(); ozel += b.getStringArrayList("ozel") ?: emptyList<String>()
        metin.setText(b.getString("metin") ?: "")
        formAcik = b.getBoolean("form")
        // a countdown resumes only if the screen came back at once (font size, language); after the app was killed
        // and reopened much later the form stays filled in and nothing goes out by itself
        if (android.os.SystemClock.elapsedRealtime() - b.getLong("an", 0) < 30_000) b.getInt("kalan", -1).takeIf { it >= 0 }?.let(::geriSay)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        KairoMesh.otomasyon(this, intent.extras)
    }

    private var arkaPlan = 0L

    override fun onStop() { super.onStop(); arkaPlan = System.currentTimeMillis() }

    override fun onStart() {
        super.onStart()
        // back after a while: nothing left selected from before (a short switch keeps a half-written call)
        if (arkaPlan != 0L && System.currentTimeMillis() - arkaPlan > 120_000 && geriSayim.visibility != View.VISIBLE) { formAcik = false; formuTemizle() }
    }

    private fun formuTemizle() {
        secilenTur = null; kisi = null; ozel.clear(); metin.setText("")
        ciz()
    }

    override fun onDestroy() {
        KairoMesh.birak(this)
        ana.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // --- what KairoMesh says ----------------------------------------------------------------------------------------

    override fun durum(d: Durum) {
        if (this.d.bluetoothAcik && !d.bluetoothAcik) bluetoothIste()
        this.d = d
        ciz()
    }

    override fun olay(o: Olay, metin: String) {
        when (o) {
            Olay.CAGRI_GONDERILDI -> { formAcik = false; formuTemizle(); ekranBirAzDahaAcik() }
            Olay.CAGRI_ZATEN_YOLDA -> { formAcik = false; kisaBilgi(metin); ciz() }
            Olay.KONUM_IZNI_YOK -> requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 2)
            Olay.KIT_BITTI -> kisaBilgi(metin)
            Olay.HATA -> { hata = metin; ciz() } // on the card; the form is still filled in
            Olay.KURUM_ALDI, Olay.KURUM_YANITI -> {} // on the call page
        }
    }

    /** The call page is shown while a call is on its way, unless the caller is writing another one. */
    private fun cagri() = d.cagri?.takeIf { it.gecerli() }

    /** Draws everything from the state: what is shown is always what is so, and what will be sent. */
    private fun ciz() {
        val c = cagri()
        val cagriSayfasi = d.hazirlaniyor || (c != null && !formAcik)
        form.visibility = if (cagriSayfasi) View.GONE else View.VISIBLE
        sayfa.visibility = if (cagriSayfasi) View.VISIBLE else View.GONE
        agCiz(); uyariCiz(); altCiz()
        if (cagriSayfasi) durumCiz(if (d.hazirlaniyor) null else c) else formCiz(c)
        guvende.visibility = if (cagriSayfasi && (c == null || c.tur == "guvende" || c.iptal.isNotEmpty())) View.GONE else View.VISIBLE
        sinyal.text = if (d.sesCaliyor) "■ Sesi durdur" else "♪ Sesli sinyal"
        sinyal.visibility = if (cagriSayfasi && anaIs == Is.SINYAL) View.GONE else View.VISIBLE
        val ustu = guvende.visibility == View.VISIBLE || sinyal.visibility == View.VISIBLE
        yanSira.visibility = if (ustu) View.VISIBLE else View.GONE
        // the gap is between the two: one alone is as wide as the other buttons
        sinyal.layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (guvende.visibility == View.VISIBLE) marginStart = dp(8) }
    }

    private fun altCiz() {
        val kit = d.kit
        kurumSatiri.text = if (kit != null) "SAHA KİTİ: ${kit.ad} · ${tarih(kit.bitis)} tarihine kadar. Bu cihaz çevredeki bütün çağrıları toplar" +
            (if (kit.yerelMerkez) " ve Çağrı İşlem Merkezi'ne iletir." else ".") else d.kurum?.let { "Çağrılar şu kuruma gider: $it" } ?: ""
        kurumSatiri.visibility = if (kurumSatiri.text.isEmpty()) View.GONE else View.VISIBLE
        duyurular.text = d.duyurular.joinToString("\n\n") { "${it.metin}\n${tarih(it.zaman)}" }
        duyuruKart.visibility = if (d.duyurular.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun agCiz() {
        val (yazi, renk) = when {
            d.internet -> "İnternet var" to YESIL
            !d.bluetoothAcik -> "Bluetooth kapalı" to KIRMIZI
            !d.konumAcik -> "Konum kapalı" to KIRMIZI
            d.yakin > 0 -> "Yakında ${d.yakin} telefon" to YESIL
            else -> "Yakında telefon yok" to AMBER
        }
        agSatiri.text = "● $yazi"
        agSatiri.setTextColor(renk)
        agSatiri.background = kutu(Color.argb(28, Color.red(renk), Color.green(renk), Color.blue(renk)), Color.TRANSPARENT, 99, 0f)
    }

    /** One card for the most important thing wrong, with the one tap that fixes it. */
    private fun uyariCiz() {
        val h = hata
        val uygulamaAyari = { ayar(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uygulama = true) }
        uyari.visibility = View.VISIBLE
        fun goster(yazi: String, dugme: String? = null, coz: () -> Unit = {}) {
            uyariYazi.text = yazi
            uyariDugme.text = dugme ?: ""; uyariDugme.visibility = if (dugme == null) View.GONE else View.VISIBLE
            uyariDugme.setOnClickListener { coz() }
        }
        when {
            d.kurum == null -> goster("Bu sürümde çağrıların gideceği kurum tanımlı değil: çağrı gönderilemez.")
            h != null -> goster(h, "Tamam") { hata = null; ciz() }
            !granted() && !ilkAcilis -> goster("“${if (Build.VERSION.SDK_INT >= 31) "Yakındaki cihazlar" else "Konum"}” izni kapalı: internet yokken çağrınız başka telefonlara geçemez.", "İzni aç", uygulamaAyari)
            !d.bluetoothAcik -> goster("Bluetooth kapalı: internet yokken çağrınız başka telefonlara geçemez.", "Bluetooth'u aç") { bluetoothSoruldu = false; bluetoothIste() }
            !d.konumAcik -> goster("Telefonun konumu kapalı: yakındaki telefonlar bulunamaz.", "Konumu aç") { ayar(Settings.ACTION_LOCATION_SOURCE_SETTINGS) }
            !konumIzni() && !ilkAcilis -> goster("Konum izni kapalı: kurtarıcılar yerinizi bilemez.", "İzni aç", uygulamaAyari)
            else -> uyari.visibility = View.GONE
        }
    }

    private fun ayar(eylem: String, uygulama: Boolean = false) {
        runCatching { startActivity(Intent(eylem).apply { if (uygulama) data = android.net.Uri.fromParts("package", packageName, null) }) }
    }

    // --- the call page ------------------------------------------------------------------------------------------------

    private enum class Is { GONDER, SINYAL, GERI_AL, YENI }
    private var anaIs = Is.GONDER

    /** [c] null: the call is being prepared. */
    private fun durumCiz(c: SonCagri?) {
        val guvende = c?.tur == "guvende"
        val geriCekildi = c?.iptal?.isNotEmpty() == true
        val adim = c?.adim ?: 0
        val (baslik, alt) = when {
            c == null -> "Çağrı hazırlanıyor" to "Konumunuz alınıyor, en çok 6 saniye sürer."
            geriCekildi -> "Çağrınızı geri çektiniz" to if (c.aldi > 0) "Kurum yardım gerekmediğini biliyor." else "Kuruma bildiriliyor."
            guvende -> if (c.aldi > 0) "Kurum güvende olduğunuzu biliyor" to "Yeni bir durum olursa buradan çağrı yapın." else "Güvende olduğunuz bildiriliyor" to yolda()
            adim == 3 -> "Ekip sizi arıyor" to c.asamaMetin
            adim == 2 -> "Ekip yola çıktı" to c.asamaMetin
            adim == 1 -> "Kurum çağrınızı aldı" to c.asamaMetin.ifEmpty { "Yardım ekipleri bilgilendirildi. Mümkünse yerinizde kalın." }
            else -> (if (d.internet) "Çağrınız kuruma gönderiliyor" else if (d.yakin > 0 && d.bluetoothAcik) "Çağrınız telefondan telefona taşınıyor" else "Çağrınız telefonunuzda bekliyor") to yolda()
        }
        durumBaslik.text = baslik
        durumAlt.text = alt
        val basamaklar = c != null && !guvende && !geriCekildi
        adimSatiri.visibility = if (basamaklar) View.VISIBLE else View.GONE
        adimSatiri.contentDescription = "Adım ${adim + 1} / 4: ${ADIMLAR[adim]}"
        adimlar.forEachIndexed { i, (cizgi, yazi) ->
            cizgi.background = kutu(if (i > adim) CIZGI else if (adim == 0) AMBER else YESIL, 0, 99, 0f)
            yazi.setTextColor(if (i == adim) METIN else IKINCIL); yazi.typeface = if (i == adim) AGIR else NORMAL
        }
        durumEk.text = c?.let { listOfNotNull(Cagri.TURLER[it.tur], it.kisi?.let { n -> "$n kişi" }, saat(it.zaman),
            when (it.konum) { "var" -> "konum eklendi"; "izin yok" -> "konumsuz"; else -> "konum aranıyor" }.takeIf { _ -> basamaklar }).joinToString(" · ") } ?: ""
        durumEk.visibility = if (basamaklar) View.VISIBLE else View.GONE

        mesajlar.removeAllViews()
        for ((t, m) in (c?.mesajlar ?: emptyList()).asReversed()) mesajlar.addView(kart().apply {
            addView(yazi("Kurumdan · ${saat(t)}", 14f, IKINCIL, true)); addView(yazi(m, 19f, METIN, true), yer(4))
        }, yer(12))
        duzeltDugme.visibility = if (basamaklar) View.VISIBLE else View.GONE
        yeniDugme.visibility = if (c != null) View.VISIBLE else View.GONE

        gonderOzet.visibility = View.GONE
        when {
            basamaklar || c == null -> anaDugme(Is.SINYAL, if (d.sesCaliyor) "■ Sesi durdur" else "♪ Sesli sinyal çal", KOYU, Color.WHITE)
            d.geriAlinabilir -> anaDugme(Is.GERI_AL, "Geri al · hâlâ yardım gerekiyor", KIRMIZI, Color.WHITE)
            else -> { anaDugme(Is.YENI, "Yeni çağrı yap", KIRMIZI, Color.WHITE); yeniDugme.visibility = View.GONE }
        }
    }

    /** What happens to a call that has not reached the authority yet. */
    private fun yolda() = when {
        d.internet -> "İnternet var. Kurum alınca burada görürsünüz."
        !d.bluetoothAcik -> "Bluetooth kapalı ve internet yok. Biri açılınca kendiliğinden gider."
        d.yakin > 0 -> "Yakında ${d.yakin} telefon var. İnternete ilk ulaşan kuruma iletir; siz bir şey yapmayın."
        else -> "Yakında telefon ve internet yok. Biri yaklaşınca ya da internet gelince kendiliğinden gider; uygulamayı kapatmayın."
    }

    // --- the form -----------------------------------------------------------------------------------------------------

    /** Rescue situations in red; shelter, food and water requests in amber (both urgent, two kinds). */
    private fun turRengi(k: String) = if (k in Cagri.IHTIYAC) AMBER else KIRMIZI

    private fun turSec(anahtar: String) {
        // tapping the selected situation again clears it: a mistaken tap is undone where it happened
        secilenTur = if (secilenTur == anahtar) null else anahtar
        ciz()
        turDugmeleri[anahtar]?.let { sic(it.kutu); it.kutu.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
    }

    private fun formCiz(c: SonCagri?) {
        for ((k, d) in turDugmeleri) {
            val secili = k == secilenTur
            // tinted when idle, filled and lifted when selected
            val r = turRengi(k)
            val z = if (k in Cagri.IHTIYAC) AMBER_ZEMIN else KIRMIZI_ZEMIN
            d.kutu.background = dalga(if (secili) kutu(r, r, 18) else kutu(z, z, 18), 18, koyu = secili)
            d.kutu.elevation = if (secili) dp(4).toFloat() else 0f
            d.kutu.outlineSpotShadowColor = r
            d.kutu.isSelected = secili
            durumSoyle(d.kutu, secili)
            d.baslik.setTextColor(if (secili) Color.WHITE else r)
            d.alt.setTextColor(if (secili) Color.argb(235, 255, 255, 255) else IKINCIL)
            d.alt.text = if (secili) "✓ Seçildi. Kaldırmak için yine dokunun." else Cagri.ALT_YAZI[k] ?: ""
        }
        for ((k, b) in ozelDugmeleri) {
            val secili = k in ozel
            b.background = dalga(if (secili) kutu(KIRMIZI_ZEMIN, KIRMIZI, 99, 1.5f) else kutu(GRI_DOLGU, GRI_DOLGU, 99), 99)
            b.setTextColor(if (secili) KIRMIZI else METIN)
            b.text = (if (secili) "✓ " else "") + Cagri.OZEL[k]
            durumSoyle(b, secili)
        }
        val yazili = metin.text.isNotBlank()
        val hazir = secilenTur != null || yazili
        // the details are asked only once there is a call to add them to
        ayrinti.visibility = if (hazir) View.VISIBLE else View.GONE
        kisiYazi.text = kisi?.toString() ?: "?"
        donDugme.visibility = if (c != null) View.VISIBLE else View.GONE
        // exactly what will go, in one line over the button that sends it
        gonderOzet.visibility = if (hazir) View.VISIBLE else View.GONE
        gonderOzet.text = listOfNotNull(secilenTur?.let { Cagri.TURLER[it] } ?: "Yazdığınız mesaj", kisi?.let { "$it kişi" },
            ozel.takeIf { it.isNotEmpty() }?.joinToString(", ") { Cagri.OZEL[it]!!.lowercase(TR) }, "yazınız".takeIf { yazili && secilenTur != null },
            "konumunuz".takeIf { konumIzni() }).joinToString(" · ")
        if (hazir) anaDugme(Is.GONDER, "Çağrıyı gönder", KIRMIZI, Color.WHITE) else anaDugme(Is.GONDER, "Önce durumunuzu seçin", CIZGI, METIN)
    }

    /** Read out with the button's name (Android 11+; before it the ✓ in the text says it). */
    private fun durumSoyle(v: View, secili: Boolean) { if (Build.VERSION.SDK_INT >= 30) v.stateDescription = if (secili) "seçili" else "seçili değil" }

    private fun anaDugme(is_: Is, yazi: String, zemin: Int, renk: Int) {
        anaIs = is_
        anaButon.text = yazi; anaButon.setTextColor(renk)
        anaButon.background = dalga(kutu(zemin, zemin, 20), 20, koyu = renk == Color.WHITE)
    }

    private fun anaBas() {
        anaButon.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        when (anaIs) {
            Is.GONDER -> gonderBas()
            Is.SINYAL -> sinyalBas()
            Is.GERI_AL -> KairoMesh.geriAl(this)
            Is.YENI -> { formAcik = true; ciz(); kaydir.scrollTo(0, 0) }
        }
    }

    private fun sinyalBas() = KairoMesh.sesliSinyal(this, !d.sesCaliyor)

    private fun gonderBas() {
        if (secilenTur == null && metin.text.isBlank()) {
            kaydir.smoothScrollTo(0, 0)
            return kisaBilgi("Önce durumunuzu seçin ya da kısaca yazın.")
        }
        if (d.kurum == null) return // the card on top says why
        geriSay(5) // a stray tap must not send a call: five seconds with a large CANCEL, then it goes by itself
    }

    private var kalan = 5
    private var geriSayimAdimi: Runnable? = null

    private fun geriSay(saniye: Int) {
        geriSayimAdimi?.let(ana::removeCallbacks) // cancel and send again within a second: one countdown, not two
        if (geriSayim.visibility != View.VISIBLE && hareket) { geriSayim.alpha = 0f; geriSayim.animate().alpha(1f).setDuration(180).start() }
        geriSayim.visibility = View.VISIBLE
        kalan = saniye
        val adim = object : Runnable {
            override fun run() {
                if (geriSayim.visibility != View.VISIBLE) return
                if (kalan == 0) { gonder(); return }
                geriSayimSayi.text = "$kalan"; sic(geriSayimSayi)
                geriSayimYazi.text = "Çağrı $kalan saniye içinde\ngönderilecek"
                kalan--
                ana.postDelayed(this, 1000)
            }
        }
        geriSayimAdimi = adim
        adim.run()
    }

    private fun gonder() { // no situation chosen: the phone reads it from the text
        geriSayim.visibility = View.GONE
        hata = null
        KairoMesh.cagriGonder(this, secilenTur, kisi, ozel.toSet(), metin.text.toString())
        kaydir.scrollTo(0, 0)
    }

    // --- field kit (AFAD technicians) -----------------------------------------------------------------------------------

    /** Paste the kit code from the AFAD panel, or turn kit mode off. */
    private fun kitSor() {
        val giris = EditText(this).apply { hint = "KAIROKIT2;…"; setSingleLine(false); minLines = 3 }
        val b = android.app.AlertDialog.Builder(this).setTitle("Saha kiti kurulumu")
            .setMessage("Yalnız AFAD teknik personeli içindir. AFAD panelinden size verilen kit kodunu yapıştırın." +
                if (d.kit != null) "\n\nBu telefon şu an saha kiti (${tarih(d.kit!!.bitis)} tarihine kadar)." else "")
            .setView(giris)
            .setPositiveButton(if (d.kit != null) "Kodu değiştir" else "Kit yap", null)
            .setNegativeButton("Vazgeç", null)
        // turning off is offered only to a phone that is a kit
        if (d.kit != null) b.setNeutralButton("Kit modunu kapat") { _, _ -> KairoMesh.kitKodu(this, null) }
        val pencere = b.create()
        pencere.setOnShowListener {
            // an empty or obviously wrong paste keeps the dialog open with the reason, instead of closing on nothing
            pencere.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val kod = giris.text.toString().trim()
                when {
                    kod.isEmpty() -> giris.error = "Kit kodu boş. AFAD panelinden aldığınız kodu yapıştırın."
                    !kod.startsWith("KAIROKIT2;") -> giris.error = "Bu bir kit kodu değil ya da eski biçimde. Kod KAIROKIT2; ile başlar."
                    else -> { KairoMesh.kitKodu(this, kod); pencere.dismiss() }
                }
            }
        }
        pencere.show()
    }

    private fun tarih(ms: Long) = java.text.SimpleDateFormat("d MMMM yyyy HH:mm", TR).format(java.util.Date(ms))
    private fun saat(ms: Long) = java.text.SimpleDateFormat("HH:mm", TR).format(java.util.Date(ms))
    private fun kisaBilgi(metin: String) = android.widget.Toast.makeText(this, metin, android.widget.Toast.LENGTH_LONG).show()

    // --- permissions and the service --------------------------------------------------------------------------------

    // This activity is exported, so any installed app can start it with extras; KairoMesh.otomasyon takes them only in a
    // debuggable build ("add" could swap a contact's key).

    private fun granted() = KairoMesh.yakinIzniVar(this)
    private fun konumIzni() = KairoMesh.konumIzniVar(this)

    private fun requestPermissionsOnce() {
        // runs without the Bluetooth permission too: a phone with internet still sends its own call
        KairoMesh.baslat(this)
        if (!granted()) requestPermissions(KairoMesh.izinler.toTypedArray(), 1)
        else ilkAcilis = false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        if (requestCode == 1 && granted()) KairoMesh.baslat(this) // the radio starts now
        ilkAcilis = false
        ciz()
    }

    /** The system's own permission question is still open: no card about it yet. */
    private var ilkAcilis = true

    override fun onResume() {
        super.onResume()
        if (!ilkAcilis && granted()) KairoMesh.baslat(this) // granted in Settings meanwhile: the radio starts
        ciz()
    }

    // Under rubble the screen must not go dark while the caller fills in the call; once it has gone, the battery
    // matters more: two more minutes, then the screen may sleep (the sound signal goes on without it).
    private val ekranKapanabilir = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    private fun ekranBirAzDahaAcik() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ana.removeCallbacks(ekranKapanabilir)
        ana.postDelayed(ekranKapanabilir, 120_000)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (sayfa.visibility == View.VISIBLE) ekranBirAzDahaAcik() else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private var bluetoothSoruldu = false

    /** Asks once per launch to switch Bluetooth on (the system dialog); the card stays as the reminder. */
    @SuppressLint("MissingPermission") // granted() has just checked it
    private fun bluetoothIste() {
        if (bluetoothSoruldu || !granted()) return
        bluetoothSoruldu = true
        runCatching { startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
    }

    // --- layout ------------------------------------------------------------------------------------------------------

    private class TurDugmesi(val kutu: LinearLayout, val baslik: TextView, val alt: TextView)
    private val turDugmeleri = linkedMapOf<String, TurDugmesi>()
    private val ozelDugmeleri = linkedMapOf<String, Button>()
    private val adimlar = mutableListOf<Pair<View, TextView>>()
    private lateinit var kaydir: ScrollView
    private lateinit var kurumSatiri: TextView
    private lateinit var agSatiri: TextView
    private lateinit var uyari: LinearLayout
    private lateinit var uyariYazi: TextView
    private lateinit var uyariDugme: Button
    private lateinit var duyuruKart: LinearLayout
    private lateinit var duyurular: TextView
    private lateinit var form: LinearLayout
    private lateinit var ayrinti: LinearLayout
    private lateinit var kisiYazi: TextView
    private lateinit var metin: EditText
    private lateinit var donDugme: Button
    private lateinit var sayfa: LinearLayout
    private lateinit var durumBaslik: TextView
    private lateinit var durumAlt: TextView
    private lateinit var durumEk: TextView
    private lateinit var adimSatiri: LinearLayout
    private lateinit var mesajlar: LinearLayout
    private lateinit var duzeltDugme: Button
    private lateinit var yeniDugme: Button
    private lateinit var yanSira: LinearLayout
    private lateinit var guvende: Button
    private lateinit var sinyal: Button
    private lateinit var gonderOzet: TextView
    private lateinit var anaButon: Button
    private lateinit var geriSayim: FrameLayout
    private lateinit var geriSayimYazi: TextView
    private lateinit var geriSayimSayi: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // motion follows the system: "remove animations" in accessibility settings turns every move off
    private val hareket get() = ValueAnimator.areAnimatorsEnabled()

    private fun kutu(renk: Int, kenar: Int, r: Int = 12, cizgi: Float = 1f) = GradientDrawable().apply {
        setColor(renk); cornerRadius = dp(r).toFloat(); if (kenar != renk) setStroke((cizgi * resources.displayMetrics.density).toInt(), kenar)
    }

    // the system press highlight, clipped to the rounded shape (also on transparent buttons)
    private fun dalga(icerik: GradientDrawable, r: Int, koyu: Boolean = false) = RippleDrawable(
        ColorStateList.valueOf(if (koyu) Color.argb(70, 255, 255, 255) else Color.argb(30, 14, 26, 34)), icerik, kutu(Color.WHITE, Color.WHITE, r))

    /** Press: a quick squeeze to 96 %, then a spring back on release (Apple's custom-button feel). */
    @SuppressLint("ClickableViewAccessibility")
    private fun basinc(v: View) = v.setOnTouchListener { _, e ->
        if (hareket) when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).setInterpolator(DecelerateInterpolator()).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(OvershootInterpolator(2.2f)).start()
        }
        false // the click itself is handled as usual
    }

    /** A selected item answers once: grows a little and settles (snappy spring). */
    private fun sic(v: View) {
        if (!hareket) return
        v.scaleX = 1.04f; v.scaleY = 1.04f
        v.animate().scaleX(1f).scaleY(1f).setDuration(360).setInterpolator(OvershootInterpolator(3f)).start()
    }

    private fun yazi(t: String, boy: Float, renk: Int = METIN, kalin: Boolean = false) = TextView(this).apply {
        text = t; textSize = boy; setTextColor(renk); typeface = if (kalin) AGIR else NORMAL
        setLineSpacing(0f, 1.15f)
    }

    private fun kart(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16))
        background = kutu(KART, KART, 20) // grouped card: white, no frame, no shadow
    }

    private fun yer(ust: Int = 12) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(ust) }

    // a grid inside a card: the cells' own margins line their edges up with the card's padding
    private fun izgaraYeri(ust: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(ust); leftMargin = -dp(4); rightMargin = -dp(4) }

    private fun dugme(t: String, zemin: Int, yaziRenk: Int, kenar: Int = zemin, boy: Float = 18f, r: Int = 16) = Button(this).apply {
        text = t; isAllCaps = false; textSize = boy; setTextColor(yaziRenk); typeface = AGIR; letterSpacing = 0f
        background = dalga(kutu(zemin, kenar, r, 1.5f), r, koyu = zemin == KIRMIZI || zemin == KOYU)
        minHeight = dp(56); minimumHeight = dp(56); minWidth = 0; minimumWidth = 0; setPadding(dp(16), dp(12), dp(16), dp(12))
        stateListAnimator = null; elevation = 0f // flat: no Material shadow under every button
        basinc(this)
    }

    private fun buildUi() {
        val pad = dp(16)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(14), pad, dp(24)) }

        // header: the name and, as a capsule, what the phone can reach now
        agSatiri = yazi("", 15f, AMBER, true).apply { setPadding(dp(12), dp(7), dp(12), dp(7)) }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(yazi("KairoMesh", 22f, METIN, true).apply { typeface = KALIN })
            addView(android.widget.FrameLayout(context).apply { // takes what the name leaves: with large text the status wraps inside it
                addView(agSatiri, android.widget.FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        })
        uyari = kart().apply {
            background = kutu(KIRMIZI_ZEMIN, KIRMIZI_ZEMIN, 20); visibility = View.GONE
            uyariYazi = yazi("", 17f, METIN, true); addView(uyariYazi)
            uyariDugme = dugme("", KART, KIRMIZI, KART, 17f); addView(uyariDugme, yer(10))
        }
        root.addView(uyari, yer(12))

        root.addView(formKur()); root.addView(durumKur())

        // small, below the page's own job
        guvende = dugme("✓ Güvendeyim", YESIL_ZEMIN, YESIL, YESIL_ZEMIN, 17f, 18).apply { setOnClickListener { hata = null; KairoMesh.guvendeyim(this@MainActivity); kaydir.scrollTo(0, 0) } } // one tap: it never sends anything urgent
        sinyal = dugme("♪ Sesli sinyal", KART, METIN, KART, 17f, 18).apply { setOnClickListener { sinyalBas() } }
        yanSira = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(guvende, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(sinyal, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
        root.addView(yanSira, yer(12))

        duyuruKart = kart().apply {
            visibility = View.GONE
            addView(yazi("Kurum duyuruları", 19f, METIN, true).apply { isAccessibilityHeading = true })
            duyurular = yazi("", 17f, METIN); addView(duyurular, yer(6))
        }
        root.addView(duyuruKart, yer(12))

        kurumSatiri = yazi("", 14f, IKINCIL).apply { gravity = Gravity.CENTER; minHeight = dp(48); setPadding(0, dp(10), 0, dp(10)) }
        root.addView(kurumSatiri, yer(12))
        // AFAD technicians only: a long press on this line takes a field-kit code (signed by the authority; a wrong
        // code changes nothing), so the same app turns a kit phone at an assembly area into a collection point
        kurumSatiri.setOnLongClickListener { kitSor(); true }
        // the one button that never scrolls away, with what it will send written over it
        gonderOzet = yazi("", 15f, METIN).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(8)) }
        anaButon = dugme("", KIRMIZI, Color.WHITE, KIRMIZI, 21f, 20).apply { minHeight = dp(68); minimumHeight = dp(68); typeface = KALIN; setOnClickListener { anaBas() } }
        val altCubuk = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, dp(10), pad, dp(12)); setBackgroundColor(KART)
            addView(gonderOzet); addView(anaButon, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        kaydir = ScrollView(this).apply { addView(root) }
        geriSayimKur()
        val ekran = FrameLayout(this).apply {
            // light grey with a soft sheen: neither dazzling in the dark nor dim
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ZEMIN_UST, ZEMIN_ALT))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(kaydir, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(altCubuk, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(geriSayim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        setContentView(ekran)
        // Android 15+ draws the app under the system bars: the ground runs to the edges, the content stays clear of
        // the status bar, the navigation bar and the keyboard
        if (Build.VERSION.SDK_INT < 30) { // the system keeps the content clear of the bars itself; only their colours are set
            @Suppress("DEPRECATION")
            window.run { statusBarColor = ZEMIN_UST; navigationBarColor = KART; decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR }
            return
        }
        ekran.setOnApplyWindowInsetsListener { _, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            kaydir.setPadding(b.left, b.top, b.right, 0)
            altCubuk.setPadding(pad + b.left, dp(10), pad + b.right, dp(12) + b.bottom)
            WindowInsets.CONSUMED
        }
        val acikCubuk = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(acikCubuk, acikCubuk)
    }

    private fun formKur(): View {
        form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        donDugme = dugme("‹ Son çağrınıza dönün", KART, METIN, KART, 17f, 18).apply { setOnClickListener { formAcik = false; ciz() } }
        form.addView(donDugme, yer(12))
        form.addView(yazi("Ne oldu?", 30f, METIN, true).apply { typeface = KALIN; isAccessibilityHeading = true }, yer(14))
        form.addView(yazi("Afette, şebeke yokken kullanın. Günlük acil durumda 112'yi arayın.", 16f, IKINCIL), yer(2))

        // four life-threatening situations and two needs, large
        val izgara = GridLayout(this).apply { columnCount = 2 }
        for (k in Cagri.HAYATI + Cagri.IHTIYAC) {
            val baslik = yazi(Cagri.TURLER[k]!!, 19f, turRengi(k), true)
            val alt = yazi("", 14f, IKINCIL).apply { setPadding(0, dp(4), 0, 0) }
            val kutuK = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)); minimumHeight = dp(104)
                isClickable = true; isFocusable = true; contentDescription = Cagri.TURLER[k]
                // read out as a button (TalkBack), like the other choices
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(v: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(v, info); info.className = Button::class.java.name
                    }
                }
                setOnClickListener { turSec(k) }
                addView(baslik); addView(alt)
                basinc(this)
            }
            turDugmeleri[k] = TurDugmesi(kutuK, baslik, alt)
            izgara.addView(kutuK, GridLayout.LayoutParams().apply {
                width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(4), dp(4), dp(4), dp(4))
                setGravity(Gravity.FILL) // both buttons in a row as tall as the taller one
            })
        }
        form.addView(izgara, izgaraYeri(12))

        metin = EditText(this).apply {
            hint = "Ya da yazın: Antakya Ürgenpaşa Mh., enkazdayız, 3 kişi"; minLines = 2; textSize = 17f; typeface = NORMAL
            setTextColor(METIN); setHintTextColor(IKINCIL)
            // focus draws a dark ring so the caller sees where the text goes
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), kutu(KART, METIN, 18, 2f))
                addState(intArrayOf(), kutu(KART, KART, 18))
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = ciz()
            })
        }
        form.addView(metin, yer(8))

        // how many: a value and a connected −/+ stepper, no keyboard needed; and who is there: several can be on
        ayrinti = kart()
        val sayac = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sayac.addView(yazi("Kaç kişisiniz?", 19f, METIN, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        kisiYazi = yazi("?", 28f, METIN, true).apply { typeface = KALIN; gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun adimDugmesi(t: String, ad: String, is_: () -> Unit) = dugme(t, Color.TRANSPARENT, METIN, Color.TRANSPARENT, 28f).apply {
            contentDescription = ad
            setOnClickListener { is_(); ciz(); performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
        }
        sayac.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = kutu(GRI_DOLGU, GRI_DOLGU, 16)
            addView(adimDugmesi("−", "Bir azalt") { kisi = kisi?.let { if (it <= 1) null else it - 1 } }, LinearLayout.LayoutParams(dp(60), dp(60)))
            addView(kisiYazi, LinearLayout.LayoutParams(dp(48), WRAP_CONTENT))
            addView(adimDugmesi("+", "Bir artır") { kisi = minOf(99, (kisi ?: 0) + 1) }, LinearLayout.LayoutParams(dp(60), dp(60)))
        })
        ayrinti.addView(sayac)
        ayrinti.addView(yazi("Aranızda var mı?", 19f, METIN, true), yer(14))
        val ozelIzgara = GridLayout(this).apply { columnCount = 3 }
        for (k in Cagri.OZEL.keys) {
            val b = dugme("", GRI_DOLGU, METIN, GRI_DOLGU, 16f, 99).apply {
                setPadding(dp(6), dp(12), dp(6), dp(12))
                setOnClickListener { if (!ozel.remove(k)) { ozel += k; sic(this) }; ciz(); performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
            }
            ozelDugmeleri[k] = b
            ozelIzgara.addView(b, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        ayrinti.addView(ozelIzgara, izgaraYeri(6))
        form.addView(ayrinti, yer(12))
        return form
    }

    private fun durumKur(): View {
        sayfa = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val k = kart()
        adimSatiri = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, ad) in ADIMLAR.withIndex()) adimSatiri.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val cizgi = View(this@MainActivity); val ad_ = yazi(ad, 13f, IKINCIL).apply { setPadding(0, dp(6), 0, 0) }
            addView(cizgi, LinearLayout.LayoutParams(MATCH_PARENT, dp(6))); addView(ad_)
            adimlar += cizgi to ad_
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(6) })
        k.addView(adimSatiri)
        durumBaslik = yazi("", 28f, METIN, true).apply { typeface = KALIN; isAccessibilityHeading = true; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        k.addView(durumBaslik, yer(16))
        durumAlt = yazi("", 18f, METIN); k.addView(durumAlt, yer(6))
        durumEk = yazi("", 15f, IKINCIL); k.addView(durumEk, yer(12))
        sayfa.addView(k, yer(14))
        mesajlar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sayfa.addView(mesajlar)
        // one tap, no delay: if it was itself a mistake, "Geri al" puts the call back at once
        duzeltDugme = dugme("Yanlışlıkla gönderdim · yardım gerekmiyor", KART, METIN, KART, 16f, 18).apply {
            setOnClickListener { KairoMesh.geriCek(this@MainActivity) }
        }
        sayfa.addView(duzeltDugme, yer(12))
        yeniDugme = dugme("Başka bir çağrı yap", KART, METIN, KART, 16f, 18).apply { setOnClickListener { formAcik = true; ciz(); kaydir.scrollTo(0, 0) } }
        sayfa.addView(yeniDugme, yer(8))
        return sayfa
    }

    /** The countdown over everything: the seconds in a large ring, a large CANCEL, or send now. */
    private fun geriSayimKur() {
        geriSayim = FrameLayout(this).apply {
            visibility = View.GONE; setBackgroundColor(KOYU); isClickable = true
            val ic = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), 0, dp(24), 0) }
            geriSayimSayi = yazi("5", 76f, Color.WHITE, true).apply {
                typeface = KALIN; gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(40, 179, 38, 30)); setStroke(dp(4), KIRMIZI_ACIK) }
            }
            ic.addView(geriSayimSayi, LinearLayout.LayoutParams(dp(168), dp(168)))
            geriSayimYazi = yazi("", 24f, Color.WHITE, true).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE }
            ic.addView(geriSayimYazi, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(24) })
            ic.addView(dugme("İptal et", Color.WHITE, KIRMIZI, Color.WHITE, 30f, 24).apply {
                minHeight = dp(96); minimumHeight = dp(96); typeface = KALIN
                setOnClickListener {
                    performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.KEYBOARD_TAP)
                    geriSayim.visibility = View.GONE; kisaBilgi("İptal edildi. Hiçbir şey gönderilmedi.")
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
            ic.addView(dugme("Hemen gönder", KOYU, Color.WHITE, Color.argb(150, 255, 255, 255), 20f, 24).apply { setOnClickListener { gonder() } },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })
            addView(ic, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private companion object {
        val TR: java.util.Locale = java.util.Locale.forLanguageTag("tr")
        /** The caller's view of the stages AFAD's panels use . */
        val ADIMLAR = listOf("Çağrı yolda", "Kurum aldı", "Ekip yolda", "Ekip arıyor")

        // theme (Apple's grouped light surfaces): a light grey ground with a soft sheen, white cards without frames,
        // filled grey controls, near-black text (16:1 on the cards; secondary text 9:1, readable on a cracked screen),
        // one accent: red, only on emergency elements; green only for good news
        val ZEMIN_UST = Color.rgb(242, 242, 247); val ZEMIN_ALT = Color.rgb(228, 228, 234)
        val KART = Color.WHITE; val CIZGI = Color.rgb(199, 199, 204); val GRI_DOLGU = Color.rgb(239, 239, 244)
        val METIN = Color.rgb(28, 28, 30); val IKINCIL = Color.rgb(72, 72, 74); val KOYU = Color.rgb(14, 26, 34)
        val KIRMIZI = Color.rgb(179, 38, 30); val KIRMIZI_ACIK = Color.rgb(255, 105, 97); val KIRMIZI_ZEMIN = Color.rgb(253, 236, 234)
        val YESIL = Color.rgb(11, 110, 79); val YESIL_ZEMIN = Color.rgb(221, 240, 231); val AMBER = Color.rgb(138, 90, 0); val AMBER_ZEMIN = Color.rgb(253, 243, 224)
        val GRI_ZEMIN = Color.rgb(228, 232, 236)
        val NORMAL: Typeface = Typeface.create(Typeface.DEFAULT, 400, false)
        val AGIR: Typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        val KALIN: Typeface = Typeface.create(Typeface.DEFAULT, 700, false)
    }
}
