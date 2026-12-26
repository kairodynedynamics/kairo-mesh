import XCTest
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif
@testable import KairoCore

// A ÇİM's own key reaches phones as a signed "#cim1" notice; a phone in its area seals its call to it too (the same
// scenarios as test/cim-anahtar.test.js and CimTest.kt).
final class CimTests: XCTestCase {
    private let afad = try! Identity.create(), cimKimlik = try! Identity.create()
    private let imzaci = Curve25519.Signing.PrivateKey()
    private var t: Int64 = 1_800_000_000_000
    private var sayac: UInt64 = 0
    private let rapor = "{\"tur\":\"enkaz\",\"kisi\":2}"

    private func duyuru(_ metin: String, _ imza: Curve25519.Signing.PrivateKey? = nil, sure: Int64 = 30 * dayMs) -> Bytes {
        let govde = Bytes(metin.utf8)
        sayac += 1
        let imzasiz = cat([5], be64(sayac), be64(UInt64(t)), be64(UInt64(t + sure)), [UInt8(govde.count >> 8), UInt8(govde.count & 255)], govde)
        return imzasiz + Bytes(try! (imza ?? imzaci).signature(for: imzasiz))
    }
    private func cimDuyurusu() -> Bytes { duyuru("#cim1;maras;37.57;36.92;3;\(Data(cimKimlik.pub).base64EncodedString());Maraş Stadyum") }
    private func dugum(_ kimlik: Identity? = nil, online: @escaping () -> Bool = { false }, gelen: @escaping (Notice) -> Void = { _ in },
                       ulasti: @escaping (String) -> Void = { _ in }, uplink: ((Bytes, @escaping (Bytes?) -> Void) -> Void)? = nil) -> Node {
        Node(identity: kimlik ?? (try! Identity.create()), send: { _ in }, now: { self.t }, authority: afad.pub, online: online, uplink: uplink,
             onEmergencyDelivered: ulasti, authoritySign: Bytes(imzaci.publicKey.rawRepresentation), onAnnouncement: gelen)
    }

    func testACallInTheAreaIsSealedToTheCimTooAndTheCallerHearsOnce() throws {
        var cimdeki: [String] = [], ulasan: [String] = [], internet = false
        let n = dugum(online: { internet }, ulasti: { ulasan.append($0) }, uplink: { env, done in // the ÇİM's server
            if let o = try? open(self.cimKimlik, env.sub(0, env.count - 8)), hasWork(env) {
                cimdeki.append(String(decoding: o.body[24...], as: UTF8.self)); done(o.body.sub(0, 16))
            } else { done(nil) }
        })
        n.receive(cimDuyurusu())
        let c = try XCTUnwrap(Node.cimBul(n.cimler, 37.575, 36.92))
        XCTAssertNil(Node.cimBul(n.cimler, 38.5, 36.92))
        let id = try n.sendEmergency(rapor, cim: c.pub)
        XCTAssertEqual(2, n.carrying)
        internet = true
        for _ in 0..<3 { t += 2000; n.tick() }
        XCTAssertEqual([rapor], cimdeki)
        XCTAssertEqual([id], ulasan)
        XCTAssertEqual(1, n.carrying) // the authority's copy is still on its way to the authority
    }

    func testForgedNoticesAreIgnoredAndAWithdrawalRemovesTheCim() {
        let n = dugum()
        n.receive(cimDuyurusu())
        n.receive(duyuru("#cim1;kotu;37.57;36.92;50;\(Data(cimKimlik.pub).base64EncodedString());Sahte", Curve25519.Signing.PrivateKey()))
        XCTAssertEqual(["maras"], n.cimler.map { $0.id })
        t += 1000
        n.receive(duyuru("#cim1;maras;-"))
        XCTAssertTrue(n.cimler.isEmpty)
        t -= 500
        n.receive(cimDuyurusu()) // older than the withdrawal
        XCTAssertTrue(n.cimler.isEmpty)
        for kotu in ["#cim1;", "#cim1;x", "#cim1;x;1;2;3", "#cim1;x;nan;2;3;AAAA;a", "#"] { n.receive(duyuru(kotu)) }
        XCTAssertTrue(n.cimler.isEmpty)
    }

    func testMachineNoticesNeverPushOutAnnouncementsPeopleRead() {
        let n = dugum()
        for i in 0..<40 { n.receive(duyuru("#cim1;cim-\(i);-")) }
        let okunan = duyuru("Su dağıtımı 14:00", sure: 3_600_000)
        n.receive(okunan)
        XCTAssertTrue(n.noticeFrames.contains(okunan))
    }

    func testACallSentBeforeTheCimWasKnownGetsItsCopyEvenAfterARestart() throws {
        let kimlik = try Identity.create(), once = dugum(kimlik)
        try once.sendEmergency(rapor, konum: (37.575, 36.92))
        try once.sendEmergency(rapor, konum: (39.9, 32.8)) // outside every ÇİM area
        let sonra = dugum(kimlik)
        sonra.yukle(once.kayit())
        sonra.receive(cimDuyurusu())
        sonra.tick(); sonra.tick()
        XCTAssertEqual(3, sonra.carrying)
        let yeni = dugum(kimlik) // the copy is still emergency mail after another restart
        yeni.yukle(sonra.kayit())
        XCTAssertEqual(3, yeni.kendiAcil)
        XCTAssertEqual(["maras"], yeni.cimler.map { $0.id })
    }

    func testAnUnansweredUploadWaitsBeforeTheNextTry() throws {
        var deneme = 0
        let n = dugum(online: { true }, uplink: { _, done in deneme += 1; done(nil) })
        try n.sendEmergency(rapor)
        for _ in 0..<10 { t += 2000; n.tick() }
        XCTAssertEqual(1, deneme)
        for _ in 0..<6 { t += 2000; n.tick() }
        XCTAssertEqual(2, deneme)
    }

    /// The same input and day give the same nonce on every platform (test/acil.test.js, AcilTest.kt).
    func testWorkNamesItsDay() {
        let gun = 20_000 * dayMs
        let env = addWork(Bytes((0..<300).map { UInt8($0 & 255) }), timeMs: gun)
        XCTAssertEqual("00004e2000008725", env.sub(300, 308).hex)
        XCTAssertTrue(workFresh(env, gun) && workFresh(env, gun + dayMs) && workFresh(env, gun - 1))
        XCTAssertFalse(workFresh(env, gun + 2 * dayMs))
        XCTAssertFalse(workFresh(Bytes(repeating: 0, count: 308), gun))
    }

    func testAWithdrawnAnnouncementGoesAndDoesNotComeBackEvenAfterARestart() {
        let n = dugum(), yanlis = duyuru("Toplanma alanı: X Parkı")
        n.receive(yanlis); n.receive(duyuru("Su: meydanda"))
        XCTAssertEqual(2, n.duyurular.count)
        let id = yanlis.sub(1, 9).hex
        n.receive(duyuru("#geri1;\(id)", Curve25519.Signing.PrivateKey())) // nobody else can withdraw
        XCTAssertEqual(2, n.duyurular.count)
        n.receive(duyuru("#geri1;\(id)")); n.receive(yanlis)
        XCTAssertEqual(["Su: meydanda"], n.duyurular.map { $0.text })
        let yeni = dugum()
        yeni.yukle(n.kayit()); yeni.receive(yanlis)
        XCTAssertEqual(["Su: meydanda"], yeni.duyurular.map { $0.text })
    }

    func testFreeFramesWithTheAuthorityTagDoNotPushOutARealEmergency() throws {
        var a: [Bytes] = [], k: [Bytes] = []
        let ayse = Node(identity: try Identity.create(), send: { a.append($0) }, now: { self.t }, authority: afad.pub)
        let kurye = Node(identity: try Identity.create(), send: { k.append($0) }, now: { self.t }, authority: afad.pub)
        try ayse.sendEmergency("{\"tur\":\"enkaz\",\"metin\":\"\(String(repeating: "x", count: 600))\"}")
        ayse.tick(); kurye.receive(a.last!); ayse.receive(k.last!)
        let data = a.filter { $0[0] == 3 }
        data.prefix(2).forEach(kurye.receive)
        for _ in 0..<200 {
            var f = data[0]
            for i in 17..<25 { f[i] = .random(in: 0...255) }
            f[58] = 0; f[59] = 150
            kurye.receive(f)
        }
        data.dropFirst(2).forEach(kurye.receive)
        XCTAssertEqual(1, kurye.carrying)
    }
}
