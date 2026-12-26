#if os(iOS)
import Foundation
import KairoCore

/// Envelopes waiting for the next upload request; used on the main queue only.
private final class Kuyruk {
    var bekleyen: [(env: Bytes, done: (Bytes?) -> Void)] = []
    var zamanli = false, topluYok = false
}

/// The authority this phone sends emergency calls to, given as one code by the authority (112, AFAD, a municipality,
/// a pilot partner) and accepted only when a root built into the app approved it (KairoCore.KurumKodu).
struct Kurum {
    let pub: Bytes, signPub: Bytes, url: String, ad: String, code: String

    /// The production root (src/kurum-cli.js kok): its private half is kept offline.
    private static let kok = "KMrne+ak0Iqr3rLzZ9uI7Qic8fWv6o/Na2H15FF25So="

    /// A root trusted besides it, from the host app's Info.plist: tests and demos only.
    private static let kokler: [Bytes] = [kok, KairoMesh.bilgi("KairoMeshEkKok")].compactMap { Data(base64Encoded: $0) }.filter { $0.count == 32 }.map { Bytes($0) }

    /// Nil for a malformed code or one no trusted root approved (a fake code is never stored).
    init?(code: String) {
        guard let k = KurumKodu(code, kokler: Kurum.kokler) else { return nil }
        #if !DEBUG
        guard k.url.hasPrefix("https://") else { return nil } // calls never travel unencrypted to the server (as on Android)
        #endif
        pub = k.pub; signPub = k.signPub; url = k.url; ad = k.ad
        self.code = code.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static let oturum: URLSession = {
        let c = URLSessionConfiguration.ephemeral // nothing about a call is cached on disk
        c.timeoutIntervalForRequest = 20
        return URLSession(configuration: c)
    }()
    private let kuyruk = Kuyruk()

    /// Queues the envelope; calls back on the main queue with the 16-byte receipt, an empty one when the authority
    /// refused it for good (the node drops it), or nil to retry later. Calls queued within a quarter of a second go in
    /// one request (POST /v1/acil/toplu, as on Android). Call on the main queue.
    func upload(_ env: Bytes, _ done: @escaping (Bytes?) -> Void) {
        kuyruk.bekleyen.append((env, done))
        guard !kuyruk.zamanli else { return }
        kuyruk.zamanli = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { self.bosalt() }
    }

    private func bosalt() {
        let parti = Array(kuyruk.bekleyen.prefix(200))
        kuyruk.bekleyen.removeFirst(parti.count)
        kuyruk.zamanli = !kuyruk.bekleyen.isEmpty
        if kuyruk.zamanli { DispatchQueue.main.async { self.bosalt() } }
        if parti.count == 1 || kuyruk.topluYok { return parti.forEach { tek($0.env, $0.done) } }
        var govde = Data()
        for p in parti { let n = UInt32(p.env.count); govde.append(contentsOf: [24, 16, 8, 0].map { UInt8((n >> $0) & 255) }); govde.append(contentsOf: p.env) }
        gonder("/v1/acil/toplu", govde) { kod, data in
            if kod == 404 || kod == 405 { self.kuyruk.topluYok = true; return parti.forEach { self.tek($0.env, $0.done) } } // an older server
            guard kod == 200, let data, data.count == parti.count * 17 else { return parti.forEach { $0.done(nil) } }
            let b = Bytes(data)
            for (i, p) in parti.enumerated() { // [status][receipt 16]: 1 received, 2 refused for good, 0 retry later
                let durum = b[i * 17]
                p.done(durum == 1 ? Bytes(b[(i * 17 + 1)..<(i * 17 + 17)]) : durum == 2 ? [] : nil)
            }
        }
    }

    private func tek(_ env: Bytes, _ done: @escaping (Bytes?) -> Void) {
        gonder("/v1/acil", Data(env)) { kod, data in done(kod == 422 ? [] : kod == 200 && data?.count == 16 ? Bytes(data!) : nil) }
    }

    /// POST; calls back on the main queue with the status (nil: no connection) and the body.
    private func gonder(_ yol: String, _ govde: Data, _ bitti: @escaping (Int?, Data?) -> Void) {
        guard let u = URL(string: url + yol) else { return bitti(nil, nil) }
        var req = URLRequest(url: u)
        req.httpMethod = "POST"
        req.setValue("application/octet-stream", forHTTPHeaderField: "content-type")
        req.httpBody = govde
        Kurum.oturum.dataTask(with: req) { data, res, _ in DispatchQueue.main.async { bitti((res as? HTTPURLResponse)?.statusCode, data) } }.resume()
    }

    /// GET the authority's current signed announcements; calls back on the main queue.
    func announcements(_ done: @escaping ([Bytes]) -> Void) {
        guard let u = URL(string: url + "/v1/duyuru") else { return done([]) }
        Kurum.oturum.dataTask(with: URLRequest(url: u, timeoutInterval: 15)) { data, res, _ in
            var frames: [Bytes] = []
            if (res as? HTTPURLResponse)?.statusCode == 200, let data,
               let list = try? JSONSerialization.jsonObject(with: data) as? [String] {
                frames = list.compactMap { $0.unhex }
            }
            DispatchQueue.main.async { done(frames) }
        }.resume()
    }

    /// POST /v1/cevap (Node.cevapSor): the authority's answers to calls this phone made or carried; nil to ask again later.
    func cevaplar(_ sorgu: Bytes, _ done: @escaping ([Bytes]?) -> Void) {
        gonder("/v1/cevap", Data(sorgu)) { kod, data in
            guard kod == 200, let data, let l = try? JSONSerialization.jsonObject(with: data) as? [String] else { return done(nil) }
            done(l.compactMap { Data(base64Encoded: $0).map { Bytes($0) } })
        }
    }
}
#endif
