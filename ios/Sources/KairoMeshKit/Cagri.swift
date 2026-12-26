import Foundation

/// The emergency screen's choices, as the JSON record the authority receives. Same table and rule as Android
/// (Kurum.kt `Cagri`).
public enum Cagri {
    // Natural disasters only, not everyday emergencies (those go to 112): the four large buttons are the
    // life-threatening disaster situations (docs/08-acil-ekran.md). No urgency levels: every call is urgent. Two
    // kinds, so the authority can give them to different operators: rescue, and needs (shelter, food and water).
    public static let turler: [(String, String)] = [("enkaz", "Enkaz altındayım"), ("saglik", "Yaralı var"), ("yangin", "Yangın / gaz"),
                                             ("yardim", "Başka afet acili"),
                                             ("barinma", "Barınak gerekiyor"), ("gida_su", "Yiyecek / su gerekiyor"),
                                             ("kayip", "Yakınımı arıyorum"), ("guvende", "Güvendeyim")]
    public static let hayati = ["enkaz", "saglik", "yangin", "yardim"]
    public static let ihtiyac = ["barinma", "gida_su"]
    public static let altYazi = ["enkaz": "Bina çöktü, çıkamıyorum", "saglik": "Afette yaralandık, tıbbi yardım gerekiyor",
                          "yangin": "Afetten sonra yangın ya da gaz kaçağı", "yardim": "Sel, heyelan, mahsur kalma: yazarak anlatın",
                          "barinma": "Evimiz kullanılamıyor, sığınacak yer yok", "gida_su": "Yiyeceğimiz ya da içme suyumuz kalmadı"]
    public static func ad(_ tur: String) -> String { turler.first { $0.0 == tur }?.1 ?? tur }
    public static func ozelAd(_ k: String) -> String { ozel.first { $0.0 == k }?.1 ?? k }
    public static let ozel: [(String, String)] = [("bebek", "Bebek"), ("cocuk", "Çocuk"), ("yasli", "Yaşlı"), ("yarali", "Yaralı"),
                                           ("hamile", "Hamile"), ("engelli", "Engelli")]

    /// A fresher GPS fix for the caller's last call, found after it was sent (not a call itself).
    static func konumGuncel(enlem: Double, boylam: Double, dogruluk: Double, zaman: Date) -> String {
        let k: [String: Any] = ["enlem": enlem, "boylam": boylam, "dogruluk_m": dogruluk, "zaman": Int64(zaman.timeIntervalSince1970 * 1000), "kaynak": "gps"]
        return json(["v": 1, "tur": "konum", "konum": k])
    }

    private static func json(_ r: [String: Any]) -> String {
        String(decoding: (try? JSONSerialization.data(withJSONObject: r, options: [.sortedKeys])) ?? Data("{}".utf8), as: UTF8.self)
    }

    /// "I sent that by mistake / I am safe now": points the authority at the earlier call `ref`.
    static func duzeltme(ref: String) -> String {
        json(["v": 1, "tur": "iptal", "iptal_ref": ref, "zaman": Int64(Date().timeIntervalSince1970 * 1000),
                                "metin": "Önceki çağrı yanlışlıkla gönderildi ya da artık yardım gerekmiyor."])
    }

    static func rapor(tur: String, kisi: Int?, ozel secili: Set<String>, metin: String,
                      enlem: Double?, boylam: Double?, dogruluk: Double?, zaman: Date,
                      secim: [String: Any]? = nil, cihaz: [String: Any]? = nil) -> String {
        var r: [String: Any] = ["v": 1, "tur": tur, "ozel": secili.sorted()]
        if let kisi { r["kisi"] = kisi }
        if let secim { r["secim"] = secim }
        if let cihaz { r["cihaz"] = cihaz }
        if !metin.trimmingCharacters(in: .whitespaces).isEmpty { r["metin"] = String(metin.prefix(500)) }
        if let enlem, let boylam {
            var k: [String: Any] = ["enlem": enlem, "boylam": boylam, "zaman": Int64(zaman.timeIntervalSince1970 * 1000)]
            if let dogruluk { k["dogruluk_m"] = dogruluk }
            if Date().timeIntervalSince(zaman) > 60 { k["kaynak"] = "son-bilinen" } // old, but the dispatcher must know
            r["konum"] = k
        }
        return json(r)
    }
}
