package com.kairodyne.mesh.core

import java.security.SecureRandom

// Port of src/node.js. Frame layouts, limits and hand-over rules are identical; see the comments there.
// Not thread-safe: callers serialise access (the Android transport does it with one lock).

private const val HELLO = 1
private const val SCORE = 2
private const val DATA = 3
private const val ACK = 4
private const val NOTICE = 5
private const val MINE = 4
private const val SYM = 400
private const val MAX_K = 164
private const val MAX_STORE = 40
private const val MAX_PARTIAL = 16
private const val MAX_TOKENS = 8
private const val HELLO_SLOTS = 24
private const val MAX_SEEN = 1000
private const val STRANGER_PARTIAL = MAX_PARTIAL / 2
// Unfinished transfers have three separate quotas (partialRoom). NOTICE_BUDGET: signatures checked per tick.
private const val ACIL_PARTIAL = 8
private const val NOTICE_BUDGET = 160
private const val SCORE_BUDGET = 48
private const val DATA_BUDGET = 400
private const val TTL_MS = DAY_MS
private const val SKEW_MS = 3_600_000L
private const val PARTIAL_MS = 60_000L
private const val HALF_LIFE_MS = 7_200_000L
private const val REENCOUNTER_MS = 300_000L
private const val KURUM = "#kurum"
private const val ACIL_TOKENS = 8
private const val ACIL_STORE = 24
private const val MAX_NOTICES = 32
private const val NOTICE_TEXT = 600
private const val NOTICE_EVERY_MS = 60_000L
private const val NOTICES_PER_TICK = 2
// Machine notices ("#cim1;…", "#kitiptal1;…", see src/node.js) have their own table; a failed upload waits this long
private const val MAX_MAKINE = 128
private const val UPLOAD_RETRY_MS = 30_000L
// The way back (see src/node.js): how long and how often a phone with internet asks for the authority's answers
private const val IZLE_MS = 3 * DAY_MS
private const val IZLE_BASKA_MS = 6 * 3_600_000L
private const val IZLE_BASKA = 32
private const val CEVAP_KENDI_MS = 60_000L
private const val CEVAP_BASKA_MS = 300_000L
private const val DUYURULAN = 8 // HELLOs whose answers are still taken (a busy radio answers late)

/** An announcement from the authority, after its signature checked out. */
internal class Notice(val id: String, val issued: Long, val expires: Long, val text: String)

/** A Çağrı İşlem Merkezi the authority announced ("#cim1" notice): its own sealing key and its area. */
internal class Cim(val id: String, val pub: ByteArray, val enlem: Double, val boylam: Double, val yaricapKm: Double, val ad: String)

/** The authority's (or a ÇİM's) answer to this phone's own call: [cagri] is that call's id (null: none this phone
 *  remembers), [ses] asks the phone to ring so rescuers can hear it. */
internal class Cevap(val cagri: String?, val ses: Boolean, val durum: String, val metin: String, val zaman: Long)

private fun blind(value: ByteArray, eid: ByteArray) = sha256(value, eid).sub(0, 8)
private fun proofOf(env: ByteArray, eid: ByteArray) = sha256(env, "ack", eid).sub(0, 16)
private fun knows(tag: ByteArray, eid: ByteArray) = sha256(tag, "knows", eid).sub(0, 8)

internal class Node(
    private val identity: Identity,
    private val send: (ByteArray) -> Unit,
    private val onMessage: (from: String, text: String) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    private val copies: Int = 4,
    delivered: List<Pair<String, String>> = emptyList(),
    // Emergency relay (see src/node.js): reports sealed to the authority's key, uploaded by whichever phone has internet.
    private val authority: ByteArray? = null,
    private val online: () -> Boolean = { false },
    /** Uploads an envelope; calls back with the authority's receipt, or null to retry later. The callback must run
     *  under the same lock as every other call into this node. */
    private val uplink: ((ByteArray, (ByteArray?) -> Unit) -> Unit)? = null,
    private val onEmergencyDelivered: (String) -> Unit = {},
    private val authoritySign: ByteArray? = null,
    /** Fetches the authority's current announcement frames; same locking rule as `uplink`. */
    private val downlink: (((List<ByteArray>) -> Unit) -> Unit)? = null,
    private val onAnnouncement: (Notice) -> Unit = {},
    /** Asks the authority for answers (the query is described at cevapSor); calls back with cevapAl bundles, or null to
     *  ask again later. Same locking rule as `uplink`. */
    private val cevapHatti: ((ByteArray, (List<ByteArray>?) -> Unit) -> Unit)? = null,
    private val onKurum: (Cevap) -> Unit = {},
    /** Others' emergency calls carried at once, and the whole store. Phones keep the defaults; a field kit (KitKodu,
     *  on mains or solar power at an assembly area) holds thousands while its uplink is down. */
    private val acilKota: Int = ACIL_STORE,
    private val maxStore: Int = MAX_STORE,
) {
    private interface Trust { val trusted: Boolean; val own: Boolean }
    private class Msg(val id: ByteArray, val tag: ByteArray, val rh: ByteArray, val env: ByteArray, var tokens: Int,
                      val at: Long, override val own: Boolean, override val trusted: Boolean, val acil: Boolean = false) : Trust {
        var uploading = false
        /** No upload before this time: an envelope a ÇİM keeps for the centre is not resent every tick. */
        var bekle = 0L
        /** For the ÇİM copy of a call: the id sendEmergency returned, which its delivery is reported under. */
        var ana: String? = null
        /** My own call sent before I knew a ÇİM for its place: what its ÇİM copy needs, once a ÇİM notice comes. */
        var kopya: Kopya? = null
    }
    private class Kopya(val body: ByteArray, val receipt: ByteArray, val enlem: Double, val boylam: Double)
    /** `cim` null: the ÇİM was withdrawn ("#cim1;<id>;-"); kept until [expires] so an older notice cannot bring it back. */
    private class CimKayit(val cim: Cim?, val issued: Long, val expires: Long)
    private class Held(val frame: ByteArray, val n: Notice, var sent: Long = Long.MIN_VALUE / 2) { val expires get() = n.expires }
    private enum class Sinif(val kota: Int) { KISI(MAX_PARTIAL), ACIL(ACIL_PARTIAL), YABANCI(STRANGER_PARTIAL) }
    private class Partial(val dec: Decoder, val at: Long, val sinif: Sinif)
    private class Score(val p: Double, val t: Long)
    private class Hit(val tag: ByteArray?, val q: Int)

    private val contacts = LinkedHashMap<String, ByteArray>()
    private val recognition = LinkedHashMap<String, ByteArray>()
    private val store = LinkedHashMap<String, Msg>()
    private val partial = LinkedHashMap<String, Partial>()
    private val pending = HashMap<String, Int>()
    // persist `delivered` so a restart does not reopen replays of recorded frames
    private val seen = LinkedHashMap<String, ByteArray>().apply { for ((k, r) in delivered) put(k, r.unhex()) }
    // mail I carried and saw delivered: passing the receipt on stops the sender and other couriers carrying it.
    // Kept apart from `seen` so a flood of genuine receipts cannot push my own deliveries out and reopen replays.
    private val cleared = LinkedHashMap<String, ByteArray>()
    private val score = HashMap<String, Score>()
    private val burst = HashSet<String>()
    private val random = SecureRandom()
    private var cursor = 0
    /** handle -> mail, for the last few HELLOs (newest first): what a SCORE can be about. */
    private val duyurulan = ArrayDeque<Map<String, Msg>>()
    private var scoreBudget = SCORE_BUDGET
    private var dataBudget = DATA_BUDGET
    private var noticeBudget = NOTICE_BUDGET
    // peer id -> delivered handles blinded for that peer; rebuilding it costs a hash per entry on every HELLO
    private val doneCache = HashMap<String, Map<String, Map.Entry<String, ByteArray>>>()
    private val notices = LinkedHashMap<String, Held>()
    private val makine = LinkedHashMap<String, Held>()
    private val cimKayit = HashMap<String, CimKayit>()
    private var cimSurum = 0
    private var tagGun = Long.MIN_VALUE
    private var tagSurum = -1
    private var tagListe: List<ByteArray> = emptyList()
    private var lastDownlink = Long.MIN_VALUE / 2
    // delivered calls whose answer this phone asks for; and answers it brought, whose receipt it reports back once known
    private class Izlenen(val own: Boolean, val t: Long, val ana: String)
    private val izlenen = LinkedHashMap<String, Izlenen>()
    private val cevaplar = LinkedHashSet<String>()
    private var sonCevap = Long.MIN_VALUE / 2
    private var kopyaSurum = 0

    /** Newest issue time of a notice the authority signed: a lower bound on the real time that turning the phone's
     *  clock back cannot undercut (a field-kit code's end date is checked against it). */
    var imzaliZaman = 0L
        private set

    // counts every change of what `kayit` writes
    private var degisim = 0L

    /** False on low battery: the phone still sends and receives its own mail but takes on nobody else's. */
    var relay = true

    companion object {
        /** A field kit's store: thousands of others' calls while its uplink is down (a phone keeps 24 and 40). */
        const val KIT_ACIL = 5000
        const val KIT_DEPO = 5200

        /** The ÇİM a call belongs to: the nearest one whose radius covers the caller (the server's rule), or null. */
        fun cimBul(cimler: List<Cim>, enlem: Double, boylam: Double): Cim? {
            val r = Math.PI / 180
            var en: Cim? = null
            var enD = Double.MAX_VALUE
            for (c in cimler) {
                val a = Math.pow(Math.sin((c.enlem - enlem) * r / 2), 2.0) +
                    Math.cos(enlem * r) * Math.cos(c.enlem * r) * Math.pow(Math.sin((c.boylam - boylam) * r / 2), 2.0)
                val d = 6371 * 2 * Math.asin(Math.sqrt(a))
                if (d <= c.yaricapKm && d < enD) { en = c; enD = d }
            }
            return en
        }
    }

    private val myRk = recognitionKey(identity.pub)
    private fun eid() = ephemeralId(myRk, now())
    private fun isMe(id: ByteArray) = same(id, eid()) || same(id, ephemeralId(myRk, now() - EPOCH_MS))
    private fun tagsOf(pub: ByteArray) = listOf(recipientTag(pub, now()), recipientTag(pub, now() - DAY_MS))
    private fun known(peer: ByteArray) = recognise(peer, recognition, now()) != null
    // The authority's key and the keys of the ÇİMs it announced: emergency mail to any of them is carried, uploaded and
    // counted as the authority's (a ÇİM is the authority's own centre at a disaster site).
    private fun kurumPubs(): List<ByteArray> {
        val a = authority ?: return emptyList()
        return listOf(a) + cimKayit.values.mapNotNull { k -> k.cim?.pub?.takeIf { k.expires > now() } }
    }
    private fun kurumTaglari(): List<ByteArray> {
        val gun = Math.floorDiv(now(), DAY_MS)
        if (gun != tagGun || tagSurum != cimSurum) { tagGun = gun; tagSurum = cimSurum; tagListe = kurumPubs().flatMap { tagsOf(it) } }
        return tagListe
    }
    private fun isKurumTag(tag: ByteArray) = kurumTaglari().any { same(it, tag) }
    private fun gateway() = authority != null && uplink != null && online()

    val pub get() = identity.pub
    val carrying get() = store.size
    val delivered get() = seen.map { it.key to it.value.hex() }
    val copiesHeld get() = store.values.sumOf { it.tokens }
    val noticeFrames get() = (notices.values + makine.values).map { it.frame }
    /** The announcements to show now, newest first. */
    val duyurular: List<Notice> get() = notices.values.map { it.n }.filter { it.expires > now() }.sortedByDescending { it.issued }
    /** The ÇİMs the authority announced that are still valid. */
    val cimler: List<Cim> get() = cimKayit.values.mapNotNull { k -> k.cim?.takeIf { k.expires > now() } }

    fun addContact(name: String, pub: ByteArray) {
        require(pub.size == 32) { "contact key must be 32 bytes" }
        contacts[name] = pub
        recognition[name] = recognitionKey(pub)
    }

    private fun decayed(s: Score) = s.p * Math.pow(0.5, (now() - s.t).toDouble() / HALF_LIFE_MS)
    private fun met(name: String) {
        val s = score[name]
        if (s != null && now() - s.t < REENCOUNTER_MS) return
        val p = if (s != null) decayed(s) else 0.0
        score[name] = Score(p + (1 - p) * 0.75, now())
    }
    private fun lookup(matches: (ByteArray) -> Boolean): Hit {
        // The authority counts as a contact everyone has; "meeting" it means having had internet.
        val all = contacts.entries.map { it.key to it.value } + kurumPubs().map { KURUM to it }
        for ((name, pub) in all) for (tag in tagsOf(pub)) if (matches(tag)) {
            val s = score[name]
            return Hit(tag, if (s != null) Math.round(decayed(s) * 3).toInt() else 0)
        }
        return Hit(null, 0)
    }

    private fun <V : Trust> makeRoom(table: LinkedHashMap<String, V>, max: Int, strangerMax: Int, trusted: Boolean): Boolean {
        val strangers = table.entries.filter { !it.value.trusted }
        if (table.size < max && (trusted || strangers.size < strangerMax)) return true
        val victim = strangers.firstOrNull()?.key ?: (if (trusted) table.entries.firstOrNull { !it.value.own }?.key else null)
            ?: return false
        table.remove(victim)
        degisim++
        return true
    }

    /** Makes room for a new unfinished transfer (see src/node.js partialRoom): anyone can put the authority's tag on a
     *  frame, so people I know, emergencies and strangers each have their own quota, and inside it the transfer with
     *  the fewest packets goes first. */
    private fun partialRoom(sinif: Sinif) {
        val ayni = partial.entries.filter { it.value.sinif == sinif }
        if (ayni.size >= sinif.kota) partial.remove(ayni.minByOrNull { it.value.dec.rank }!!.key)
    }

    private fun remember(table: LinkedHashMap<String, ByteArray>, key: String, receipt: ByteArray) {
        if (table.size >= MAX_SEEN) table.remove(table.keys.first())
        table[key] = receipt
        degisim++
        doneCache.clear()
    }

    private fun doneFor(peer: ByteArray) = doneCache.getOrPut(peer.hex()) {
        if (doneCache.size >= 16) doneCache.clear() // peers rotate their ids every 15 minutes
        (seen.entries + cleared.entries).associate { blind(it.key.unhex(), peer).hex() to it }
    }

    private fun ack(to: ByteArray, id: ByteArray, proof: ByteArray) = send(cat(u8(ACK), eid(), to, id, proof))

    /** Drops a carried or own message whose receipt checks out, and remembers the receipt to pass on. */
    private fun settle(key: String, receipt: ByteArray): Boolean {
        val m = store[key] ?: return false
        if (!same(sha256(receipt).sub(0, 16), m.rh)) return false
        store.remove(key)
        remember(cleared, key, receipt)
        if (m.acil) izle(key, m.own, m.ana ?: key)
        // a call's two copies (sendEmergency) travel on their own; the caller hears of either under one id
        if (m.own && m.acil) onEmergencyDelivered(m.ana ?: key)
        return true
    }

    private fun receiptFor(key: String) = seen[key] ?: cleared[key]

    private fun izle(key: String, own: Boolean, ana: String) {
        izlenen[key] = Izlenen(own, now(), ana)
        val baska = izlenen.entries.filter { !it.value.own }
        if (baska.size > IZLE_BASKA * (if (acilKota > ACIL_STORE) 7 else 1)) izlenen.remove(baska[0].key)
        degisim++
    }

    /** Asks the authority for answers: one 24-byte record each, [id 8][receipt 16]: a call's id with a zero receipt asks,
     *  an answer's id with its receipt reports it read. */
    private fun cevapSor() {
        val hat = cevapHatti ?: return
        izlenen.values.removeAll { now() - it.t > (if (it.own) IZLE_MS else IZLE_BASKA_MS) }
        val okunan = cevaplar.filter { receiptFor(it) != null }.take(200) // one query holds 256 records
        val ara = if (okunan.isNotEmpty() || izlenen.values.any { it.own }) CEVAP_KENDI_MS else CEVAP_BASKA_MS
        if ((izlenen.isEmpty() && okunan.isEmpty()) || now() - sonCevap < ara) return
        sonCevap = now()
        val sorgu = okunan.map { cat(it.unhex(), receiptFor(it)!!) } + izlenen.keys.toList().takeLast(256 - okunan.size).map { cat(it.unhex(), ByteArray(16)) }
        hat(cat(*sorgu.toTypedArray())) { l ->
            if (l != null) {
                if (cevaplar.removeAll(okunan.toSet())) degisim++
                for (b in l) runCatching { cevapAl(b) } // a malformed bundle is skipped
            }
        }
    }

    /** Which of my calls an answer is about: [ref] is the start of the call's receipt hash, the same for both its copies. */
    private fun cagriBul(ref: String): String? =
        store.entries.firstOrNull { it.value.own && it.value.acil && it.value.rh.hex().startsWith(ref) }?.let { it.value.ana ?: it.key }
            ?: izlenen.entries.firstOrNull { (k, x) -> x.own && receiptFor(k)?.let { sha256(it).hex().startsWith(ref) } == true }?.value?.ana

    /** Takes an answer to carry, [recipient tag 16][receipt hash 16][envelope], from the authority or, on a field kit,
     *  from its ÇİM. Mine is opened here; another caller's travels like any mail, sealed to that caller. */
    fun cevapAl(b: ByteArray) {
        if (b.size < 32 + 352 || (b.size - 32 + 4 + SYM - 1) / SYM > MAX_K) return
        val tag = b.sub(0, 16)
        val rh = b.sub(16, 32)
        val env = b.sub(32, b.size)
        val id = sha256(env, rh).sub(0, 8)
        val key = id.hex()
        if (key in store || receiptFor(key) != null) return
        if (tagsOf(identity.pub).any { same(it, tag) }) { if (oku(env, key) != null) { cevaplar += key; degisim++ }; return }
        if (!makeRoom(store, maxStore, maxStore / 2, false)) return
        cevaplar += key
        if (cevaplar.size > MAX_SEEN) cevaplar.remove(cevaplar.first())
        store[key] = Msg(id, tag, rh, env, MAX_TOKENS, now(), own = false, trusted = false)
        degisim++
    }

    private fun upload(key: String, m: Msg) {
        val up = uplink ?: return
        if (m.uploading || now() < m.bekle) return
        // my own call's ÇİM copy goes up only after the authority's copy was turned away (see src/node.js)
        m.ana?.let { a -> if ((store[a]?.bekle ?: 0L) <= 0L) return }
        m.uploading = true
        // an empty receipt: the authority refused the envelope for good (see src/node.js): stop carrying it
        up(m.env) { receipt ->
            if (receipt != null && receipt.isEmpty()) { store.remove(key); degisim++ }
            else if (receipt != null && settle(key, receipt)) ack(ByteArray(8), m.id, receipt)
            else { m.uploading = false; m.bekle = now() + UPLOAD_RETRY_MS }
        }
    }

    private fun onHello(b: ByteArray) {
        val from = b.sub(1, 9)
        val n = b[9].toInt() and 255
        if (n > HELLO_SLOTS || b.size != 10 + n * 16 || isMe(from)) return
        yakinlar[from.hex()] = now()
        recognise(from, recognition, now())?.let { met(it) }
        if (n == 0) return
        val have = store.values.map { blind(it.id, from).hex() }.toSet()
        val done = doneFor(from)
        val mine = tagsOf(identity.pub).map { blind(it, from).hex() }.toMutableList()
        // A phone with internet answers for the authority: it will upload the envelope at once.
        if (gateway()) mine += kurumTaglari().map { blind(it, from).hex() }
        for (i in 0 until n) {
            val h = b.sub(10 + i * 16, 18 + i * 16)
            val bt = b.sub(18 + i * 16, 26 + i * 16)
            if (h.hex() in have) continue
            val delivered = done[h.hex()]
            if (delivered != null) { ack(from, delivered.key.unhex(), delivered.value); continue }
            val forMe = bt.hex() in mine
            if (!forMe && !relay) continue
            if (scoreBudget-- <= 0) return
            val hit = if (forMe) Hit(null, MINE) else lookup { same(blind(it, from), bt) }
            val proof = if (hit.tag != null && hit.q > 0) knows(hit.tag, from) else ByteArray(8)
            send(cat(u8(SCORE), eid(), from, h, u8(hit.q), proof))
        }
    }

    private fun onScore(b: ByteArray) {
        val to = b.sub(9, 17)
        if (b.size != 34 || !isMe(to)) return
        val from = b.sub(1, 9)
        val h = b.sub(17, 25)
        val q = b[25].toInt() and 255
        if (q > MINE) return
        // looked up among what the last greetings offered: hashing a field kit's whole store for every answer would
        // keep it busy for seconds
        val m = duyurulan.firstNotNullOfOrNull { it[h.hex()] }?.takeIf { store[it.id.hex()] === it } ?: return
        val key = m.id.hex() + from.hex()
        if (key in burst) return
        var give = 0
        if (q != MINE) {
            val mq = lookup { same(it, m.tag) }.q
            // Emergency mail goes to anyone willing to carry it.
            val friend = m.acil || known(from) || (q > 0 && same(knows(m.tag, to), b.sub(26, 34)))
            if (m.tokens > 1) {
                give = if (q + mq > 0) minOf(m.tokens - 1, Math.round(m.tokens.toDouble() * q / (q + mq)).toInt()) else m.tokens shr 1
                if (!friend) give = minOf(give, m.tokens shr 1)
            } else give = if (friend && !m.own && q > mq) 1 else 0
            if (give < 1) return
        }
        val enc = Encoder(m.env, SYM)
        if (dataBudget < enc.k + 2) return
        dataBudget -= enc.k + 2
        burst += key
        val retry = key in pending
        pending[key] = give
        val head = cat(u8(DATA), eid(), from, m.id, m.tag, m.rh, u8(give, enc.k shr 8, enc.k and 255))
        for (i in 0 until enc.k + 2) {
            // First attempt sends the plain fragments; retries send fresh combinations so nothing is a duplicate.
            val seed = if (!retry && i < enc.k) i.toLong() else enc.k + (random.nextLong() and Long.MAX_VALUE) % (0x100000000L - MAX_K - 1)
            send(cat(head, be32(seed), enc.packet(seed)))
        }
    }

    private fun onData(b: ByteArray) {
        if (b.size != 64 + SYM || !isMe(b.sub(9, 17))) return
        val from = b.sub(1, 9)
        val id = b.sub(17, 25)
        val key = id.hex()
        val tag = b.sub(25, 41)
        val rh = b.sub(41, 57)
        val tokens = b[57].toInt() and 255
        val k = b.u16(58)
        if (key in store) return
        receiptFor(key)?.let { return ack(from, id, it) }
        val forMe = { tagsOf(identity.pub).any { same(it, tag) } }
        val acil = isKurumTag(tag)
        if (!relay && !forMe() && !(acil && gateway())) return
        val trusted = known(from) || acil
        var p = partial[key]
        if (p == null) {
            if (k < 1 || k > MAX_K) return
            val sinif = if (known(from)) Sinif.KISI else if (acil) Sinif.ACIL else Sinif.YABANCI
            partialRoom(sinif)
            p = Partial(Decoder(k, SYM), now(), sinif)
            partial[key] = p
        }
        p.dec.add(b.u32(60), b.sub(64, b.size))
        if (!p.dec.done) return
        partial.remove(key)
        val env = runCatching { p.dec.result() }.getOrNull() ?: return
        if (!same(sha256(env, rh).sub(0, 8), id)) return // corrupted or forged packets
        if (acil && !(workFresh(env, now()) && hasWork(env))) return
        if (!forMe()) {
            if (acil) { // others' emergency mail has its own quota; when full, the oldest one makes room
                val others = store.entries.filter { it.value.acil && !it.value.own }
                if (others.size >= acilKota) store.remove(others.minByOrNull { it.value.at }!!.key)
            }
            if (!makeRoom(store, maxStore, maxStore / 2, trusted)) return
            val m = Msg(id, tag, rh, env, tokens.coerceIn(1, MAX_TOKENS), now(), own = false, trusted = trusted, acil = acil)
            store[key] = m
            degisim++
            ack(from, id, proofOf(env, eid()))
            if (acil && gateway()) upload(key, m)
            return
        }
        oku(env, key)?.let { ack(from, id, it) }
    }

    /** Opens mail for me and hands it to the app. Returns its receipt, or null when it is not accepted. */
    private fun oku(env: ByteArray, key: String): ByteArray? {
        val msg = runCatching { open(identity, env) }.getOrNull() ?: return null
        if (msg.body.size < 24) return null
        val sentAt = msg.body.u64(16)
        // compared against bounds, not subtracted: a sender-chosen timestamp must not overflow the arithmetic
        if (sentAt < now() - TTL_MS - SKEW_MS || sentAt > now() + SKEW_MS) return null
        val receipt = msg.body.sub(0, 16)
        val text = String(msg.body, 24, msg.body.size - 24, Charsets.UTF_8)
        // "#cevap1;<1: ring>;<ref>;<durum>;<metin>": the authority's answer to my call. One from a key I do not know as the
        // authority's gets no receipt: the ÇİM's own notice may still be on its way, and the couriers keep it until then.
        val c = text.split(";", limit = 5).takeIf { it.size == 5 && it[0] == "#cevap1" && (it[1] == "0" || it[1] == "1") }
        if (c != null && kurumPubs().none { same(it, msg.senderPub) }) return null
        remember(seen, key, receipt)
        if (c != null) { onKurum(Cevap(c[2].takeIf { it.length == 16 }?.let(::cagriBul), c[1] == "1", c[3], c[4], sentAt)); return receipt }
        val sender = contacts.entries.firstOrNull { same(it.value, msg.senderPub) }?.key ?: "unknown:${msg.senderPub.hex().take(8)}"
        onMessage(sender, text)
        return receipt
    }

    private fun onAck(b: ByteArray) {
        if (b.size != 41) return
        val from = b.sub(1, 9)
        val proof = b.sub(25, 41)
        val key = b.sub(17, 25).hex()
        val m = store[key] ?: return
        // Anyone may relay a receipt: only the recipient could have produced it.
        if (settle(key, proof)) return
        if (!isMe(b.sub(9, 17))) return
        val give = pending[key + from.hex()]
        if (give == null || give == 0 || !same(proofOf(m.env, from), proof)) return
        pending.remove(key + from.hex())
        if (m.tokens > 1) m.tokens -= minOf(give, m.tokens - 1) else if (!m.own) store.remove(key)
        degisim++
    }

    fun sendMessage(name: String, text: String): String {
        val pub = contacts[name] ?: throw IllegalArgumentException("unknown contact: $name")
        return post(pub, text.toByteArray(Charsets.UTF_8), copies, false)
    }

    /** `reportJson`: the structured emergency record (triage fields, GPS location). Returns the message id;
     *  `onEmergencyDelivered(id)` fires when the authority has it. Takes under a second (proof of work). */
    fun sendEmergency(reportJson: String, cim: ByteArray? = null, konum: DoubleArray? = null): String {
        val pub = authority ?: throw IllegalStateException("no authority key configured")
        // `cim`: the key of the ÇİM whose area the caller is in (cimBul). The call goes out twice, sealed to the
        // authority and to the ÇİM, with one receipt: the ÇİM reads it without internet and holds no key that opens
        // anyone else's calls.
        val body = reportJson.toByteArray(Charsets.UTF_8)
        val receipt = ByteArray(16).also { random.nextBytes(it) }
        val id = post(pub, body, ACIL_TOKENS, true, receipt)
        if (cim != null) runCatching { post(cim, body, ACIL_TOKENS, true, receipt, ana = id) } // the authority's copy is on its way
        // `konum` (enlem, boylam): no ÇİM known for this place yet; if one is announced while the call is on its way,
        // the call gets its ÇİM copy then
        else if (konum != null && konum.size == 2) { store[id]?.kopya = Kopya(body, receipt, konum[0], konum[1]); degisim++ }
        return id
    }

    private fun post(pub: ByteArray, body: ByteArray, tokens: Int, acil: Boolean,
                     receipt: ByteArray = ByteArray(16).also { random.nextBytes(it) }, ana: String? = null): String {
        val rh = sha256(receipt).sub(0, 16)
        val sealed = seal(identity, pub, cat(receipt, be64(now()), body))
        val env = if (acil) addWork(sealed, timeMs = now()) else sealed
        require((env.size + 4 + SYM - 1) / SYM <= MAX_K) { "message too large" }
        check(makeRoom(store, maxStore, maxStore / 2, true)) { "outbox full" }
        val id = sha256(env, rh).sub(0, 8)
        store[id.hex()] = Msg(id, recipientTag(pub, now()), rh, env, tokens, now(), own = true, trusted = true, acil = acil).also { it.ana = ana }
        degisim++
        return id.hex()
    }

    // NOTICE: [5][id 8][issued 8][expires 8][len 2][text][sig 64]; signed over everything before the signature.
    private fun onNotice(b: ByteArray) {
        val signer = authoritySign ?: return
        if (b.size < 27 + 64) return
        val len = b.u16(25)
        if (len > NOTICE_TEXT || b.size != 27 + len + 64) return
        val key = b.sub(1, 9).hex()
        if (key in notices || key in makine) return
        val issued = b.u64(9)
        val expires = b.u64(17)
        if (expires <= now() || issued > now() + SKEW_MS) return
        if (geriCekildi(key) || noticeBudget-- <= 0) return // forged notices must not keep the processor busy
        if (!verifySignature(signer, b.sub(0, 27 + len), b.sub(27 + len, b.size))) return
        imzaliZaman = maxOf(imzaliZaman, issued)
        val text = String(b, 27, len, Charsets.UTF_8)
        val tablo = if (text.startsWith("#")) makine else notices
        if (tablo.size >= (if (tablo === makine) MAX_MAKINE else MAX_NOTICES)) {
            val soonest = tablo.entries.minByOrNull { it.value.expires }!!
            if (soonest.value.expires > expires) return
            tablo.remove(soonest.key)
        }
        val n = Notice(key, issued, expires, text)
        tablo[key] = Held(b.copyOf(), n)
        degisim++
        if (text.startsWith("#geri1;")) notices.remove(text.substring(7))
        if (text.startsWith("#cim1;")) cimDuyurusu(text, issued, expires)
        onAnnouncement(n)
    }

    /** "#geri1;<id>": the authority withdrew an announcement; it is not taken back from phones that still carry it. */
    private fun geriCekildi(id: String) = makine.values.any { it.n.text == "#geri1;$id" }

    // "#cim1;<id>;<enlem>;<boylam>;<yarıçap km>;<anahtar, base64>;<ad>", or "#cim1;<id>;-" (withdrawn); see src/node.js.
    // The newest notice for an id wins, so a new key or a withdrawal replaces the old one.
    private fun cimDuyurusu(text: String, issued: Long, expires: Long) {
        val p = text.split(";")
        val id = p.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return
        if ((cimKayit[id]?.issued ?: Long.MIN_VALUE) >= issued) return
        if (p.size == 3 && p[2] == "-") { cimKayit[id] = CimKayit(null, issued, expires); cimSurum++; return }
        if (p.size < 7) return
        val pub = runCatching { java.util.Base64.getDecoder().decode(p[5]) }.getOrNull() ?: return
        val enlem = p[2].toDoubleOrNull() ?: return
        val boylam = p[3].toDoubleOrNull() ?: return
        val r = p[4].toDoubleOrNull() ?: return
        if (pub.size != 32 || Math.abs(enlem) > 90 || Math.abs(boylam) > 180 || !(r > 0 && r <= 100)) return
        cimKayit[id] = CimKayit(Cim(id, pub, enlem, boylam, r, p.subList(6, p.size).joinToString(";")), issued, expires)
        cimSurum++
    }

    /** Calls still on their way that a newly announced ÇİM covers get their ÇİM copy, with the same receipt. */
    private fun kopyalariYap() {
        if (kopyaSurum == cimSurum) return
        kopyaSurum = cimSurum
        val l = cimler
        for ((k, m) in store.entries.toList()) {
            val ko = m.kopya ?: continue
            val c = cimBul(l, ko.enlem, ko.boylam) ?: continue
            if (runCatching { post(c.pub, ko.body, ACIL_TOKENS, true, ko.receipt, ana = k) }.isSuccess) { m.kopya = null; degisim++ }
        }
    }

    /** Feed every frame heard on the radio; malformed frames from untrusted peers are dropped. */
    fun receive(frame: ByteArray) {
        if (frame.size < 10) return
        try {
            when (frame[0].toInt()) {
                HELLO -> onHello(frame)
                SCORE -> onScore(frame)
                DATA -> onData(frame)
                ACK -> onAck(frame)
                NOTICE -> onNotice(frame)
            }
        } catch (_: RuntimeException) {}
    }

    /** Call every few seconds: expires old state, refills transmit budgets and announces what we carry. */
    // ephemeral id -> last HELLO heard: counts phones, not Bluetooth connections (an Android phone changes its
    // Bluetooth address every ~15 min, so one phone could hold two connections and be counted twice)
    private val yakinlar = HashMap<String, Long>()

    /** Phones running KairoMesh heard from in the last [pencereMs] (each greets every few seconds). */
    fun yakin(pencereMs: Long = 30_000): Int {
        val t = now() - pencereMs
        yakinlar.values.removeAll { it < t }
        return yakinlar.size
    }

    /**
     * Everything carried (own and others' envelopes) and the receipts seen for carried mail, as text for the app to
     * keep on disk: the OS killing the app or a reboot must not drop calls strangers handed over. [kayitIzi] changes
     * whenever this does, so the app writes only after a change.
     */
    fun kayit(): String = buildString {
        // machine notices first: on restore they say which ÇİM copies are emergency mail
        for (n in makine.values + notices.values) append("n ${n.frame.hex()}\n")
        for (m in store.values) append("m ${m.id.hex()} ${m.tag.hex()} ${m.rh.hex()} ${m.env.hex()} ${m.tokens} ${m.at} ${m.own} ${m.trusted} ${m.acil}" +
            (m.ana?.let { " $it" } ?: "") + "\n")
        for ((k, m) in store) m.kopya?.let { append("k $k ${it.receipt.hex()} ${it.body.hex()} ${it.enlem} ${it.boylam}\n") }
        for ((k, r) in cleared) append("c $k ${r.hex()}\n")
        for ((k, i) in izlenen) append("i $k ${i.own} ${i.t} ${i.ana}\n")
        for (k in cevaplar) append("v $k\n")
    }
    val kayitIzi get() = degisim
    /** Own emergency envelopes still on their way to this node's authority (after [yukle], the app need not send its
     *  pending call again). */
    val kendiAcil get() = store.values.count { it.own && it.acil && isKurumTag(it.tag) }

    /**
     * Restores what [kayit] wrote; expired envelopes go on the next [tick]. Unreadable lines are skipped. The
     * authority may have changed since (the demo code replaced by a real authority's): the caller's own envelopes
     * for the old one are dropped, so the app sends its pending call to the new one; strangers' are still carried
     * (a phone that has the old code may yet deliver them) but no longer uploaded here, where they would be refused.
     */
    fun yukle(kayit: String) {
        // notices are checked again (signature, expiry) like any frame heard on the radio
        for (s in kayit.lineSequence()) if (s.startsWith("n ")) { noticeBudget = NOTICE_BUDGET; runCatching { onNotice(s.substring(2).unhex()) } }
        for (s in kayit.lineSequence()) runCatching {
            val p = s.split(" ")
            if (p[0] == "m" && (p.size == 10 || p.size == 11) && p[1] !in store && store.size < maxStore) {
                val tag = p[2].unhex()
                val buKurum = isKurumTag(tag)
                val own = p[7].toBoolean()
                val acil = p[9].toBoolean()
                if (own && acil && !buKurum) return@runCatching
                store[p[1]] = Msg(p[1].unhex(), tag, p[3].unhex(), p[4].unhex(), p[5].toInt().coerceIn(1, MAX_TOKENS),
                    p[6].toLong(), own = own, trusted = p[8].toBoolean(), acil = acil && buKurum).also { it.ana = p.getOrNull(10) }
            } else if (p[0] == "c" && p.size == 3) remember(cleared, p[1], p[2].unhex())
            else if (p[0] == "i" && p.size == 5 && p[1].unhex().size == 8) izlenen[p[1]] = Izlenen(p[2].toBoolean(), p[3].toLong(), p[4])
            else if (p[0] == "v" && p.size == 2) cevaplar += p[1]
            else if (p[0] == "k" && p.size == 6) store[p[1]]?.takeIf { it.own && it.acil }?.kopya =
                Kopya(p[3].unhex(), p[2].unhex(), p[4].toDouble(), p[5].toDouble())
        }
    }

    fun tick() {
        if (store.entries.removeIf { now() - it.value.at > TTL_MS }) degisim++
        partial.entries.removeIf { now() - it.value.at > PARTIAL_MS }
        if (pending.size > 1000) pending.clear()
        burst.clear()
        scoreBudget = SCORE_BUDGET
        dataBudget = DATA_BUDGET
        noticeBudget = NOTICE_BUDGET
        if (gateway()) {
            met(KURUM)
            for ((k, m) in store.entries.toList()) if (m.acil) upload(k, m) // includes mail picked up while offline
        }
        val down = downlink
        if (down != null && online() && now() - lastDownlink > 5 * NOTICE_EVERY_MS) {
            lastDownlink = now()
            down { frames -> for (f in frames) onNotice(f) }
        }
        if (online()) cevapSor()
        if (notices.entries.removeIf { it.value.expires <= now() }) degisim++
        if (makine.entries.removeIf { it.value.expires <= now() }) degisim++
        if (cimKayit.entries.removeIf { it.value.expires <= now() }) cimSurum++
        kopyalariYap()
        var sent = 0
        for (n in notices.values + makine.values) if (sent < NOTICES_PER_TICK && now() - n.sent >= NOTICE_EVERY_MS) { n.sent = now(); sent++; send(n.frame) }
        // emergency mail is announced first, so it wins the HELLO slots and the transmit budget
        val all = store.values.sortedByDescending { if (it.acil) 1 else 0 }
        val n = minOf(all.size, HELLO_SLOTS)
        val me = eid()
        val parts = mutableListOf(u8(HELLO), me, u8(n))
        val teklif = HashMap<String, Msg>()
        for (i in 0 until n) { val m = all[(cursor + i) % all.size]; val h = blind(m.id, me); teklif[h.hex()] = m; parts += h; parts += blind(m.tag, me) }
        duyurulan.addFirst(teklif)
        while (duyurulan.size > DUYURULAN) duyurulan.removeLast()
        cursor += n
        send(cat(*parts.toTypedArray()))
    }
}
