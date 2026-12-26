import XCTest
import KairoCore
@testable import KairoMeshKit

// The same cases as android SonCagriTest.kt.
final class SonCagriTests: XCTestCase {
    private let c = SonCagri(tur: "enkaz", kisi: 3, zaman: Date(timeIntervalSince1970: 1), idler: ["a1"])
    private func t(_ s: Double) -> Date { Date(timeIntervalSince1970: s) }
    private func y(_ id: String?, _ durum: String, _ metin: String, _ s: Int64) -> Cevap { Cevap(cagri: id, ses: false, durum: durum, metin: metin, zaman: s * 1000) }

    func testTheStepsFollowTheAuthoritysNewestWordOnThisCall() {
        XCTAssertEqual(c.adim, 0)
        XCTAssertEqual(c.ulasti("a1", t(2)).adim, 1)
        XCTAssertEqual(c.ulasti("b2", t(2)).adim, 0, "a follow-up's receipt is not the call's")
        let yolda = c.yanit(y("a1", "yolda", "Ekip yola çıktı", 3))
        XCTAssertEqual(yolda.adim, 2)
        XCTAssertNotNil(yolda.aldi, "the answer proves the call arrived")
        XCTAssertEqual(yolda.yanit(y("a1", "ekip", "x", 2)).adim, 2, "an older word does not step back")
        XCTAssertEqual(yolda.yanit(y("a1", "arama", "arıyoruz", 4)).adim, 3)
        let baska = c.yanit(y("eski", "arama", "arıyoruz", 4))
        XCTAssertEqual(baska.adim, 0, "another call's answer never moves this one")
        XCTAssertEqual(baska.mesajlar.map(\.metin), ["Önceki çağrınız için: arıyoruz"])
        XCTAssertEqual(c.yanit(y(nil, "yolda", "x", 1)).adim, 0)
    }

    func testAWithdrawnCallWaitsForTheCorrectionsReceipt() {
        var i = c; i.iptal = "d1"
        XCTAssertNil(i.ulasti("a1", t(3)).aldi)
        XCTAssertEqual(i.ulasti("d1", t(3)).aldi, t(3))
        XCTAssertTrue(i.gecerli(t(3600))); XCTAssertFalse(i.gecerli(t(3602))); XCTAssertTrue(c.gecerli(t(3602)))
    }

    func testSurvivesTheDisk() throws {
        let d = c.yanit(y("a1", "", "Sizi duyduk; \"ses\" verin\n", 5))
        XCTAssertEqual(try JSONDecoder().decode(SonCagri.self, from: JSONEncoder().encode(d)), d)
        XCTAssertEqual(SonCagri.rapordan("{\"tur\":\"barinma\",\"kisi\":2,\"konum\":{}}", t(9), ["x"]), SonCagri(tur: "barinma", kisi: 2, zaman: t(9), idler: ["x"], konum: "var"))
        XCTAssertNil(SonCagri.rapordan("{bozuk", t(9), []))
    }
}
