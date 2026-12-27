import KairoMeshKit
import SwiftUI
import UIKit
import UserNotifications

// This app uses the library exactly as any host app would: only its public API.
@main
struct KairoMeshApp: App {
    @UIApplicationDelegateAdaptor(Temsilci.self) private var temsilci
    var body: some Scene { WindowGroup { ContentView() } }
}

final class Temsilci: NSObject, UIApplicationDelegate {
    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let mesh = KairoMesh.ortak
        // ranges and deliveries for the field test (docs/12); the public build is built without an extra root and logs nothing
        if !((Bundle.main.object(forInfoDictionaryKey: "KairoMeshEkKok") as? String) ?? "").isEmpty {
            mesh.gunluk = { satir in
                NSLog("KairoMesh %@", satir)
                #if DEBUG
                Gunluk.ortak.satirlar.append(satir)
                #endif
            }
        }
        #if DEBUG
        // UI tests: a build without an authority, or one at an address that does not exist, so a simulator with internet
        // never puts test calls on a live dashboard
        let argumanlar = ProcessInfo.processInfo.arguments
        if argumanlar.contains("-demoKurumYok") { mesh.denemeKurumu = "" }
        if argumanlar.contains("-testKurumu") { mesh.denemeKurumu = "rgExj/KgKZhYcPxK/NqXSk3/nmndBd5JIsybQuPvEXg=;9sbrD4AbOZNuhvB+CDzzHS+lxvMaqOmg5eulfRvSH7k=;https://kurum.example;Test Kurumu (yalnız test);epNYkhZFP0A8TRWKthNdQg0KDvNv8fwfdUA2DI5r/v6Uz+3wXYe2jrn/WFPJ8+9MpXv1/zJNzndXsG1N5tPXBA==" } // test/kurum-kodu-ornek.json
        #endif
        mesh.baslat()
        return true
    }
}

#if DEBUG
/// The technical log, read by the UI tests.
final class Gunluk: ObservableObject {
    static let ortak = Gunluk()
    @Published var satirlar: [String] = []
}
private struct GunlukYazisi: View {
    @ObservedObject private var gunluk = Gunluk.ortak
    var body: some View {
        Text(gunluk.satirlar.joined(separator: "\n")).font(.caption2.monospaced()).foregroundColor(Tema.ikincil)
            .frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("log")
    }
}
#endif

/// The same two pages as Android's MainActivity (docs/08-acil-ekran.md). The form: what happened, then how many and who.
/// The call: which of four steps it has reached. One main button at the bottom that never scrolls away, one card for
/// the most important thing wrong. Everything is drawn from KairoMesh's `Durum`, so a restart shows the same screen.
struct ContentView: View {
    @ObservedObject private var mesh = KairoMesh.ortak
    @State private var tur: String?
    @State private var kisi: Int?
    @State private var ozel = Set<String>()
    @State private var metin = ""
    @State private var geriSayim: Int?
    /// The caller is writing another call while one is on its way.
    @State private var formAcik = false
    @State private var hataYazisi: String?
    @State private var bilgi: String?
    @State private var arkaPlan: Date?
    @FocusState private var yaziyor: Bool
    @Environment(\.scenePhase) private var faz
    @Environment(\.accessibilityReduceMotion) private var azHareket
    @Environment(\.dynamicTypeSize) private var yaziBoyu
    private let sayac = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    private var d: Durum { mesh.durum }
    /// Side by side; under each other once the text is at an accessibility size.
    private var yanYana: AnyLayout {
        yaziBoyu.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
    }
    private var yay: Animation? { azHareket ? nil : .spring(response: 0.32, dampingFraction: 0.72) }
    private var cagri: SonCagri? { d.cagri.flatMap { $0.gecerli() ? $0 : nil } }
    private var cagriSayfasi: Bool { d.hazirlaniyor || (cagri != nil && !formAcik) }
    private var yazili: Bool { !metin.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    var body: some View {
        ZStack {
            LinearGradient(colors: [Tema.zeminUst, Tema.zeminAlt], startPoint: .top, endPoint: .bottom).ignoresSafeArea()
            ScrollViewReader { kaydir in
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        baslik.id("ust")
                        uyari
                        if cagriSayfasi { cagriGorunumu(d.hazirlaniyor ? nil : cagri) } else { form }
                        yanDugmeler
                        if !d.duyurular.isEmpty {
                            kart {
                                Text("Kurum duyuruları").font(.title3.weight(.semibold)).accessibilityAddTraits(.isHeader)
                                ForEach(d.duyurular, id: \.self) { n in
                                    Text(n.metin).font(.body)
                                    Text(tarih(n.zaman)).font(.subheadline).foregroundColor(Tema.ikincil)
                                }
                            }
                        }
                        if let k = d.kurum {
                            Text("Çağrılar şu kuruma gider: \(k)").font(.footnote).foregroundColor(Tema.ikincil)
                                .frame(maxWidth: .infinity).multilineTextAlignment(.center).padding(.vertical, 10)
                        }
                        #if DEBUG
                        GunlukYazisi()
                        #endif
                    }
                    .foregroundColor(Tema.metin).padding(.horizontal, 16).padding(.top, 8).padding(.bottom, 24)
                }
                .scrollDismissesKeyboard(.interactively)
                .onChange(of: cagriSayfasi) { _ in kaydir.scrollTo("ust", anchor: .top) }
                .onChange(of: hataYazisi) { y in if y != nil { kaydir.scrollTo("ust", anchor: .top) } }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) { altCubuk }
            if let kalan = geriSayim { geriSayimKatmani(kalan).transition(.opacity) }
        }
        .animation(azHareket ? nil : .easeOut(duration: 0.18), value: geriSayim == nil)
        .preferredColorScheme(.light)
        .alert(bilgi ?? "", isPresented: Binding(get: { bilgi != nil }, set: { if !$0 { bilgi = nil } })) { Button("Tamam", role: .cancel) {} }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true // the screen must not go dark under rubble
            mesh.olay = olay
        }
        // back after a while: nothing left selected from before (a short switch keeps a half-written call).
        // The one-argument form: the app supports iOS 16.
        .onChange(of: faz) { yeni in
            if yeni == .background { arkaPlan = Date() }
            if yeni == .active {
                UIApplication.shared.isIdleTimerDisabled = true
                if cagriSayfasi { ekranKapanabilir() }
                if let a = arkaPlan, Date().timeIntervalSince(a) > 120, geriSayim == nil { formuTemizle() }
            }
        }
        .onReceive(sayac) { _ in
            guard let k = geriSayim else { return }
            if k <= 1 { gonder() } else {
                withAnimation(yay) { geriSayim = k - 1 }
                UIAccessibility.post(notification: .announcement, argument: "\(k - 1)")
            }
        }
    }

    private func olay(_ o: Olay, _ yazi: String) {
        switch o {
        case .cagriGonderildi:
            formAcik = false; formuTemizle(); ekranKapanabilir()
            // the authority's answer may come with the screen locked
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        case .cagriZatenYolda: formAcik = false; bilgi = yazi
        case .hata: hataYazisi = yazi // on the card; the form is still filled in
        case .konumIzniYok, .kurumAldi, .kurumYaniti: break // on the page already
        }
    }

    /// Once the call has gone the battery matters more: two minutes later the screen may sleep again.
    private func ekranKapanabilir() {
        DispatchQueue.main.asyncAfter(deadline: .now() + 120) { if cagriSayfasi { UIApplication.shared.isIdleTimerDisabled = false } }
    }

    // MARK: the top

    private var baslik: some View {
        // what the phone can reach now, as a tinted capsule
        let (yazi, renk): (String, Color) = d.internet ? ("İnternet var", Tema.yesil) : !d.bluetoothAcik ? ("Bluetooth kapalı", Tema.kirmizi)
            : d.yakin > 0 ? ("Yakında \(d.yakin) telefon", Tema.yesil) : ("Yakında telefon yok", Tema.amber)
        return yanYana {
            Text("KairoMesh").font(.title2.weight(.bold)).fixedSize() // with large text the status wraps, never the name
                .accessibilityAddTraits(.isHeader)
            if !yaziBoyu.isAccessibilitySize { Spacer() }
            Text("● \(yazi)").font(.subheadline.weight(.semibold)).foregroundColor(renk)
                .padding(.horizontal, 12).padding(.vertical, 7).background(Capsule().fill(renk.opacity(0.11)))
        }
    }

    /// One card for the most important thing wrong, with the one tap that fixes it.
    @ViewBuilder private var uyari: some View {
        if d.kurum == nil { uyariKarti("Bu sürümde çağrıların gideceği kurum tanımlı değil: çağrı gönderilemez.") }
        else if let h = hataYazisi { uyariKarti(h, "Tamam") { hataYazisi = nil } }
        else if !d.bluetoothAcik { uyariKarti("Bluetooth kapalı ya da izni yok: internet yokken çağrınız başka telefonlara geçemez.", "Ayarları aç", ayarlar) }
        else if d.konumIzni == false { uyariKarti("Konum izni kapalı: kurtarıcılar yerinizi bilemez.", "Ayarları aç", ayarlar) }
    }

    private func uyariKarti(_ yazi: String, _ dugme: String? = nil, _ coz: @escaping () -> Void = {}) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(yazi).font(.body.weight(.semibold)).accessibilityIdentifier("uyari")
            if let dugme { Button(action: coz) { Text(dugme).kalinDugme(Tema.kart, Tema.kirmizi) }.buttonStyle(BasincStil()) }
        }
        .padding(16).frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(Tema.kirmiziZemin))
    }

    private func ayarlar() { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } }

    // MARK: the form

    @ViewBuilder private var form: some View {
        if cagri != nil {
            Button { formAcik = false } label: { Text("‹ Son çağrınıza dönün").kalinDugme(Tema.kart, Tema.metin) }.buttonStyle(BasincStil())
        }
        VStack(alignment: .leading, spacing: 2) {
            Text("Ne oldu?").font(.largeTitle.weight(.bold)).accessibilityAddTraits(.isHeader)
            Text("Afette, şebeke yokken kullanın. Günlük acil durumda 112'yi arayın.").font(.callout).foregroundColor(Tema.ikincil)
        }
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: yaziBoyu.isAccessibilitySize ? 1 : 2), spacing: 8) {
            ForEach(Cagri.hayati + Cagri.ihtiyac, id: \.self) { k in durumDugmesi(k) }
        }
        TextField("Ya da yazın: Antakya Ürgenpaşa Mh., enkazdayız, 3 kişi", text: $metin, axis: .vertical)
            .font(.body).lineLimit(2...5).padding(.horizontal, 16).padding(.vertical, 14)
            .focused($yaziyor)
            // focus draws a dark ring so the caller sees where the text goes
            .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(Tema.kart))
            .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(yaziyor ? Tema.metin : .clear, lineWidth: 2))
            .accessibilityIdentifier("metin")
        // the details are asked only once there is a call to add them to
        if tur != nil || yazili { ayrinti }
    }

    private func durumDugmesi(_ k: String) -> some View {
        let secili = tur == k
        // rescue situations in red; shelter, food and water requests in amber (both urgent, two kinds)
        let renk = Cagri.ihtiyac.contains(k) ? Tema.amber : Tema.kirmizi
        return Button {
            // tapping the selected situation again clears it: a mistaken tap is undone where it happened
            withAnimation(yay) { tur = secili ? nil : k }
            Dokunus.sec()
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                Text(Cagri.ad(k)).font(.title3.weight(.semibold)).foregroundColor(secili ? .white : renk)
                Text(secili ? "✓ Seçildi. Kaldırmak için yine dokunun." : (Cagri.altYazi[k] ?? ""))
                    .font(.footnote).foregroundColor(secili ? .white.opacity(0.92) : Tema.ikincil)
            }
            .multilineTextAlignment(.leading)
            // tinted when idle, filled and lifted when selected; both in a row as tall as the taller one
            .padding(14).frame(maxWidth: .infinity, minHeight: 104, maxHeight: .infinity, alignment: .topLeading)
            .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(secili ? renk : renk.opacity(0.09))
                .shadow(color: secili ? renk.opacity(0.3) : .clear, radius: 8, y: 3))
        }
        .buttonStyle(BasincStil())
        .accessibilityIdentifier("tur_\(k)").accessibilityLabel(Cagri.ad(k)).accessibilityValue(secili ? "seçili" : "seçili değil")
    }

    private var ayrinti: some View {
        kart {
            yanYana {
                Text("Kaç kişisiniz?").font(.title3.weight(.semibold))
                if !yaziBoyu.isAccessibilitySize { Spacer(minLength: 8) }
                // a value and a connected −/+ stepper, no keyboard needed
                HStack(spacing: 0) {
                    adimDugmesi("−", "Bir azalt") { kisi = kisi.flatMap { $0 <= 1 ? nil : $0 - 1 } }
                    Text(kisi.map(String.init) ?? "?").font(.title.weight(.bold)).frame(minWidth: 40)
                        .accessibilityLabel(kisi.map { "\($0) kişi" } ?? "kişi sayısı belirtilmedi")
                    adimDugmesi("+", "Bir artır") { kisi = min(99, (kisi ?? 0) + 1) }
                }
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Tema.griDolgu))
            }
            Text("Aranızda var mı?").font(.title3.weight(.semibold)).padding(.top, 4)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: yaziBoyu.isAccessibilitySize ? 200 : 96), spacing: 8)], spacing: 8) {
                ForEach(Cagri.ozel, id: \.0) { item in
                    let secili = ozel.contains(item.0)
                    Button {
                        withAnimation(yay) { if secili { ozel.remove(item.0) } else { ozel.insert(item.0) } }
                        Dokunus.sec()
                    } label: {
                        Text((secili ? "✓ " : "") + item.1).font(.callout.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.7)
                            .frame(maxWidth: .infinity, minHeight: 50)
                            .foregroundColor(secili ? Tema.kirmizi : Tema.metin)
                            .background(Capsule().fill(secili ? Tema.kirmiziZemin : Tema.griDolgu))
                            .overlay(Capsule().stroke(secili ? Tema.kirmizi : .clear, lineWidth: 1.5))
                    }.buttonStyle(BasincStil()).accessibilityLabel(item.1).accessibilityValue(secili ? "seçili" : "seçili değil")
                }
            }
        }
    }

    private func adimDugmesi(_ t: String, _ ad: String, _ yap: @escaping () -> Void) -> some View {
        Button { yap(); Dokunus.sec() } label: { Text(t).font(.system(size: 28, weight: .semibold)).frame(width: 56, height: 56).contentShape(Rectangle()) }
            .buttonStyle(BasincStil()).accessibilityLabel(ad)
    }

    // MARK: the call page

    /// `c` nil: the call is being prepared.
    @ViewBuilder private func cagriGorunumu(_ c: SonCagri?) -> some View {
        let (baslik, alt) = cagriYazisi(c)
        let adimli = basamakli(c)
        kart {
            if adimli, let c { basamaklar(c.adim) }
            Text(baslik).font(.title.weight(.bold)).accessibilityIdentifier("acilDurum").accessibilityAddTraits(.isHeader)
            Text(alt).font(.body)
            if adimli, let c {
                Text([Cagri.ad(c.tur), c.kisi.map { "\($0) kişi" }, saat(c.zaman),
                      c.konum == "var" ? "konum eklendi" : c.konum == "izin yok" ? "konumsuz" : "konum aranıyor"].compactMap { $0 }.joined(separator: " · "))
                    .font(.subheadline).foregroundColor(Tema.ikincil)
            }
        }
        if let c {
            ForEach(Array(c.mesajlar.reversed().enumerated()), id: \.offset) { _, m in
                kart {
                    Text("Kurumdan · \(saat(m.zaman))").font(.subheadline.weight(.semibold)).foregroundColor(Tema.ikincil)
                    Text(m.metin).font(.title3.weight(.semibold))
                }
            }
            if adimli {
                // one tap, no delay: if it was itself a mistake, "Geri al" puts the call back at once
                Button { mesh.geriCek() } label: { Text("Yanlışlıkla gönderdim · yardım gerekmiyor").kalinDugme(Tema.kart, Tema.metin) }
                    .buttonStyle(BasincStil()).accessibilityIdentifier("duzelt")
            }
            if adimli || d.geriAlinabilir {
                Button { formAcik = true } label: { Text("Başka bir çağrı yap").kalinDugme(Tema.kart, Tema.metin) }.buttonStyle(BasincStil())
            }
        }
    }

    private func basamakli(_ c: SonCagri?) -> Bool { c.map { $0.tur != "guvende" && !$0.geriCekildi } ?? false }

    private func cagriYazisi(_ c: SonCagri?) -> (String, String) {
        guard let c else { return ("Çağrı hazırlanıyor", "Birkaç saniye sürer.") }
        let aldi = c.aldi != nil
        if c.geriCekildi { return ("Çağrınızı geri çektiniz", aldi ? "Kurum yardım gerekmediğini biliyor." : "Kuruma bildiriliyor.") }
        if c.tur == "guvende" { return aldi ? ("Kurum güvende olduğunuzu biliyor", "Yeni bir durum olursa buradan çağrı yapın.") : ("Güvende olduğunuz bildiriliyor", yolda) }
        switch c.adim {
        case 3: return ("Ekip sizi arıyor", c.asamaMetin)
        case 2: return ("Ekip yola çıktı", c.asamaMetin)
        case 1: return ("Kurum çağrınızı aldı", c.asamaMetin.isEmpty ? "Yardım ekipleri bilgilendirildi. Mümkünse yerinizde kalın." : c.asamaMetin)
        default: return (d.internet ? "Çağrınız kuruma gönderiliyor" : d.yakin > 0 && d.bluetoothAcik ? "Çağrınız telefondan telefona taşınıyor" : "Çağrınız telefonunuzda bekliyor", yolda)
        }
    }

    /// What happens to a call that has not reached the authority yet. Never "sent" before anyone has it.
    private var yolda: String {
        if d.internet { return "İnternet var. Kurum alınca burada görürsünüz." }
        if !d.bluetoothAcik { return "Bluetooth kapalı ve internet yok. Biri açılınca kendiliğinden gider." }
        if d.yakin > 0 { return "Yakında \(d.yakin) telefon var. İnternete ilk ulaşan kuruma iletir; siz bir şey yapmayın." }
        return "Yakında telefon ve internet yok. Biri yaklaşınca ya da internet gelince kendiliğinden gider; uygulamayı kapatmayın."
    }

    private func basamaklar(_ adim: Int) -> some View {
        let adlar = ["Çağrı yolda", "Kurum aldı", "Ekip yolda", "Ekip arıyor"]
        return HStack(alignment: .top, spacing: 6) {
            ForEach(0..<4, id: \.self) { i in
                VStack(alignment: .leading, spacing: 6) {
                    Capsule().fill(i > adim ? Tema.cizgi : adim == 0 ? Tema.amber : Tema.yesil).frame(height: 6)
                    Text(adlar[i]).font(.caption.weight(i == adim ? .semibold : .regular)).foregroundColor(i == adim ? Tema.metin : Tema.ikincil)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xLarge) // four in a row; the title under them says the same in the reader's own size
        .accessibilityElement(children: .ignore).accessibilityLabel("Adım \(adim + 1) / 4: \(adlar[adim])")
    }

    // MARK: the bottom

    /// Small, below the page's own job.
    @ViewBuilder private var yanDugmeler: some View {
        let guvende = !cagriSayfasi || (basamakli(cagri) && !d.hazirlaniyor)
        let sinyal = !cagriSayfasi || !(d.hazirlaniyor || basamakli(cagri)) // else it is the main button
        if guvende || sinyal {
            yanYana {
                if guvende {
                    // one tap: it never sends anything urgent
                    Button { hataYazisi = nil; mesh.guvendeyim() } label: { Text("✓ Güvendeyim").kalinDugme(Tema.yesilZemin, Tema.yesil) }
                        .buttonStyle(BasincStil()).accessibilityIdentifier("guvende")
                }
                if sinyal {
                    Button { sinyalBas() } label: { Text(d.sesCaliyor ? "■ Sesi durdur" : "♪ Sesli sinyal").kalinDugme(Tema.kart, Tema.metin) }
                        .buttonStyle(BasincStil()).accessibilityIdentifier("sinyal")
                }
            }
        }
    }

    /// The one button that never scrolls away, with what it will send written over it.
    private var altCubuk: some View {
        VStack(spacing: 8) {
            if cagriSayfasi {
                if d.hazirlaniyor || basamakli(cagri) { anaDugme(d.sesCaliyor ? "■ Sesi durdur" : "♪ Sesli sinyal çal", Tema.koyu, .white, sinyalBas) }
                else if d.geriAlinabilir { anaDugme("Geri al · hâlâ yardım gerekiyor", Tema.kirmizi, .white) { mesh.geriAl() } }
                else { anaDugme("Yeni çağrı yap", Tema.kirmizi, .white) { formAcik = true } }
            } else {
                let hazir = tur != nil || yazili
                if hazir { Text(ozet).font(.subheadline).multilineTextAlignment(.center).foregroundColor(Tema.metin).accessibilityIdentifier("ozet") }
                anaDugme(hazir ? "Çağrıyı gönder" : "Önce durumunuzu seçin", hazir ? Tema.kirmizi : Tema.cizgi, hazir ? .white : Tema.metin, gonderBas)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility2) // it never scrolls away: larger, it would cover the page
        .padding(.horizontal, 16).padding(.vertical, 10).background(Tema.kart.ignoresSafeArea(edges: .bottom))
    }

    private func anaDugme(_ yazi: String, _ zemin: Color, _ renk: Color, _ yap: @escaping () -> Void) -> some View {
        Button { Dokunus.onay(); yap() } label: {
            Text(yazi).font(.title3.weight(.bold)).foregroundColor(renk).multilineTextAlignment(.center).padding(.horizontal, 12)
                .frame(maxWidth: .infinity, minHeight: 68)
                .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(zemin))
        }.buttonStyle(BasincStil()).accessibilityIdentifier("ana")
    }

    /// Exactly what will go, in one line.
    private var ozet: String {
        var p = [tur.map(Cagri.ad) ?? "Yazdığınız mesaj"]
        if let kisi { p.append("\(kisi) kişi") }
        let kimler = Cagri.ozel.filter { ozel.contains($0.0) }.map { $0.1.lowercased(with: Locale(identifier: "tr_TR")) }
        if !kimler.isEmpty { p.append(kimler.joined(separator: ", ")) }
        if yazili, tur != nil { p.append("yazınız") }
        if d.konumIzni == true { p.append("konumunuz") }
        return p.joined(separator: " · ")
    }

    private func geriSayimKatmani(_ kalan: Int) -> some View {
        ZStack {
            Tema.koyu.ignoresSafeArea() // opaque: nothing behind it can be tapped by mistake
            VStack(spacing: 0) {
                ZStack {
                    Circle().stroke(Tema.kirmiziAcik, lineWidth: 4)
                    Text("\(kalan)").font(.system(size: 76, weight: .bold)).foregroundColor(.white)
                        .id(kalan).transition(.asymmetric(insertion: .scale(scale: 1.2).combined(with: .opacity), removal: .opacity))
                }
                .frame(width: 168, height: 168).accessibilityHidden(true)
                Text("Çağrı \(kalan) saniye içinde\ngönderilecek").font(.title2.weight(.semibold)).foregroundColor(.white)
                    .multilineTextAlignment(.center).padding(.top, 24)
                Button { Dokunus.ret(); geriSayim = nil } label: {
                    Text("İptal et").font(.system(size: 30, weight: .bold)).foregroundColor(Tema.kirmizi)
                        .frame(maxWidth: .infinity, minHeight: 96)
                        .background(RoundedRectangle(cornerRadius: 24, style: .continuous).fill(Color.white))
                }.buttonStyle(BasincStil()).accessibilityIdentifier("iptal").padding(.top, 36)
                Button { gonder() } label: {
                    Text("Hemen gönder").font(.title3.weight(.semibold)).foregroundColor(.white)
                        .frame(maxWidth: .infinity, minHeight: 60)
                        .background(RoundedRectangle(cornerRadius: 24, style: .continuous).stroke(Color.white.opacity(0.6), lineWidth: 1.5))
                        .contentShape(Rectangle())
                }.buttonStyle(BasincStil()).accessibilityIdentifier("hemenGonder").padding(.top, 14)
            }.padding(24)
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility2) // both buttons stay on the screen
        .accessibilityAddTraits(.isModal)
    }

    private func kart<C: View>(@ViewBuilder _ icerik: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 10, content: icerik).padding(16).frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(Tema.kart))
    }

    // MARK: actions

    private func gonderBas() {
        yaziyor = false
        guard tur != nil || yazili else { bilgi = "Önce durumunuzu seçin ya da kısaca yazın."; return }
        guard d.kurum != nil else { return } // the card on top says why
        geriSayim = 5 // a stray tap must not send a call: five seconds with a large CANCEL, then it goes by itself
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-uzunGeriSayim") { geriSayim = 60 } // a CI simulator can need more than five seconds for a tap
        #endif
    }

    private func gonder() { // no situation chosen: the phone reads it from the text
        geriSayim = nil
        hataYazisi = nil
        mesh.cagriGonder(tur: tur, kisi: kisi, ozel: ozel, metin: metin)
    }

    private func formuTemizle() { tur = nil; kisi = nil; ozel = []; metin = "" }
    private func sinyalBas() { mesh.sesliSinyal(!d.sesCaliyor) }

    private func saat(_ t: Date) -> String { bicim("HH:mm", t) }
    private func tarih(_ t: Date) -> String { bicim("d MMMM yyyy HH:mm", t) }
    private func bicim(_ b: String, _ t: Date) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "tr_TR"); f.dateFormat = b
        return f.string(from: t)
    }
}

/// Apple's grouped light surfaces (same values as Android's MainActivity): a light grey ground, white cards without
/// frames, near-black text (secondary text 9:1, readable on a cracked screen), one accent: red.
enum Tema {
    static let zeminUst = Color(red: 242 / 255, green: 242 / 255, blue: 247 / 255)
    static let zeminAlt = Color(red: 228 / 255, green: 228 / 255, blue: 234 / 255)
    static let kart = Color.white
    static let cizgi = Color(red: 199 / 255, green: 199 / 255, blue: 204 / 255)
    static let griDolgu = Color(red: 239 / 255, green: 239 / 255, blue: 244 / 255)
    static let metin = Color(red: 28 / 255, green: 28 / 255, blue: 30 / 255)
    static let ikincil = Color(red: 72 / 255, green: 72 / 255, blue: 74 / 255)
    static let koyu = Color(red: 14 / 255, green: 26 / 255, blue: 34 / 255)
    static let kirmizi = Color(red: 179 / 255, green: 38 / 255, blue: 30 / 255)
    static let kirmiziAcik = Color(red: 255 / 255, green: 105 / 255, blue: 97 / 255)
    static let kirmiziZemin = Color(red: 253 / 255, green: 236 / 255, blue: 234 / 255)
    static let yesil = Color(red: 11 / 255, green: 110 / 255, blue: 79 / 255)
    static let yesilZemin = Color(red: 221 / 255, green: 240 / 255, blue: 231 / 255)
    static let amber = Color(red: 138 / 255, green: 90 / 255, blue: 0)
}

/// Press feedback: shrinks to 0.96 at once and springs back with a slight overshoot; no motion under Reduce Motion.
private struct BasincStil: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var azHareket
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !azHareket ? 0.96 : 1)
            .opacity(configuration.isPressed ? 0.92 : 1)
            .animation(azHareket ? nil : configuration.isPressed ? .easeOut(duration: 0.08) : .spring(response: 0.32, dampingFraction: 0.55),
                       value: configuration.isPressed)
    }
}

/// Haptics only on meaningful actions: a choice, sending, cancelling.
enum Dokunus {
    static func sec() { UISelectionFeedbackGenerator().selectionChanged() }
    static func onay() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
    static func ret() { UINotificationFeedbackGenerator().notificationOccurred(.warning) }
}

private extension Text {
    func kalinDugme(_ zemin: Color, _ yazi: Color) -> some View {
        self.font(.body.weight(.semibold)).foregroundColor(yazi).multilineTextAlignment(.center)
            .padding(.horizontal, 12).padding(.vertical, 10).frame(maxWidth: .infinity, minHeight: 56)
            .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(zemin))
    }
}
