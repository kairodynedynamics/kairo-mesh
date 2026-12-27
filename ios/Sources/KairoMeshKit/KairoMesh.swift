#if os(iOS)
import CoreLocation
import Foundation
import KairoCore
import Network
import Security
import UIKit
import UserNotifications

/// KairoMesh for another app: calls for help that travel from phone to phone when there is no network, sealed to one
/// authority. The host names that authority in its Info.plist (`KairoMeshKurum`) and says why it uses Bluetooth and the
/// location. Same behaviour as Android's `KairoMesh`:
///
///     KairoMesh.ortak.baslat()     // in didFinishLaunching, at every launch, once the user agreed
///     KairoMesh.ortak.cagriGonder(tur: "enkaz", kisi: 3, metin: "Ürgenpaşa Mh. 3. kat")
///     // SwiftUI: @ObservedObject var mesh = KairoMesh.ortak, then draw mesh.durum
///
/// Call from the main thread. Everything runs there (the Bluetooth managers, network callbacks and timers deliver
/// there), so the node needs no lock. What the node carries, the pending call and the identity survive a restart.
public final class KairoMesh: NSObject, ObservableObject, CLLocationManagerDelegate {
    public static let ortak = KairoMesh()
    @Published public private(set) var durum = Durum()
    /// Called on the main thread, once for each event.
    public var olay: ((Olay, String) -> Void)?
    /// Technical lines (deliveries, peers, ranges) for field measurements and tests. The library writes no log itself.
    public var gunluk: ((String) -> Void)?
    #if DEBUG
    /// Tests: an authority code used instead of the Info.plist's; empty for none. Set before `baslat`.
    public var denemeKurumu: String?
    #endif

    private var identity: Identity?
    private var node: Node!
    private var transport: BleTransport?
    private var timer: Timer?
    private let defaults = UserDefaults(suiteName: "kairo")! // apart from the host app's own settings
    private var path: NWPathMonitor?
    private var kurum: Kurum?
    private let location = CLLocationManager()
    private lazy var siren = Siren { [weak self] caliyor in self?.durum.sesCaliyor = caliyor }
    /// What the node carries, kept across iOS ending the app (Node.kayit).
    private let kayitDosyasi: URL = {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d.appendingPathComponent("kairo-tasinan.txt")
    }()
    private var sonKayitIzi = ""

    /// A text value of the host app's Info.plist.
    static func bilgi(_ ad: String) -> String {
        (Bundle.main.object(forInfoDictionaryKey: ad) as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    }
    /// A background mode or permission text the host left out must cost a feature, never crash it.
    private static func arkaPlan(_ mod: String) -> Bool { (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String] ?? []).contains(mod) }

    private override init() {
        super.init()
        location.delegate = self
        location.desiredAccuracy = kCLLocationAccuracyBest
        durum.cagri = defaults.data(forKey: "sonCagri").flatMap { try? JSONDecoder().decode(SonCagri.self, from: $0) }
        durum.geriAlinabilir = oncekiAcil != nil
        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(kilitAcildi), name: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil)
        nc.addObserver(self, selector: #selector(onePlanda), name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    // MARK: what a host app calls

    /// Starts the mesh; iOS asks for Bluetooth and the location here the first time. Call it at every launch, in
    /// didFinishLaunching: iOS may have launched the app in the background for a Bluetooth event.
    public func baslat() {
        guard !durum.calisiyor else { return }
        if identity == nil {
            // no identity means no mesh: refusing to start beats inventing a key that is not kept safely. Before the
            // first unlock after a reboot the Keychain cannot be read: `kilitAcildi` tries again.
            do { identity = try Identity.create(Keychain.secret()) } catch { kilitBekliyor = true; return hata("Kimlik anahtarı okunamadı: \(error)") }
        }
        kilitBekliyor = false
        durum.calisiyor = true
        UIDevice.current.isBatteryMonitoringEnabled = true
        if KairoMesh.bilgi("NSBluetoothAlwaysUsageDescription").isEmpty { // iOS would end the app at the first use
            durum.bluetoothAcik = false
            hata("Info.plist'te NSBluetoothAlwaysUsageDescription yok: Bluetooth kullanılamıyor.")
        } else {
            // a frame from a nearby phone also drives the node: the timer stops while the app is in the background, but
            // Bluetooth events still wake it, so the caller's own call keeps being offered with the screen locked
            let t = BleTransport(onFrame: { [weak self] in self?.node.receive($0); self?.uyanikTick() }, log: { [weak self] in self?.show($0) })
            t.onDurum = { [weak self] acik in self?.durum.bluetoothAcik = acik }
            transport = t
        }
        buildNode()
        show("READY code=\(Data(identity!.pub).base64EncodedString())")
        let p = NWPathMonitor()
        p.pathUpdateHandler = { [weak self] y in
            let var_ = y.status == .satisfied
            DispatchQueue.main.async { if self?.durum.calisiyor == true { self?.durum.internet = var_ } }
        }
        p.start(queue: DispatchQueue(label: "kairo.path"))
        path = p
        location.requestWhenInUseAuthorization() // does nothing once answered, or without its text in Info.plist
        konumDurumu()
        if durum.konumIzni == true { location.requestLocation() }
        tick()
        // the app was ended while this call was being prepared: once more, and only once, in case the text itself was
        // what ended it
        if let f = defaults.dictionary(forKey: "bekleyenForm") {
            if !defaults.bool(forKey: "formTekrarlandi"), Date().timeIntervalSince1970 - defaults.double(forKey: "bekleyenFormZaman") < 3600 {
                defaults.set(true, forKey: "formTekrarlandi")
                gonder(tur: f["tur"] as? String, kisi: f["kisi"] as? Int, ozel: Set(f["ozel"] as? [String] ?? []), metin: f["metin"] as? String ?? "")
            } else { defaults.removeObject(forKey: "bekleyenForm") }
        }
    }

    /// Stops the mesh: nothing is carried any more. An unconfirmed call goes on at the next `baslat`.
    public func durdur() {
        guard durum.calisiyor else { return }
        kaydet()
        timer?.invalidate(); timer = nil
        path?.cancel(); path = nil
        transport?.stop(); transport = nil
        konumTakipBitir()
        for b in location.monitoredRegions where b.identifier == "kairo.yakin" { location.stopMonitoring(for: b) }
        if durum.sesCaliyor { siren.durdur() }
        durum.calisiyor = false; durum.hazirlaniyor = false; durum.internet = false; durum.yakin = 0
    }

    /// Sends a call for help. `tur`: a key of `Cagri.turler`, or nil when only `metin` says what happened. `ozel`: keys of `Cagri.ozel`. The location is added when permitted. The result comes to `olay`.
    public func cagriGonder(tur: String?, kisi: Int? = nil, ozel: Set<String> = [], metin: String = "") {
        baslat() // a call needs the mesh
        guard durum.calisiyor else { return } // `baslat` said why
        let bilinen = tur.map { t in Cagri.turler.contains { $0.0 == t } } ?? !metin.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        guard bilinen else { return hata("Çağrının türü ya da metni gerekli.") }
        guard kurum != nil else { return kurumYok() }
        // the same form again within a few seconds is a second tap, not a new call. A different one always goes: "I am
        // safe" tapped by mistake must never swallow the call for help made right after it, nor the other way round
        let iz = "\(tur ?? "")|\(kisi ?? 0)|\(ozel.sorted())|\(metin)", simdi = ProcessInfo.processInfo.systemUptime
        guard iz != sonForm || simdi - sonGonderme >= 10 else {
            show("ACIL_ZATEN")
            olay?(.cagriZatenYolda, "Çağrınız zaten yolda; tekrar göndermeniz gerekmez.")
            return
        }
        sonForm = iz
        // on disk before anything slow, so the call survives iOS ending the app now
        var form: [String: Any] = ["ozel": ozel.sorted(), "metin": metin]
        if let tur { form["tur"] = tur }
        if let kisi { form["kisi"] = kisi }
        defaults.set(form, forKey: "bekleyenForm")
        defaults.set(Date().timeIntervalSince1970, forKey: "bekleyenFormZaman")
        defaults.set(false, forKey: "formTekrarlandi")
        gonder(tur: tur, kisi: kisi, ozel: ozel, metin: metin)
    }

    /// "I am safe": replaces the pending call; `geriAl` puts it back.
    public func guvendeyim() { cagriGonder(tur: "guvende") }

    /// The latest call was a mistake, or help is no longer needed: a correction for it.
    public func geriCek() {
        baslat()
        guard durum.calisiyor, let ref = durum.cagri?.idler.last, durum.cagri?.geriCekildi == false else { return }
        guard kurum != nil else { return kurumYok() }
        if konumTakipBitis != nil { konumTakipBitir() } // no help needed: the location is no longer looked for or sent
        do {
            let id = try acil(Cagri.duzeltme(ref: ref), takip: true)
            kaydet()
            oncekiYaz(defaults.string(forKey: "bekleyenAcil"))
            defaults.removeObject(forKey: "bekleyenAcil") // the earlier call is no longer resent (unless undone)
            cagriYaz { c in c?.iptal = id; c?.aldi = nil }
            show("DUZELTME_GONDERILDI id=\(id) ref=\(ref)")
        } catch { hata("Düzeltme gönderilemedi: \(error)") }
    }

    /// Undoes `geriCek` or `guvendeyim`: the call it replaced is pending again and goes out once more at once.
    public func geriAl() {
        baslat()
        guard durum.calisiyor else { return }
        guard let onceki = oncekiAcil else { durum.geriAlinabilir = false; return } // older than a day
        oncekiYaz(nil)
        defaults.set(onceki, forKey: "bekleyenAcil")
        yenidenGonder(geriAlindi: true)
    }

    /// The loud signal rescuers listen for: goes on with the screen locked (background mode audio) until switched off.
    public func sesliSinyal(_ acik: Bool) {
        if !acik { siren.durdur() } else if !siren.baslat() { hata("Ses çalınamadı.") }
    }

    // MARK: start and stop

    private var kilitBekliyor = false
    @objc private func kilitAcildi() { if kilitBekliyor { baslat() } }

    /// Back on screen: a fresh fix for the call that may come, and the settings the user may have changed meanwhile.
    @objc private func onePlanda() {
        guard durum.calisiyor else { return }
        konumDurumu()
        if durum.konumIzni == true, konumTakipBitis == nil { location.requestLocation() }
        uyanikTick()
    }

    private var kurumKodu: String {
        #if DEBUG
        if let k = denemeKurumu { return k }
        #endif
        return KairoMesh.bilgi("KairoMeshKurum")
    }

    private func kurumYok() { hata("Bu sürümde çağrıların gideceği kurum tanımlı değil.") }

    /// Writes what the node carries when it changed; atomically, so a crash mid-write leaves the previous copy.
    private func kaydet() {
        guard node != nil else { return }
        let iz = node.kayitIzi
        guard iz != sonKayitIzi else { return }
        if (try? node.kayit().write(to: kayitDosyasi, atomically: true, encoding: .utf8)) != nil { sonKayitIzi = iz }
    }

    /// Creates the node with what was carried before (on disk).
    private func buildNode() {
        let k = Kurum(code: kurumKodu)
        kurum = k
        durum.kurum = k?.ad
        let delivered = (defaults.stringArray(forKey: "delivered") ?? []).compactMap { entry -> (String, String)? in
            let parts = entry.split(separator: ":")
            return parts.count == 2 ? (String(parts[0]), String(parts[1])) : nil
        }
        let uplink: ((Bytes, @escaping (Bytes?) -> Void) -> Void)? = k.map { kk in { env, done in kk.upload(env, done) } }
        let downlink: ((@escaping ([Bytes]) -> Void) -> Void)? = k.map { kk in { done in kk.announcements(done) } }
        let cevapHatti: ((Bytes, @escaping ([Bytes]?) -> Void) -> Void)? = k.map { kk in { sorgu, done in kk.cevaplar(sorgu, done) } }
        node = Node(identity: identity!, send: { [weak self] in self?.transport?.send($0) }, delivered: delivered,
                    authority: k?.pub, online: { [weak self] in self?.durum.internet ?? false }, uplink: uplink,
                    onEmergencyDelivered: { [weak self] in self?.ulasti($0) }, authoritySign: k?.signPub, downlink: downlink,
                    onAnnouncement: { [weak self] in self?.duyuru($0) }, cevapHatti: cevapHatti, onKurum: { [weak self] in self?.yanit($0) })
        yukleniyor = true
        if let kayit = try? String(contentsOf: kayitDosyasi, encoding: .utf8) { node.yukle(kayit) }
        yukleniyor = false
        sonKayitIzi = node.kayitIzi
        // A call the authority has not confirmed survives a restart of the app or the phone: its envelope comes back
        // from disk, or, if that is gone, it is sent again (a duplicate costs less than a lost call).
        if k != nil, defaults.string(forKey: "bekleyenAcil") != nil, node.kendiAcil == 0 { yenidenGonder() }
    }
    private var yukleniyor = false

    // MARK: what the node says

    /// Only a receipt for this caller's pending call says "the authority has your call": a location follow-up, a
    /// correction or an older call arriving is not that.
    private func ulasti(_ id: String) {
        let c = durum.cagri
        cagriYaz { x in x = x?.ulasti(id) }
        guard let c, !c.geriCekildi, c.idler.contains(id) else { return show("EK_ULASTI id=\(id)") }
        defaults.removeObject(forKey: "bekleyenAcil")
        show("ACIL_ULASTI id=\(id)")
        olay?(.kurumAldi, "Kurum çağrınızı aldı")
        bildir("Kurum çağrınızı aldı", "Yardım çağrınız kurumda.")
    }

    private func duyuru(_ n: Notice) {
        guard !n.text.hasPrefix("#") else { return } // machine notices (a ÇİM's key, withdrawn kit codes) are read by the node
        show("DUYURU \(n.text)") // the list itself is read from the node on every tick
        if !yukleniyor { bildir("Kurum duyurusu", n.text) } // restored ones were notified before
    }

    private func yanit(_ y: Cevap) {
        // on disk before it is shown, so a restart cannot be used to replay it
        defaults.set(node.delivered.map { "\($0.0):\($0.1)" }, forKey: "delivered")
        cagriYaz { c in c = c?.yanit(y) }
        show("KURUM_YANITI durum=\(y.durum.isEmpty ? "-" : y.durum) ses=\(y.ses)")
        olay?(.kurumYaniti, y.metin)
        bildir("Kurumdan yanıt", y.metin)
        // rings only for a fresh request: one that travelled for hours finds no rescuers listening any more
        if y.ses, Date().timeIntervalSince1970 - Double(y.zaman) / 1000 < 30 * 60 { _ = siren.baslat(sure: 5 * 60) }
    }

    /// Shown only when the host app has the user's permission for notifications.
    private func bildir(_ baslik: String, _ metin: String) {
        guard UIApplication.shared.applicationState != .active else { return } // the screen shows it
        let i = UNMutableNotificationContent()
        i.title = baslik; i.body = metin; i.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: i, trigger: nil))
    }

    // MARK: the call

    /// The last form sent and when (uptime: the phone's clock may be set back).
    private var sonForm = "", sonGonderme: TimeInterval = 0

    /// Changes what the screen shows about the caller's call, on disk first.
    private func cagriYaz(_ f: (inout SonCagri?) -> Void) {
        var c = durum.cagri
        f(&c)
        if c != durum.cagri {
            defaults.set(c.flatMap { try? JSONEncoder().encode($0) }, forKey: "sonCagri")
            durum.cagri = c
        }
    }

    /// Sends the pending call again: after a restart, and every 6 hours while unconfirmed (the mesh drops an
    /// envelope after a day). The authority may receive it twice; a duplicate costs less than a lost call.
    private func yenidenGonder(geriAlindi: Bool = false) {
        guard let bekleyen = defaults.string(forKey: "bekleyenAcil") else { return }
        defaults.set(Date().timeIntervalSince1970, forKey: "bekleyenZaman")
        do {
            let id = try acil(bekleyen)
            kaydet()
            // "Geri al" puts back the withdrawn call, or the one "I am safe" had replaced: a new call to the authority
            cagriYaz { c in if c == nil || geriAlindi { c = SonCagri.rapordan(bekleyen, Date(), [id]) } else { c?.idler.append(id) } }
            show("\(geriAlindi ? "GERI_ALINDI" : "ACIL_YENIDEN") id=\(id)")
        } catch { hata("Çağrı yeniden gönderilemedi: \(error)") }
    }

    private var sonCim: Bytes?

    /// Sends an emergency report: to the authority and, in a ÇİM's area, to that ÇİM as well (it can read the call
    /// without internet). A follow-up without a location goes to the ÇİM of the call before it. If no ÇİM is known for
    /// the place yet, the node is given the location, so a ÇİM announced later still gets a copy.
    private func acil(_ json: String, takip: Bool = false) throws -> String {
        let k = (try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])?["konum"] as? [String: Any]
        guard let enlem = (k?["enlem"] as? NSNumber)?.doubleValue, let boylam = (k?["boylam"] as? NSNumber)?.doubleValue else {
            return try node.sendEmergency(json, cim: takip ? sonCim : nil)
        }
        sonCim = Node.cimBul(node.cimler, enlem, boylam)?.pub
        return try node.sendEmergency(json, cim: sonCim, konum: (enlem, boylam))
    }

    /// Without a `tur` the call goes as "another emergency" and people at the authority read the text.
    private func gonder(tur: String?, kisi: Int?, ozel: Set<String>, metin: String) {
        sonGonderme = ProcessInfo.processInfo.systemUptime
        durum.hazirlaniyor = true
        // the proof of work takes a moment: after the screen has shown that the call is being prepared
        DispatchQueue.main.async { [weak self] in self?.muhurle(tur, kisi, ozel.filter { k in Cagri.ozel.contains { $0.0 == k } }, metin) }
    }

    private func muhurle(_ secilen: String?, _ kisi: Int?, _ ozel: Set<String>, _ metin: String) {
        // stopped meanwhile: the form is still on disk and goes at the next `baslat`
        guard durum.calisiyor else { sonForm = ""; return }
        let loc = durum.konumIzni == true ? location.location : nil // the freshest fix: asked for whenever the app came on screen
        let tur = secilen ?? "yardim"
        var secim: [String: Any] = ["ozel": ozel.sorted()] // what the caller tapped (see Kurum.kt)
        if let secilen { secim["tur"] = secilen }
        if let kisi { secim["kisi"] = kisi }
        let json = Cagri.rapor(tur: tur, kisi: kisi, ozel: ozel, metin: metin,
                               enlem: loc?.coordinate.latitude, boylam: loc?.coordinate.longitude,
                               dogruluk: loc?.horizontalAccuracy, zaman: loc?.timestamp ?? Date(), secim: secim, cihaz: KairoMesh.cihaz())
        do {
            let id = try acil(json)
            kaydet()
            // "I am safe" replaces a pending call: kept, so a mistaken tap can be undone with one more tap
            oncekiYaz(tur == "guvende" ? defaults.string(forKey: "bekleyenAcil") : nil)
            defaults.set(json, forKey: "bekleyenAcil") // kept until the authority's receipt arrives
            defaults.set(Date().timeIntervalSince1970, forKey: "bekleyenZaman")
            defaults.removeObject(forKey: "bekleyenForm")
            let konum = loc != nil ? "var" : durum.konumIzni == false ? "izin yok" : "aranıyor"
            cagriYaz { c in c = SonCagri(tur: tur, kisi: kisi, zaman: Date(), idler: [id], konum: konum) }
            durum.hazirlaniyor = false
            show("ACIL_GONDERILDI id=\(id) tur=\(tur) konum=\(loc == nil ? "yok" : "var")")
            olay?(.cagriGonderildi, "Çağrınız yola çıktı")
            if tur != "guvende" { konumTakip(loc) }
        } catch {
            defaults.removeObject(forKey: "bekleyenForm")
            sonForm = "" // the next tap is a new try
            hata("Çağrı gönderilemedi: \(error)")
        }
    }

    /// The call a correction or "I am safe" replaced, for a day: an undo days later would send an old call (and an
    /// old location) as if it were new.
    private var oncekiAcil: String? {
        Date().timeIntervalSince1970 - defaults.double(forKey: "oncekiZaman") < 86400 ? defaults.string(forKey: "oncekiAcil") : nil
    }
    private func oncekiYaz(_ v: String?) {
        defaults.set(v, forKey: "oncekiAcil")
        defaults.set(Date().timeIntervalSince1970, forKey: "oncekiZaman")
        durum.geriAlinabilir = v != nil
    }

    // MARK: the beat

    private var sonTick: TimeInterval = 0
    private func uyanikTick() { if ProcessInfo.processInfo.systemUptime - sonTick >= 2 { tick() } }

    private func tick() {
        guard durum.calisiyor else { return }
        timer?.invalidate()
        sonTick = ProcessInfo.processInfo.systemUptime
        let device = UIDevice.current
        let charging = device.batteryState == .charging || device.batteryState == .full
        // batteryLevel is -1 where it is unknown (the simulator): treat that as enough
        let level = device.batteryLevel < 0 ? 100 : Int(device.batteryLevel * 100)
        // Carrying for others is a favour: it stops when the owner needs the battery, and resumes on the charger.
        node.relay = charging || (!ProcessInfo.processInfo.isLowPowerModeEnabled && level >= 10)
        node.tick()
        kaydet()
        transport?.temizle()
        let bagli = transport?.peerCount ?? 0
        var d = durum // one change for the screen, and none when nothing changed
        // all in force now, newest first: an expired or withdrawn one is gone
        d.duyurular = node.duyurular.map { Duyuru(zaman: Date(timeIntervalSince1970: Double($0.issued) / 1000), metin: $0.text) }
        d.yakin = max(node.yakin(), bagli) // heard from, or connected to
        if d != durum { durum = d }
        if kurum != nil, defaults.string(forKey: "bekleyenAcil") != nil,
           // a time in the future: the clock was set back, and waiting for it to catch up could take days
           !(0...6 * 3600.0).contains(Date().timeIntervalSince1970 - defaults.double(forKey: "bekleyenZaman")) { yenidenGonder() }
        // HELLOs only matter to phones in range, and only often while there is mail to offer them
        let next: TimeInterval = bagli > 0 && node.carrying > 0 ? 2 : 10
        timer = Timer.scheduledTimer(withTimeInterval: next, repeats: false) { [weak self] _ in self?.tick() }
    }

    // MARK: location

    private func konumDurumu() {
        let s = location.authorizationStatus
        durum.konumIzni = s == .notDetermined ? nil : s == .authorizedWhenInUse || s == .authorizedAlways
    }

    public func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        konumDurumu()
        guard durum.calisiyor else { return }
        // one fix now; never left running (that drains the battery under rubble)
        if durum.konumIzni == true { manager.requestLocation() }
        // "Always" is asked once, after "while using", and only when the host explains why in its Info.plist: only it
        // lets iOS wake the app near another KairoMesh phone
        if manager.authorizationStatus == .authorizedWhenInUse, !defaults.bool(forKey: "herZamanSoruldu"),
           !KairoMesh.bilgi("NSLocationAlwaysAndWhenInUseUsageDescription").isEmpty {
            defaults.set(true, forKey: "herZamanSoruldu")
            manager.requestAlwaysAuthorization()
        }
        if manager.authorizationStatus == .authorizedAlways { yakinIzle() }
    }

    /// Two locked iPhones never find each other over Bluetooth, and a locked iPhone's scan is rare. Android phones with
    /// the app (and the authority's fixed relays) also send an iBeacon; iOS watches for it even with the screen off
    /// and after it has ended the app, and wakes the app when one comes near. The app then scans at once and swaps
    /// mail during the few seconds iOS gives it. The beacon carries no data and no location is recorded.
    private func yakinIzle() {
        guard CLLocationManager.isMonitoringAvailable(for: CLBeaconRegion.self) else { return }
        let bolge = CLBeaconRegion(uuid: BleTransport.beacon, identifier: "kairo.yakin")
        bolge.notifyOnEntry = true
        bolge.notifyEntryStateOnDisplay = true // also when the user lights the screen
        location.startMonitoring(for: bolge)
    }

    private func uyandir() {
        guard durum.calisiyor else { return }
        let gorev = UIApplication.shared.beginBackgroundTask(withName: "kairo.yakin")
        transport?.uyan()
        tick()
        DispatchQueue.main.asyncAfter(deadline: .now() + 25) { [weak self] in
            self?.kaydet()
            UIApplication.shared.endBackgroundTask(gorev)
        }
        show("UYANDI_YAKIN")
    }

    public func locationManager(_ manager: CLLocationManager, didEnterRegion region: CLRegion) { uyandir() }
    public func locationManager(_ manager: CLLocationManager, didDetermineState state: CLRegionState, for region: CLRegion) {
        if state == .inside { uyandir() }
    }

    /// The sending phone, for the dispatcher: model, system, app version, battery.
    private static func cihaz() -> [String: Any] {
        var u = utsname(); uname(&u)
        let makine = withUnsafeBytes(of: &u.machine) { b in String(decoding: b.prefix { $0 != 0 }, as: UTF8.self) } // e.g. iPhone15,2
        UIDevice.current.isBatteryMonitoringEnabled = true
        var c: [String: Any] = ["model": "Apple \(makine)", "sistem": "iOS \(UIDevice.current.systemVersion)",
                                "uygulama": Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""]
        let pil = UIDevice.current.batteryLevel
        let durum = UIDevice.current.batteryState
        if pil >= 0 { c["pil"] = Int(pil * 100); c["sarj"] = durum == .charging || durum == .full }
        return c
    }

    private var konumTakipBitis: Date?
    private var konumEsik: CLLocationAccuracy = .greatestFiniteMagnitude

    /// A call must never stay without a location: with none, an old or a coarse one, the phone listens to GPS for a
    /// few minutes and sends the first good fix as a follow-up the dashboard shows with the call.
    private func konumTakip(_ ilk: CLLocation?) {
        guard durum.konumIzni != false else {
            show("KONUM_IZNI_YOK")
            olay?(.konumIzniYok, "Konum izni kapalı: kurtarıcılar yerinizi bilemez.")
            return
        }
        let taze = ilk.map { Date().timeIntervalSince($0.timestamp) < 60 && $0.horizontalAccuracy >= 0 } ?? false
        if taze, let ilk, ilk.horizontalAccuracy <= 50 { return }
        // decided now, not when a fix arrives: only a clearly more precise fix is worth a follow-up
        konumEsik = taze ? (ilk?.horizontalAccuracy ?? 0) * 0.7 : .greatestFiniteMagnitude
        let bitis = Date().addingTimeInterval(300)
        konumTakipBitis = bitis
        // locking the screen must not stop the search (started while on screen); Core Location throws when the host has
        // not declared the background mode
        if KairoMesh.arkaPlan("location") { location.allowsBackgroundLocationUpdates = true; location.showsBackgroundLocationIndicator = true }
        location.startUpdatingLocation()
        // a newer call's search has its own end
        DispatchQueue.main.asyncAfter(deadline: .now() + 300) { [weak self] in if self?.konumTakipBitis == bitis { self?.konumTakipBitir() } }
    }

    private func konumTakipBitir() {
        konumTakipBitis = nil
        location.stopUpdatingLocation()
        if KairoMesh.arkaPlan("location") { location.allowsBackgroundLocationUpdates = false }
    }

    public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard durum.calisiyor, let bitis = konumTakipBitis, Date() < bitis, let l = locations.last, l.horizontalAccuracy >= 0 else { return }
        if l.horizontalAccuracy >= konumEsik { return }
        konumTakipBitir()
        do {
            _ = try acil(Cagri.konumGuncel(enlem: l.coordinate.latitude, boylam: l.coordinate.longitude, dogruluk: l.horizontalAccuracy, zaman: l.timestamp))
            kaydet()
            cagriYaz { c in c?.konum = "var" }
            show("KONUM_GUNCELLENDI")
        } catch { show("ERROR konum güncellemesi gönderilemedi: \(error)") }
    }
    public func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    private func show(_ line: String) { gunluk?(line) }

    /// Something the user asked for did not happen: the screen says so.
    private func hata(_ metin: String) {
        show("ERROR \(metin)")
        durum.hazirlaniyor = false
        olay?(.hata, metin)
    }
}

/// The private key, kept in the Keychain on this device only and readable after the first unlock,
/// so the mesh can keep carrying mail while the phone is locked.
enum Keychain {
    struct Failure: Error { let status: OSStatus }
    private static let item: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                              kSecAttrService as String: "com.kairodyne.mesh", kSecAttrAccount as String: "identity"]

    static func secret() throws -> Bytes {
        var out: CFTypeRef?
        let found = SecItemCopyMatching(item.merging([kSecReturnData as String: true]) { $1 } as CFDictionary, &out)
        if found == errSecSuccess, let data = out as? Data { return Bytes(data) }
        guard found == errSecItemNotFound else { throw Failure(status: found) }
        let secret = try Identity.create().secret
        let added = SecItemAdd(item.merging([kSecValueData as String: Data(secret),
                                             kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 } as CFDictionary, nil)
        guard added == errSecSuccess else { throw Failure(status: added) }
        return secret
    }
}
#endif
