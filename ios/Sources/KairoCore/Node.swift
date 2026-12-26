import Foundation

// Port of android/.../core/Node.kt. Frame layouts, limits and hand-over rules are identical; see src/node.js.
// Not thread-safe: callers serialise access. Every frame field is length-checked before it is read,
// because an out-of-range index traps in Swift instead of throwing.

private let HELLO: UInt8 = 1, SCORE: UInt8 = 2, DATA: UInt8 = 3, ACK: UInt8 = 4, NOTICE: UInt8 = 5
private let MINE = 4
private let SYM = 400
private let MAX_K = 164
private let MAX_STORE = 40, MAX_PARTIAL = 16, MAX_TOKENS = 8, HELLO_SLOTS = 24, MAX_SEEN = 1000
private let STRANGER_STORE = MAX_STORE / 2, STRANGER_PARTIAL = MAX_PARTIAL / 2
// Unfinished transfers have three separate quotas (partialRoom). NOTICE_BUDGET: signatures checked per tick.
private let ACIL_PARTIAL = 8, NOTICE_BUDGET = 160
private let SCORE_BUDGET = 48, DATA_BUDGET = 400
private let TTL_MS = dayMs, SKEW_MS: Int64 = 3_600_000, PARTIAL_MS: Int64 = 60_000
private let HALF_LIFE_MS = 7_200_000.0, REENCOUNTER_MS: Int64 = 300_000
private let KURUM = "#kurum", ACIL_TOKENS = 8, ACIL_STORE = 24
// Machine notices ("#cim1;…", "#kitiptal1;…", see src/node.js) have their own table; a failed upload waits this long
private let MAX_MAKINE = 128, UPLOAD_RETRY_MS: Int64 = 30_000
// The way back (cevapSor): how long a delivered call is asked about, how many of others' calls, and how often
private let IZLE_MS = 3 * dayMs, IZLE_BASKA_MS: Int64 = 6 * 3_600_000, IZLE_BASKA = 32
private let CEVAP_KENDI_MS: Int64 = 60_000, CEVAP_BASKA_MS: Int64 = 300_000
private let MAX_NOTICES = 32, NOTICE_TEXT = 600, NOTICE_EVERY_MS: Int64 = 60_000, NOTICES_PER_TICK = 2

/// A Çağrı İşlem Merkezi the authority announced ("#cim1" notice): its own sealing key and its area.
public struct Cim { public let id: String; public let pub: Bytes; public let enlem: Double; public let boylam: Double; public let yaricapKm: Double; public let ad: String }

/// An announcement from the authority, after its signature checked out.
public struct Notice { public let id: String; public let issued: Int64; public let expires: Int64; public let text: String }

/// The authority's answer to one of my calls. `cagri`: the id `sendEmergency` returned, or nil when the call is no longer
/// known here; `ses`: the phone should ring so that rescuers nearby hear it.
public struct Cevap {
    public let cagri: String?, ses: Bool, durum: String, metin: String, zaman: Int64
    public init(cagri: String?, ses: Bool, durum: String, metin: String, zaman: Int64) {
        self.cagri = cagri; self.ses = ses; self.durum = durum; self.metin = metin; self.zaman = zaman
    }
}

private func blind(_ value: Bytes, _ eid: Bytes) -> Bytes { sha256(value, eid).sub(0, 8) }
private func proofOf(_ env: Bytes, _ eid: Bytes) -> Bytes { sha256(env, "ack", eid).sub(0, 16) }
private func knows(_ tag: Bytes, _ eid: Bytes) -> Bytes { sha256(tag, "knows", eid).sub(0, 8) }

/// Insertion-ordered map: eviction and announcement order must match the other ports.
struct Ordered<V> {
    private(set) var keys: [String] = []
    private var dict: [String: V] = [:]
    var count: Int { keys.count }
    var values: [V] { keys.map { dict[$0]! } }
    var pairs: [(String, V)] { keys.map { ($0, dict[$0]!) } }
    subscript(key: String) -> V? {
        get { dict[key] }
        set {
            if let v = newValue {
                if dict[key] == nil { keys.append(key) }
                dict[key] = v
            } else if dict.removeValue(forKey: key) != nil {
                keys.removeAll { $0 == key }
            }
        }
    }
    mutating func removeAll(where drop: (V) -> Bool) {
        var kept: [String] = []
        for key in keys { if drop(dict[key]!) { dict[key] = nil } else { kept.append(key) } }
        keys = kept
    }
}

private struct Held { let frame: Bytes, n: Notice; var sent: Int64 = .min / 2; var expires: Int64 { n.expires } }
private protocol Trust { var trusted: Bool { get }; var own: Bool { get } }

private final class Msg: Trust {
    let id: Bytes, tag: Bytes, rh: Bytes, env: Bytes
    var tokens: Int
    let at: Int64, own: Bool, trusted: Bool, acil: Bool
    var uploading = false
    /// No upload before this time: an envelope a ÇİM keeps for the centre is not resent every tick.
    var bekle: Int64 = 0
    /// For the ÇİM copy of a call: the id sendEmergency returned, which its delivery is reported under.
    var ana: String?
    /// My own call sent before I knew a ÇİM for its place: what its ÇİM copy needs, once a ÇİM notice comes.
    var kopya: (body: Bytes, receipt: Bytes, enlem: Double, boylam: Double)?
    init(_ id: Bytes, _ tag: Bytes, _ rh: Bytes, _ env: Bytes, tokens: Int, at: Int64, own: Bool, trusted: Bool, acil: Bool = false) {
        self.id = id; self.tag = tag; self.rh = rh; self.env = env; self.tokens = tokens; self.at = at; self.own = own
        self.trusted = trusted; self.acil = acil
    }
}

private enum Sinif {
    case kisi, acil, yabanci
    var kota: Int { switch self { case .kisi: return MAX_PARTIAL; case .acil: return ACIL_PARTIAL; case .yabanci: return STRANGER_PARTIAL } }
}
private final class Partial {
    let dec: Decoder, at: Int64, sinif: Sinif
    init(_ dec: Decoder, _ at: Int64, _ sinif: Sinif) { self.dec = dec; self.at = at; self.sinif = sinif }
}

public final class Node {
    private let identity: Identity
    private let send: (Bytes) -> Void
    private let onMessage: (String, String) -> Void
    private let now: () -> Int64
    private let copies: Int
    // Emergency relay (see src/node.js): reports sealed to the authority's key, uploaded by whichever phone has internet.
    private let authority: Bytes?
    private let online: () -> Bool
    /// Uploads an envelope; calls back with the authority's receipt, or nil to retry later. The callback must run
    /// on the same serial queue as every other call into this node.
    private let uplink: ((Bytes, @escaping (Bytes?) -> Void) -> Void)?
    private let onEmergencyDelivered: (String) -> Void
    private let authoritySign: Bytes?
    private let downlink: ((@escaping ([Bytes]) -> Void) -> Void)?
    private let onAnnouncement: (Notice) -> Void
    private var notices = Ordered<Held>()
    private var makine = Ordered<Held>()
    /// `cim` nil: the ÇİM was withdrawn ("#cim1;<id>;-"); kept until it expires so an older notice cannot bring it back.
    private var cimKayit: [String: (cim: Cim?, issued: Int64, expires: Int64)] = [:]
    private var cimSurum = 0, kopyaSurum = 0
    private var tagOnbellek: (gun: Int64, surum: Int, l: [Bytes]) = (.min, -1, [])
    private var lastDownlink = Int64.min / 2
    // delivered calls whose answer this phone asks for; and answers it brought, whose receipt it reports back once known
    private struct Izlenen { let own: Bool, t: Int64, ana: String }
    private var izlenen = Ordered<Izlenen>()
    private var cevaplar = Ordered<Bool>()
    private var sonCevap = Int64.min / 2
    private let cevapHatti: ((Bytes, @escaping ([Bytes]?) -> Void) -> Void)?
    private let onKurum: (Cevap) -> Void

    private var contacts = Ordered<Bytes>()
    private var recognition = Ordered<Bytes>()
    private var store = Ordered<Msg>()
    private var partial = Ordered<Partial>()
    private var pending: [String: Int] = [:]
    private var seen = Ordered<Bytes>()
    // mail I carried and saw delivered: passing the receipt on stops the sender and other couriers carrying it.
    // Kept apart from `seen` so a flood of genuine receipts cannot push my own deliveries out and reopen replays.
    private var cleared = Ordered<Bytes>()
    private var score: [String: (p: Double, t: Int64)] = [:]
    private var burst = Set<String>()
    private var cursor = 0
    private var scoreBudget = SCORE_BUDGET
    private var dataBudget = DATA_BUDGET
    private var noticeBudget = NOTICE_BUDGET
    private let myRk: Bytes
    // peer id -> delivered handles blinded for that peer; rebuilding it costs a hash per entry on every HELLO
    private var doneCache: [String: [String: (Bytes, Bytes)]] = [:]

    /// False on low battery: the phone still sends and receives its own mail but takes on nobody else's.
    public var relay = true

    /// `delivered` is what a previous run returned from `delivered`: persist it so a restart does not reopen replays.
    public init(identity: Identity, send: @escaping (Bytes) -> Void, onMessage: @escaping (String, String) -> Void = { _, _ in },
                now: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }, copies: Int = 4,
                delivered: [(String, String)] = [],
                authority: Bytes? = nil, online: @escaping () -> Bool = { false },
                uplink: ((Bytes, @escaping (Bytes?) -> Void) -> Void)? = nil,
                onEmergencyDelivered: @escaping (String) -> Void = { _ in },
                authoritySign: Bytes? = nil, downlink: ((@escaping ([Bytes]) -> Void) -> Void)? = nil,
                onAnnouncement: @escaping (Notice) -> Void = { _ in },
                cevapHatti: ((Bytes, @escaping ([Bytes]?) -> Void) -> Void)? = nil, onKurum: @escaping (Cevap) -> Void = { _ in }) {
        self.cevapHatti = cevapHatti; self.onKurum = onKurum
        self.identity = identity; self.send = send; self.onMessage = onMessage; self.now = now; self.copies = copies
        self.authority = authority; self.online = online; self.uplink = uplink; self.onEmergencyDelivered = onEmergencyDelivered
        self.authoritySign = authoritySign; self.downlink = downlink; self.onAnnouncement = onAnnouncement
        myRk = recognitionKey(identity.pub)
        for (key, receipt) in delivered { if let r = receipt.unhex { seen[key] = r } }
    }

    private func eid() -> Bytes { ephemeralId(myRk, now()) }
    private func isMe(_ id: Bytes) -> Bool { same(id, eid()) || same(id, ephemeralId(myRk, now() - epochMs)) }
    private func tagsOf(_ pub: Bytes) -> [Bytes] { [recipientTag(pub, now()), recipientTag(pub, now() - dayMs)] }
    private func known(_ peer: Bytes) -> Bool { recognise(peer, recognition.pairs, now()) != nil }
    // The authority's key and the keys of the ÇİMs it announced: emergency mail to any of them is carried, uploaded and
    // counted as the authority's (a ÇİM is the authority's own centre at a disaster site).
    private func kurumPubs() -> [Bytes] {
        guard let a = authority else { return [] }
        return [a] + cimler.map { $0.pub }
    }
    private func kurumTaglari() -> [Bytes] {
        let gun = now() / dayMs
        if tagOnbellek.gun != gun || tagOnbellek.surum != cimSurum { tagOnbellek = (gun, cimSurum, kurumPubs().flatMap(tagsOf)) }
        return tagOnbellek.l
    }
    private func isKurumTag(_ tag: Bytes) -> Bool { kurumTaglari().contains { same($0, tag) } }
    private func gateway() -> Bool { authority != nil && uplink != nil && online() }

    public var pub: Bytes { identity.pub }
    public var carrying: Int { store.count }
    public var copiesHeld: Int { store.values.reduce(0) { $0 + $1.tokens } }
    public var delivered: [(String, String)] { seen.pairs.map { ($0.0, $0.1.hex) } }
    public var noticeFrames: [Bytes] { (notices.values + makine.values).map { $0.frame } }
    /// The announcements to show now, newest first.
    public var duyurular: [Notice] { let t = now(); return notices.values.map { $0.n }.filter { $0.expires > t }.sorted { $0.issued > $1.issued } }
    /// The ÇİMs the authority announced that are still valid.
    public var cimler: [Cim] { let t = now(); return cimKayit.keys.sorted().compactMap { k in cimKayit[k]!.expires > t ? cimKayit[k]!.cim : nil } }

    /// The ÇİM a call belongs to: the nearest one whose radius covers the caller (the server's rule), or nil.
    public static func cimBul(_ cimler: [Cim], _ enlem: Double, _ boylam: Double) -> Cim? {
        guard enlem.isFinite, boylam.isFinite else { return nil }
        let r = Double.pi / 180
        var en: (Cim, Double)?
        for c in cimler {
            let a = pow(sin((c.enlem - enlem) * r / 2), 2) + cos(enlem * r) * cos(c.enlem * r) * pow(sin((c.boylam - boylam) * r / 2), 2)
            let d = 6371 * 2 * asin(a.squareRoot())
            if d <= c.yaricapKm, d < (en?.1 ?? .greatestFiniteMagnitude) { en = (c, d) }
        }
        return en?.0
    }

    /// Everything carried and the receipts seen for carried mail, as text for the app to keep on disk (see Node.kt
    /// `kayit`): iOS ending the app must not drop calls strangers handed over. `kayitIzi` changes whenever this does.
    public func kayit() -> String {
        var s = ""
        // machine notices first: on restore they say which ÇİM copies are emergency mail
        for n in makine.values + notices.values { s += "n \(n.frame.hex)\n" }
        for m in store.values { s += "m \(m.id.hex) \(m.tag.hex) \(m.rh.hex) \(m.env.hex) \(m.tokens) \(m.at) \(m.own) \(m.trusted) \(m.acil)" + (m.ana.map { " \($0)" } ?? "") + "\n" }
        for (k, m) in store.pairs { if let o = m.kopya { s += "k \(k) \(o.receipt.hex) \(o.body.hex) \(o.enlem) \(o.boylam)\n" } }
        for (k, r) in cleared.pairs { s += "c \(k) \(r.hex)\n" }
        for (k, i) in izlenen.pairs { s += "i \(k) \(i.own) \(i.t) \(i.ana)\n" }
        for k in cevaplar.keys { s += "v \(k)\n" }
        return s
    }
    public var kayitIzi: String { store.pairs.map { "\($0.0):\($0.1.tokens)" }.joined(separator: ",") + "|\(cleared.count)|\((makine.keys + notices.keys).joined(separator: ","))|\(store.values.filter { $0.kopya != nil }.count)|\(izlenen.keys.joined(separator: ","))|\(cevaplar.keys.joined(separator: ","))" }
    /// Own emergency envelopes still on their way to this node's authority.
    public var kendiAcil: Int { store.values.filter { $0.own && $0.acil && isKurumTag($0.tag) }.count }

    /// Restores what `kayit` wrote; expired envelopes go on the next `tick`. Unreadable lines are skipped. If the
    /// authority changed since, the caller's own envelopes for the old one are dropped (the app sends its pending
    /// call to the new one) and strangers' are carried but not uploaded here (see Node.kt `yukle`).
    public func yukle(_ kayit: String) {
        // notices are checked again (signature, expiry) like any frame heard on the radio
        for satir in kayit.split(separator: "\n") where satir.hasPrefix("n ") { noticeBudget = NOTICE_BUDGET; if let f = String(satir.dropFirst(2)).unhex { onNotice(f) } }
        for satir in kayit.split(separator: "\n") {
            let p = satir.split(separator: " ").map(String.init)
            if p.first == "m", p.count == 10 || p.count == 11, store[p[1]] == nil, store.count < MAX_STORE,
               let id = p[1].unhex, let tag = p[2].unhex, let rh = p[3].unhex, let env = p[4].unhex,
               let tokens = Int(p[5]), let at = Int64(p[6]) {
                let buKurum = isKurumTag(tag), own = p[7] == "true", acil = p[9] == "true"
                if own && acil && !buKurum { continue }
                let m = Msg(id, tag, rh, env, tokens: min(max(tokens, 1), MAX_TOKENS), at: at,
                            own: own, trusted: p[8] == "true", acil: acil && buKurum)
                if p.count == 11 { m.ana = p[10] }
                store[p[1]] = m
            } else if p.first == "c", p.count == 3, let r = p[2].unhex {
                remember(&cleared, p[1], r)
            } else if p.first == "k", p.count == 6, let m = store[p[1]], m.own, m.acil, let receipt = p[2].unhex, let body = p[3].unhex,
                      let enlem = Double(p[4]), let boylam = Double(p[5]) {
                m.kopya = (body, receipt, enlem, boylam)
            } else if p.first == "i", p.count == 5, p[1].unhex?.count == 8, let t = Int64(p[3]) {
                izlenen[p[1]] = Izlenen(own: p[2] == "true", t: t, ana: p[4])
            } else if p.first == "v", p.count == 2, p[1].unhex?.count == 8 {
                cevaplar[p[1]] = true
            }
        }
    }

    public func addContact(_ name: String, _ pub: Bytes) throws {
        guard pub.count == 32 else { throw KairoError.malformed }
        contacts[name] = pub
        recognition[name] = recognitionKey(pub)
    }

    private func decayed(_ s: (p: Double, t: Int64)) -> Double { s.p * pow(0.5, Double(now() - s.t) / HALF_LIFE_MS) }
    private func met(_ name: String) {
        let s = score[name]
        if let s = s, now() - s.t < REENCOUNTER_MS { return }
        let p = s.map(decayed) ?? 0
        score[name] = (p + (1 - p) * 0.75, now())
    }
    private func lookup(_ matches: (Bytes) -> Bool) -> (tag: Bytes?, q: Int) {
        // The authority counts as a contact everyone has; "meeting" it means having had internet.
        for (name, pub) in contacts.pairs + kurumPubs().map({ (KURUM, $0) }) {
            for tag in tagsOf(pub) where matches(tag) {
                return (tag, score[name].map { Int((decayed($0) * 3).rounded()) } ?? 0)
            }
        }
        return (nil, 0)
    }

    private func makeRoom<V: Trust>(_ table: inout Ordered<V>, _ max: Int, _ strangerMax: Int, _ trusted: Bool) -> Bool {
        let strangers = table.pairs.filter { !$0.1.trusted }.map { $0.0 }
        if table.count < max && (trusted || strangers.count < strangerMax) { return true }
        guard let victim = strangers.first ?? (trusted ? table.pairs.first { !$0.1.own }?.0 : nil) else { return false }
        table[victim] = nil
        return true
    }

    /// Makes room for a new unfinished transfer (see src/node.js partialRoom): anyone can put the authority's tag on a
    /// frame, so people I know, emergencies and strangers each have their own quota, and inside it the transfer with
    /// the fewest packets goes first.
    private func partialRoom(_ sinif: Sinif) {
        let ayni = partial.pairs.filter { $0.1.sinif == sinif }
        if ayni.count >= sinif.kota, let kurban = ayni.min(by: { $0.1.dec.rank < $1.1.dec.rank }) { partial[kurban.0] = nil }
    }

    private func remember(_ table: inout Ordered<Bytes>, _ key: String, _ receipt: Bytes) {
        if table.count >= MAX_SEEN, let first = table.keys.first { table[first] = nil }
        table[key] = receipt
        doneCache = [:]
    }

    private func doneFor(_ peer: Bytes) -> [String: (Bytes, Bytes)] {
        if let done = doneCache[peer.hex] { return done }
        if doneCache.count >= 16 { doneCache = [:] } // peers rotate their ids every 15 minutes
        var done: [String: (Bytes, Bytes)] = [:]
        for (key, receipt) in seen.pairs + cleared.pairs { if let id = key.unhex { done[blind(id, peer).hex] = (id, receipt) } }
        doneCache[peer.hex] = done
        return done
    }

    private func ack(_ to: Bytes, _ id: Bytes, _ proof: Bytes) { send(cat(u8(Int(ACK)), eid(), to, id, proof)) }

    /// Drops a carried or own message whose receipt checks out, and remembers the receipt to pass on.
    @discardableResult private func settle(_ key: String, _ receipt: Bytes) -> Bool {
        guard let m = store[key], receipt.count == 16, same(sha256(receipt).sub(0, 16), m.rh) else { return false }
        store[key] = nil
        remember(&cleared, key, receipt)
        if m.acil { izle(key, own: m.own, ana: m.ana ?? key) }
        // a call's two copies (sendEmergency) travel on their own; the caller hears of either under one id
        if m.own && m.acil { onEmergencyDelivered(m.ana ?? key) }
        return true
    }

    private func receiptFor(_ key: String) -> Bytes? { seen[key] ?? cleared[key] }

    private func izle(_ key: String, own: Bool, ana: String) {
        izlenen[key] = Izlenen(own: own, t: now(), ana: ana)
        let baska = izlenen.pairs.filter { !$0.1.own }
        if baska.count > IZLE_BASKA { izlenen[baska[0].0] = nil }
    }

    /// Asks the authority for answers: one 24-byte record each, [id 8][receipt 16]: a call's id with a zero receipt asks,
    /// an answer's id with its receipt reports it read.
    private func cevapSor() {
        guard let hat = cevapHatti else { return }
        let t = now()
        izlenen.removeAll { t - $0.t > ($0.own ? IZLE_MS : IZLE_BASKA_MS) }
        let okunan = cevaplar.keys.filter { receiptFor($0) != nil }.prefix(200) // one query holds 256 records
        let ara = !okunan.isEmpty || izlenen.values.contains { $0.own } ? CEVAP_KENDI_MS : CEVAP_BASKA_MS
        if (izlenen.count == 0 && okunan.isEmpty) || t - sonCevap < ara { return }
        sonCevap = t
        var sorgu = Bytes()
        for k in okunan { if let id = k.unhex, let r = receiptFor(k) { sorgu += id + r } }
        for k in izlenen.keys.suffix(256 - okunan.count) { if let id = k.unhex { sorgu += id + Bytes(repeating: 0, count: 16) } }
        hat(sorgu) { [weak self] l in
            guard let self, let l else { return }
            for k in okunan { self.cevaplar[k] = nil }
            for b in l { self.cevapAl(b) } // a malformed bundle is skipped
        }
    }

    /// Which of my calls an answer is about: `ref` is the start of the call's receipt hash, the same for both its copies.
    private func cagriBul(_ ref: String) -> String? {
        if let (k, m) = store.pairs.first(where: { $0.1.own && $0.1.acil && $0.1.rh.hex.hasPrefix(ref) }) { return m.ana ?? k }
        return izlenen.pairs.first { k, x in x.own && (receiptFor(k).map { sha256($0).hex.hasPrefix(ref) } ?? false) }?.1.ana
    }

    /// Takes an answer to carry, [recipient tag 16][receipt hash 16][envelope], from the authority. Mine is opened here;
    /// another caller's travels like any mail, sealed to that caller.
    public func cevapAl(_ b: Bytes) {
        guard b.count >= 32 + 352, (b.count - 32 + 4 + SYM - 1) / SYM <= MAX_K else { return }
        let tag = b.sub(0, 16), rh = b.sub(16, 32), env = b.sub(32, b.count)
        let id = sha256(env, rh).sub(0, 8), key = id.hex
        guard store[key] == nil, receiptFor(key) == nil else { return }
        if tagsOf(identity.pub).contains(where: { same($0, tag) }) { if oku(env, key) != nil { cevaplar[key] = true }; return }
        guard makeRoom(&store, MAX_STORE, STRANGER_STORE, false) else { return }
        cevaplar[key] = true
        if cevaplar.count > MAX_SEEN, let ilk = cevaplar.keys.first { cevaplar[ilk] = nil }
        store[key] = Msg(id, tag, rh, env, tokens: MAX_TOKENS, at: now(), own: false, trusted: false)
    }

    private func upload(_ key: String, _ m: Msg) {
        guard let up = uplink, !m.uploading, now() >= m.bekle else { return }
        // my own call's ÇİM copy goes up only after the authority's copy was turned away (see src/node.js)
        if let a = m.ana, (store[a]?.bekle ?? 0) <= 0 { return }
        m.uploading = true
        up(m.env) { [weak self] receipt in
            guard let self else { return }
            // an empty receipt: the authority refused the envelope for good (see src/node.js): stop carrying it
            if let r = receipt, r.isEmpty { self.store[key] = nil }
            else if let r = receipt, self.settle(key, r) { self.ack(Bytes(repeating: 0, count: 8), m.id, r) }
            else { m.uploading = false; m.bekle = self.now() + UPLOAD_RETRY_MS }
        }
    }

    private func onHello(_ b: Bytes) {
        let from = b.sub(1, 9)
        let n = Int(b[9])
        guard n <= HELLO_SLOTS, b.count == 10 + n * 16, !isMe(from) else { return }
        yakinlar[from.hex] = now()
        if let name = recognise(from, recognition.pairs, now()) { met(name) }
        if n == 0 { return }
        let have = Set(store.values.map { blind($0.id, from).hex })
        let done = doneFor(from)
        var mine = Set(tagsOf(identity.pub).map { blind($0, from).hex })
        // A phone with internet answers for the authority: it will upload the envelope at once.
        if gateway() { mine.formUnion(kurumTaglari().map { blind($0, from).hex }) }
        for i in 0..<n {
            let h = b.sub(10 + i * 16, 18 + i * 16)
            let bt = b.sub(18 + i * 16, 26 + i * 16)
            if have.contains(h.hex) { continue }
            if let d = done[h.hex] { ack(from, d.0, d.1); continue }
            let forMe = mine.contains(bt.hex)
            if !forMe && !relay { continue }
            scoreBudget -= 1
            if scoreBudget < 0 { return }
            let hit = forMe ? (tag: nil, q: MINE) : lookup { same(blind($0, from), bt) }
            let proof = hit.tag.flatMap { hit.q > 0 ? knows($0, from) : nil } ?? Bytes(repeating: 0, count: 8)
            send(cat(u8(Int(SCORE)), eid(), from, h, u8(hit.q), proof))
        }
    }

    private func onScore(_ b: Bytes) {
        guard b.count == 34, isMe(b.sub(9, 17)) else { return }
        let to = b.sub(9, 17)
        let from = b.sub(1, 9)
        let h = b.sub(17, 25)
        let q = Int(b[25])
        guard q <= MINE, let m = store.values.first(where: { same(blind($0.id, to), h) }) else { return }
        let key = m.id.hex + from.hex
        if burst.contains(key) { return }
        var give = 0
        if q != MINE {
            let mq = lookup { same($0, m.tag) }.q
            // Emergency mail goes to anyone willing to carry it.
            let friend = m.acil || known(from) || (q > 0 && same(knows(m.tag, to), b.sub(26, 34)))
            if m.tokens > 1 {
                give = q + mq > 0 ? min(m.tokens - 1, Int((Double(m.tokens) * Double(q) / Double(q + mq)).rounded())) : m.tokens >> 1
                if !friend { give = min(give, m.tokens >> 1) }
            } else {
                give = friend && !m.own && q > mq ? 1 : 0
            }
            if give < 1 { return }
        }
        guard let enc = try? Encoder(m.env, symbolSize: SYM), dataBudget >= enc.k + 2 else { return }
        dataBudget -= enc.k + 2
        burst.insert(key)
        let retry = pending[key] != nil
        pending[key] = give
        let head = cat(u8(Int(DATA)), eid(), from, m.id, m.tag, m.rh, u8(give, enc.k >> 8, enc.k & 255))
        for i in 0..<enc.k + 2 {
            // First attempt sends the plain fragments; retries send fresh combinations so nothing is a duplicate.
            let seed = !retry && i < enc.k ? UInt64(i) : UInt64(enc.k) + UInt64.random(in: 0..<(0x1_0000_0000 - UInt64(MAX_K) - 1))
            send(cat(head, be32(seed), enc.packet(seed)))
        }
    }

    private func onData(_ b: Bytes) {
        guard b.count == 64 + SYM, isMe(b.sub(9, 17)) else { return }
        let from = b.sub(1, 9)
        let id = b.sub(17, 25)
        let key = id.hex
        let tag = b.sub(25, 41)
        let rh = b.sub(41, 57)
        let tokens = Int(b[57])
        let k = b.u16(58)
        if store[key] != nil { return }
        if let receipt = seen[key] ?? cleared[key] { return ack(from, id, receipt) }
        let forMe = { self.tagsOf(self.identity.pub).contains(where: { same($0, tag) }) }
        let acil = isKurumTag(tag)
        if !relay && !forMe() && !(acil && gateway()) { return }
        let trusted = known(from) || acil
        let p: Partial
        if let existing = partial[key] {
            p = existing
        } else {
            guard (1...MAX_K).contains(k), let dec = try? Decoder(k, symbolSize: SYM) else { return }
            let sinif: Sinif = known(from) ? .kisi : acil ? .acil : .yabanci
            partialRoom(sinif)
            p = Partial(dec, now(), sinif)
            partial[key] = p
        }
        p.dec.add(b.u32(60), b.sub(64, b.count))
        guard p.dec.done else { return }
        partial[key] = nil
        guard let env = try? p.dec.result(), same(sha256(env, rh).sub(0, 8), id) else { return } // corrupted or forged packets
        if acil && !(workFresh(env, now()) && hasWork(env)) { return }
        if !forMe() {
            if acil { // others' emergency mail has its own quota; when full, the oldest one makes room
                let others = store.pairs.filter { $0.1.acil && !$0.1.own }
                if others.count >= ACIL_STORE, let oldest = others.min(by: { $0.1.at < $1.1.at }) { store[oldest.0] = nil }
            }
            guard makeRoom(&store, MAX_STORE, STRANGER_STORE, trusted) else { return }
            let m = Msg(id, tag, rh, env, tokens: min(max(tokens, 1), MAX_TOKENS), at: now(), own: false, trusted: trusted, acil: acil)
            store[key] = m
            ack(from, id, proofOf(env, eid()))
            if acil && gateway() { upload(key, m) }
            return
        }
        if let receipt = oku(env, key) { ack(from, id, receipt) }
    }

    /// Opens mail for me and hands it to the app. Returns its receipt, or nil when it is not accepted.
    private func oku(_ env: Bytes, _ key: String) -> Bytes? {
        guard let msg = try? open(identity, env), msg.body.count >= 24 else { return nil }
        // compared against bounds, not subtracted: a sender-chosen timestamp must not overflow the arithmetic
        let sentAt = msg.body.u64(16), t = now()
        guard t > TTL_MS + SKEW_MS, sentAt >= UInt64(t - TTL_MS - SKEW_MS), sentAt <= UInt64(t + SKEW_MS) else { return nil }
        let receipt = msg.body.sub(0, 16)
        let text = String(decoding: msg.body[24...], as: UTF8.self)
        // "#cevap1;<1: ring>;<ref>;<durum>;<metin>": the authority's answer to my call. One from a key I do not know as the
        // authority's gets no receipt: the ÇİM's own notice may still be on its way, and the couriers keep it until then.
        let p = text.split(separator: ";", maxSplits: 4, omittingEmptySubsequences: false).map(String.init)
        let cevap = p.count == 5 && p[0] == "#cevap1" && (p[1] == "0" || p[1] == "1")
        if cevap, !kurumPubs().contains(where: { same($0, msg.senderPub) }) { return nil }
        remember(&seen, key, receipt)
        if cevap {
            onKurum(Cevap(cagri: p[2].count == 16 ? cagriBul(p[2]) : nil, ses: p[1] == "1", durum: p[3], metin: p[4], zaman: Int64(sentAt)))
            return receipt
        }
        let sender = contacts.pairs.first { same($0.1, msg.senderPub) }?.0 ?? "unknown:" + msg.senderPub.hex.prefix(8)
        onMessage(sender, text)
        return receipt
    }

    private func onAck(_ b: Bytes) {
        guard b.count == 41 else { return }
        let from = b.sub(1, 9)
        let proof = b.sub(25, 41)
        let key = b.sub(17, 25).hex
        guard let m = store[key] else { return }
        // Anyone may relay a receipt: only the recipient could have produced it.
        if settle(key, proof) { return }
        guard isMe(b.sub(9, 17)), let give = pending[key + from.hex], give != 0, same(proofOf(m.env, from), proof) else { return }
        pending[key + from.hex] = nil
        if m.tokens > 1 { m.tokens -= min(give, m.tokens - 1) } else if !m.own { store[key] = nil }
    }

    @discardableResult public func sendMessage(_ name: String, _ text: String) throws -> String {
        guard let pub = contacts[name] else { throw KairoError.unknownContact }
        return try post(pub, Array(text.utf8), copies, acil: false)
    }

    /// `reportJson`: the structured emergency record (triage fields, GPS location). Returns the message id;
    /// `onEmergencyDelivered(id)` fires when the authority has it. Takes under a second (proof of work).
    /// `cim`: the key of the ÇİM whose area the caller is in (`cimBul`). The call goes out twice, sealed to the
    /// authority and to the ÇİM, with one receipt: the ÇİM reads it without internet and holds no key that opens anyone
    /// else's calls. `konum` (enlem, boylam): no ÇİM is known for this place yet; if one is announced while the call
    /// is on its way, the call gets its ÇİM copy then.
    @discardableResult public func sendEmergency(_ reportJson: String, cim: Bytes? = nil, konum: (Double, Double)? = nil) throws -> String {
        guard let pub = authority else { throw KairoError.unknownContact }
        let body = Array(reportJson.utf8), receipt = Node.yeniMakbuz()
        let id = try post(pub, body, ACIL_TOKENS, acil: true, receipt: receipt)
        if let cim { _ = try? post(cim, body, ACIL_TOKENS, acil: true, receipt: receipt, ana: id) } // the authority's copy is on its way
        else if let konum { store[id]?.kopya = (body, receipt, konum.0, konum.1) }
        return id
    }

    private static func yeniMakbuz() -> Bytes {
        var rng = SystemRandomNumberGenerator()
        return (0..<16).map { _ in UInt8.random(in: 0...255, using: &rng) }
    }

    private func post(_ pub: Bytes, _ body: Bytes, _ tokens: Int, acil: Bool, receipt: Bytes = Node.yeniMakbuz(), ana: String? = nil) throws -> String {
        let rh = sha256(receipt).sub(0, 16)
        let sealed = try seal(identity, pub, cat(receipt, be64(UInt64(now())), body))
        let env = acil ? addWork(sealed, timeMs: now()) : sealed
        guard (env.count + 4 + SYM - 1) / SYM <= MAX_K else { throw KairoError.tooLarge }
        guard makeRoom(&store, MAX_STORE, STRANGER_STORE, true) else { throw KairoError.outboxFull }
        let id = sha256(env, rh).sub(0, 8)
        let m = Msg(id, recipientTag(pub, now()), rh, env, tokens: tokens, at: now(), own: true, trusted: true, acil: acil)
        m.ana = ana
        store[id.hex] = m
        return id.hex
    }

    // NOTICE: [5][id 8][issued 8][expires 8][len 2][text][sig 64]; signed over everything before the signature.
    private func onNotice(_ b: Bytes) {
        guard let signer = authoritySign, b.count >= 27 + 64 else { return }
        let len = b.u16(25)
        guard len <= NOTICE_TEXT, b.count == 27 + len + 64 else { return }
        let key = b.sub(1, 9).hex
        guard notices[key] == nil, makine[key] == nil else { return }
        let issued = b.u64(9), expires = b.u64(17), t = now()
        guard expires <= UInt64(Int64.max), issued <= UInt64(Int64.max) else { return }
        guard Int64(expires) > t, Int64(issued) <= t + SKEW_MS else { return }
        noticeBudget -= 1
        guard !geriCekildi(key), noticeBudget >= 0 else { return } // forged notices must not keep the processor busy
        guard verifySignature(signer, b.sub(0, 27 + len), b.sub(27 + len, b.count)) else { return }
        let text = String(decoding: b[27..<(27 + len)], as: UTF8.self)
        let n = Notice(id: key, issued: Int64(issued), expires: Int64(expires), text: text)
        func koy(_ tablo: inout Ordered<Held>, _ sinir: Int) -> Bool {
            if tablo.count >= sinir {
                guard let soonest = tablo.pairs.min(by: { $0.1.expires < $1.1.expires }), soonest.1.expires <= Int64(expires) else { return false }
                tablo[soonest.0] = nil
            }
            tablo[key] = Held(frame: b, n: n)
            return true
        }
        guard text.hasPrefix("#") ? koy(&makine, MAX_MAKINE) : koy(&notices, MAX_NOTICES) else { return }
        if text.hasPrefix("#cim1;") { cimDuyurusu(text, Int64(issued), Int64(expires)) }
        if text.hasPrefix("#geri1;") { notices[String(text.dropFirst(7))] = nil }
        onAnnouncement(n)
    }

    /// "#geri1;<id>": the authority withdrew an announcement; it is not taken back from phones that still carry it.
    private func geriCekildi(_ id: String) -> Bool { makine.values.contains { $0.n.text == "#geri1;" + id } }

    // "#cim1;<id>;<enlem>;<boylam>;<yarıçap km>;<anahtar, base64>;<ad>", or "#cim1;<id>;-" (withdrawn); see src/node.js.
    // The newest notice for an id wins, so a new key or a withdrawal replaces the old one.
    private func cimDuyurusu(_ text: String, _ issued: Int64, _ expires: Int64) {
        let p = text.components(separatedBy: ";")
        guard p.count >= 3, !p[1].isEmpty, (cimKayit[p[1]]?.issued ?? .min) < issued else { return }
        if p.count == 3, p[2] == "-" { cimKayit[p[1]] = (nil, issued, expires); cimSurum += 1; return }
        guard p.count >= 7, let pub = Data(base64Encoded: p[5]), pub.count == 32, let enlem = Double(p[2]), let boylam = Double(p[3]),
              let r = Double(p[4]), abs(enlem) <= 90, abs(boylam) <= 180, r > 0, r <= 100 else { return }
        cimKayit[p[1]] = (Cim(id: p[1], pub: Bytes(pub), enlem: enlem, boylam: boylam, yaricapKm: r, ad: p[6...].joined(separator: ";")), issued, expires)
        cimSurum += 1
    }

    /// Calls still on their way that a newly announced ÇİM covers get their ÇİM copy, with the same receipt.
    private func kopyalariYap() {
        if kopyaSurum == cimSurum { return }
        kopyaSurum = cimSurum
        let l = cimler
        for (k, m) in store.pairs {
            guard let o = m.kopya, let c = Node.cimBul(l, o.enlem, o.boylam) else { continue }
            if (try? post(c.pub, o.body, ACIL_TOKENS, acil: true, receipt: o.receipt, ana: k)) != nil { m.kopya = nil }
        }
    }

    /// Feed every frame heard on the radio; malformed frames are dropped.
    public func receive(_ frame: Bytes) {
        guard frame.count >= 10 else { return }
        switch frame[0] {
        case HELLO: onHello(frame)
        case SCORE: onScore(frame)
        case DATA: onData(frame)
        case ACK: onAck(frame)
        case NOTICE: onNotice(frame)
        default: break
        }
    }

    /// Call every few seconds: expires old state, refills transmit budgets and announces what we carry.
    // ephemeral id -> last HELLO heard: counts phones, not Bluetooth connections (a phone that changes its Bluetooth
    // address keeps its old connection open for a while and would be counted twice)
    private var yakinlar: [String: Int64] = [:]

    /// Phones running KairoMesh heard from in the last `pencereMs` (each greets every few seconds).
    public func yakin(pencereMs: Int64 = 30_000) -> Int {
        let t = now() - pencereMs
        yakinlar = yakinlar.filter { $0.value >= t }
        return yakinlar.count
    }

    public func tick() {
        let t = now()
        store.removeAll { t - $0.at > TTL_MS }
        partial.removeAll { t - $0.at > PARTIAL_MS }
        if pending.count > 1000 { pending.removeAll() }
        burst.removeAll()
        scoreBudget = SCORE_BUDGET
        dataBudget = DATA_BUDGET
        noticeBudget = NOTICE_BUDGET
        if gateway() {
            met(KURUM)
            for (k, m) in store.pairs where m.acil { upload(k, m) } // includes mail picked up while offline
        }
        if let down = downlink, online(), t - lastDownlink > 5 * NOTICE_EVERY_MS {
            lastDownlink = t
            down { [weak self] frames in for f in frames { self?.onNotice(f) } }
        }
        if online() { cevapSor() }
        notices.removeAll { $0.expires <= t }
        makine.removeAll { $0.expires <= t }
        let once = cimKayit.count
        cimKayit = cimKayit.filter { $0.value.expires > t }
        if cimKayit.count != once { cimSurum += 1 }
        kopyalariYap()
        var sent = 0
        for (k, n) in notices.pairs where sent < NOTICES_PER_TICK && t - n.sent >= NOTICE_EVERY_MS {
            notices[k]?.sent = t
            sent += 1
            send(n.frame)
        }
        for (k, n) in makine.pairs where sent < NOTICES_PER_TICK && t - n.sent >= NOTICE_EVERY_MS {
            makine[k]?.sent = t
            sent += 1
            send(n.frame)
        }
        // emergency mail is announced first, so it wins the HELLO slots and the transmit budget
        let all = store.values.filter { $0.acil } + store.values.filter { !$0.acil }
        let n = min(all.count, HELLO_SLOTS)
        let me = eid()
        var out = cat(u8(Int(HELLO)), me, u8(n))
        for i in 0..<n {
            let m = all[(cursor + i) % all.count]
            out += blind(m.id, me) + blind(m.tag, me)
        }
        cursor += n
        send(out)
    }
}
