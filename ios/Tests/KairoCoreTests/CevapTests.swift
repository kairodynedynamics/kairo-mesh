import XCTest
@testable import KairoCore

// The way back (android CevapTest.kt, test/cevap.test.js): the authority's sealed answer reaches a caller without signal
// through a courier, its receipt reaches the authority, and only the authority can speak as itself.
final class CevapTests: XCTestCase {
    private var t: Int64 = 1_800_000_000_000
    private var afad: Identity!
    private var kimlik: [String: Identity] = [:], nodes: [String: Node] = [:], sira: [String] = []
    private var links = Set<String>(), online = Set<String>()
    private var queue: [() -> Void] = []
    private var gelen: [(String, Cevap)] = []
    private var sorgular: [[(String, Bytes)]] = []
    private var cevap: [String: Bytes] = [:], cagriOf: [String: Bytes] = [:], ozetOf: [String: String] = [:]

    private func paket(_ kimden: Identity, _ kime: Bytes, _ metin: String) throws -> Bytes {
        let receipt = (0..<16).map { UInt8(($0 + metin.utf8.count) & 255) }
        return cat(recipientTag(kime, t), sha256(receipt).sub(0, 16), try seal(kimden, kime, cat(receipt, be64(UInt64(t)), Array(metin.utf8))))
    }

    private func yap(_ n: String, eski: Node? = nil) -> Node {
        Node(identity: kimlik[n]!, send: { [unowned self] f in
            for m in self.sira where self.links.contains("\(n)>\(m)") { self.queue.append { self.nodes[m]!.receive(f) } }
        }, now: { [unowned self] in self.t }, delivered: eski?.delivered ?? [], authority: afad.pub, online: { [unowned self] in self.online.contains(n) },
        uplink: { [unowned self] env, done in
            let o = try! open(self.afad, env.sub(0, env.count - 8)), r = o.body.sub(0, 16)
            let id = sha256(env, sha256(r).sub(0, 16)).sub(0, 8).hex
            self.cagriOf[id] = o.senderPub; self.ozetOf[id] = sha256(r).sub(0, 8).hex
            done(r)
        }, cevapHatti: { [unowned self] b, done in
            let s = (0..<b.count / 24).map { (b.sub($0 * 24, $0 * 24 + 8).hex, b.sub($0 * 24 + 8, $0 * 24 + 24)) }
            self.sorgular.append(s)
            done(s.filter { $0.1.allSatisfy { $0 == 0 } }.compactMap { id, _ in
                guard let p = self.cagriOf[id] else { return nil }
                if self.cevap[p.hex] == nil { self.cevap[p.hex] = try! self.paket(self.afad, p, "#cevap1;1;\(self.ozetOf[id]!);yolda;Ekip yola çıktı; sesi duyun") }
                return self.cevap[p.hex]
            })
        }, onKurum: { [unowned self] in self.gelen.append((n, $0)) })
    }

    private func kur(_ names: [String]) throws {
        afad = try Identity.create(); sira = names
        for n in names { kimlik[n] = try Identity.create(); nodes[n] = yap(n) }
    }
    private func run(_ rounds: Int) {
        for _ in 0..<rounds { t += 2000; for n in sira { nodes[n]!.tick() }; while !queue.isEmpty { queue.removeFirst()() } }
    }
    private func meet(_ a: String, _ b: String) { links = ["\(a)>\(b)", "\(b)>\(a)"]; run(6); links = [] }

    func testTheAnswerComesBackThroughCouriersAndItsReceiptIsReported() throws {
        try kur(["ayse", "kurye", "yabanci"])
        let cagri = try nodes["ayse"]!.sendEmergency("{\"tur\":\"enkaz\"}")
        meet("ayse", "kurye")
        online = ["kurye"]; run(3)
        t += 6 * 60_000; run(1)
        online = []
        // the courier's app restarts: what it carries, watches and must report comes back from disk
        let eski = nodes["kurye"]!, yeni = yap("kurye", eski: eski)
        yeni.yukle(eski.kayit()); nodes["kurye"] = yeni
        XCTAssertEqual(eski.kayitIzi, yeni.kayitIzi)
        meet("kurye", "yabanci")
        XCTAssertEqual(gelen.count, 0)
        meet("yabanci", "ayse")
        XCTAssertEqual(gelen.map { $0.0 + ": " + $0.1.metin }, ["ayse: Ekip yola çıktı; sesi duyun"])
        XCTAssertEqual(gelen.first?.1.ses, true); XCTAssertEqual(gelen.first?.1.durum, "yolda"); XCTAssertEqual(gelen.first?.1.cagri, cagri)
        meet("yabanci", "kurye")
        online = ["kurye"]; t += 6 * 60_000; run(1)
        XCTAssertEqual(sorgular.last?.filter { $0.1.contains { $0 != 0 } }.count, 1)
        meet("kurye", "ayse")
        XCTAssertEqual(gelen.count, 1, "shown once")
    }

    func testTheCallersOwnPhoneAsksAndAStrangerCannotAnswer() throws {
        try kur(["ayse"])
        let ayse = nodes["ayse"]!
        ayse.cevapAl(try paket(try Identity.create(), ayse.pub, "#cevap1;1;;;dışarı çıkın"))
        for b in [Bytes(), Bytes(repeating: 0, count: 40), Bytes(repeating: 1, count: 400), Bytes(repeating: 0, count: 200_000)] { ayse.cevapAl(b) }
        XCTAssertEqual(gelen.count, 0)
        online = ["ayse"]
        try ayse.sendEmergency("{\"tur\":\"barinma\"}")
        for _ in 0..<4 { t += 61_000; run(1) }
        XCTAssertEqual(gelen.count, 1)
        t += 3 * dayMs + 61_000; run(1)
        let n = sorgular.count
        t += 600_000; run(1)
        XCTAssertEqual(sorgular.count, n, "stops asking after three days")
    }
}
