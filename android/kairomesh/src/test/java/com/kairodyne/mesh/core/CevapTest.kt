package com.kairodyne.mesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The way back (test/cevap.test.js): the authority's sealed answer reaches a caller without signal through a courier,
// its receipt reaches the authority, and only the authority can speak as itself.
class CevapTest {
    private val afad = Identity.create()
    private var t = 1_800_000_000_000L
    private val gelen = mutableListOf<Pair<String, Cevap>>()
    private val sorgular = mutableListOf<List<Pair<String, ByteArray>>>()
    private val cevap = HashMap<String, ByteArray>() // caller's key -> bundle
    private val cagriOf = HashMap<String, ByteArray>() // mesh id of the call -> caller's key
    private val ozetOf = HashMap<String, String>() // mesh id -> start of the call's receipt hash

    private fun paket(kimden: Identity, kime: ByteArray, metin: String): ByteArray {
        val receipt = ByteArray(16) { (it + metin.length).toByte() }
        val env = seal(kimden, kime, cat(receipt, be64(t), metin.toByteArray()))
        return cat(recipientTag(kime, t), sha256(receipt).sub(0, 16), env)
    }

    private inner class Dunya(names: List<String>) {
        val links = HashSet<String>()
        val online = HashSet<String>()
        private val queue = ArrayDeque<() -> Unit>()
        fun yap(n: String, kimlik: Identity, eski: Node? = null): Node = Node(kimlik, { f -> for (m in nodes.keys) if ("$n>$m" in links) queue += { nodes[m]!!.receive(f) } },
            now = { t }, authority = afad.pub, online = { n in online }, delivered = eski?.delivered ?: emptyList(),
            uplink = { env, done ->
                val o = open(afad, env.sub(0, env.size - 8))
                val r = o.body.sub(0, 16)
                val id = sha256(env, sha256(r).sub(0, 16)).sub(0, 8).hex()
                cagriOf[id] = o.senderPub; ozetOf[id] = sha256(r).sub(0, 8).hex()
                done(r)
            },
            cevapHatti = { b, done ->
                val s = (0 until b.size / 24).map { b.sub(it * 24, it * 24 + 8).hex() to b.sub(it * 24 + 8, it * 24 + 24) }
                sorgular += s
                done(s.filter { (_, r) -> r.all { it == 0.toByte() } }.filter { it.first in cagriOf }
                    .map { (id, _) -> val p = cagriOf[id]!!; cevap.getOrPut(p.hex()) { paket(afad, p, "#cevap1;1;${ozetOf[id]};yolda;Ekip yola çıktı; sesi duyun") } })
            },
            onKurum = { gelen += n to it })
        val kimlik = names.associateWith { Identity.create() }
        val nodes: MutableMap<String, Node> = LinkedHashMap<String, Node>().also { m -> for (n in names) m[n] = yap(n, kimlik[n]!!) }
        fun run(rounds: Int) = repeat(rounds) { t += 2000; nodes.values.forEach { it.tick() }; while (queue.isNotEmpty()) queue.removeFirst()() }
        fun meet(a: String, b: String) { links += "$a>$b"; links += "$b>$a"; run(6); links.clear() }
    }

    @Test fun theAnswerComesBackThroughCouriersAndItsReceiptIsReported() {
        val w = Dunya(listOf("ayse", "kurye", "yabanci"))
        val cagri = w.nodes["ayse"]!!.sendEmergency("{\"tur\":\"enkaz\"}")
        w.meet("ayse", "kurye")
        w.online += "kurye"; w.run(3)
        t += 6 * 60_000; w.run(1)
        w.online.clear()
        // the courier's app restarts: what it carries, watches and must report comes back from disk
        val eski = w.nodes["kurye"]!!
        w.nodes["kurye"] = w.yap("kurye", w.kimlik["kurye"]!!, eski).also { it.yukle(eski.kayit()) }
        w.meet("kurye", "yabanci")
        assertEquals(0, gelen.size)
        w.meet("yabanci", "ayse")
        assertEquals(listOf("ayse" to "Ekip yola çıktı; sesi duyun"), gelen.map { it.first to it.second.metin })
        assertTrue(gelen[0].second.ses); assertEquals("yolda", gelen[0].second.durum); assertEquals(cagri, gelen[0].second.cagri)
        w.meet("yabanci", "kurye")
        w.online += "kurye"; t += 6 * 60_000; w.run(1)
        assertEquals(1, sorgular.last().count { (_, r) -> r.any { it != 0.toByte() } })
        w.meet("kurye", "ayse")
        assertEquals("shown once", 1, gelen.size)
    }

    @Test fun theCallersOwnPhoneAsksAndAStrangerCannotAnswer() {
        val w = Dunya(listOf("ayse"))
        val ayse = w.nodes["ayse"]!!
        ayse.cevapAl(paket(Identity.create(), ayse.pub, "#cevap1;1;;;dışarı çıkın"))
        for (b in listOf(ByteArray(0), ByteArray(40), ByteArray(400) { 1 }, ByteArray(200_000))) ayse.cevapAl(b)
        assertEquals(0, gelen.size)
        w.online += "ayse"
        ayse.sendEmergency("{\"tur\":\"barinma\"}")
        repeat(4) { t += 61_000; w.run(1) }
        assertEquals(1, gelen.size)
        t += 3 * DAY_MS + 61_000; w.run(1)
        val n = sorgular.size
        t += 600_000; w.run(1)
        assertEquals("stops asking after three days", n, sorgular.size)
    }
}
