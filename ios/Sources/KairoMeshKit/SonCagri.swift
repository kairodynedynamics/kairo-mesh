import Foundation
import KairoCore

/// The caller's latest call as a screen shows it, kept on disk so a restart shows the same. Four steps, the ones AFAD's
/// panels use too: Çağrı yolda → Kurum aldı → Ekip yolda → Ekip arıyor. Same rules as Android (SonCagri.kt).
public struct SonCagri: Codable, Equatable {
    public struct Mesaj: Codable, Equatable { public let zaman: Date, metin: String }

    public internal(set) var tur: String, kisi: Int?, zaman: Date
    /// Ids of every envelope sent for this call: a receipt or an answer for any of them is about it.
    var idler: [String]
    /// "var", "aranıyor" or "izin yok".
    public internal(set) var konum = "aranıyor"
    /// When the authority took it (or, once withdrawn, the correction).
    public internal(set) var aldi: Date?
    /// The authority's latest word on this call ("ekip", "yolda", "arama"), its text and its time.
    public internal(set) var asama = "", asamaMetin = ""
    var asamaZaman = Date.distantPast
    /// Id of the correction that withdrew the call, or empty.
    var iptal = ""
    /// What people at the authority wrote, oldest first.
    public internal(set) var mesajlar: [Mesaj] = []

    init(tur: String, kisi: Int?, zaman: Date, idler: [String], konum: String = "aranıyor") {
        self.tur = tur; self.kisi = kisi; self.zaman = zaman; self.idler = idler; self.konum = konum
    }

    public var geriCekildi: Bool { !iptal.isEmpty }
    /// 0 on its way, 1 taken, 2 team on its way, 3 team searching.
    public var adim: Int { asama == "arama" ? 3 : asama == "yolda" ? 2 : aldi != nil || !asama.isEmpty ? 1 : 0 }
    /// Shown for as long as its answer is asked for; a withdrawn one only for an hour.
    public func gecerli(_ simdi: Date = Date()) -> Bool { simdi.timeIntervalSince(zaman) < (geriCekildi ? 3600 : 3 * 86400) }

    func ulasti(_ id: String, _ simdi: Date = Date()) -> SonCagri {
        guard geriCekildi ? id == iptal : idler.contains(id) else { return self }
        var c = self; c.aldi = simdi; return c
    }

    /// An answer to another call of the same phone never moves this one's steps.
    func yanit(_ y: Cevap) -> SonCagri {
        let t = Date(timeIntervalSince1970: Double(y.zaman) / 1000)
        var c = self
        guard let id = y.cagri, idler.contains(id) else { c.ekle(t, "Önceki çağrınız için: \(y.metin)"); return c }
        if !y.durum.isEmpty && t <= asamaZaman { return self } // an older word that a slower courier brought
        c.aldi = max(aldi ?? .distantPast, t)
        if y.durum.isEmpty { c.ekle(t, y.metin) } else { c.asama = y.durum; c.asamaMetin = y.metin; c.asamaZaman = t }
        return c
    }

    private mutating func ekle(_ t: Date, _ metin: String) { mesajlar = Array((mesajlar + [Mesaj(zaman: t, metin: metin)]).suffix(20)) }

    /// From the report itself (Cagri.rapor): a call put back by "Geri al".
    static func rapordan(_ rapor: String, _ zaman: Date, _ idler: [String]) -> SonCagri? {
        guard let r = (try? JSONSerialization.jsonObject(with: Data(rapor.utf8))) as? [String: Any], let tur = r["tur"] as? String else { return nil }
        return SonCagri(tur: tur, kisi: r["kisi"] as? Int, zaman: zaman, idler: idler, konum: r["konum"] != nil ? "var" : "aranıyor")
    }
}
