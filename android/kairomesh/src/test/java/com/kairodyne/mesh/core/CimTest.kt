package com.kairodyne.mesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

// A ÇİM's own key reaches phones as a signed "#cim1" notice; a phone in its area seals its call to it too (the same
// scenarios as test/cim-anahtar.test.js). The test signs notices with the JDK's Ed25519; the app only verifies.
class CimTest {
    private val afad = Identity.create()
    private val cimKimlik = Identity.create()
    private class Imzaci {
        private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val pub: ByteArray = kp.public.encoded.let { it.copyOfRange(it.size - 32, it.size) }
        fun imzala(m: ByteArray): ByteArray = Signature.getInstance("Ed25519").run { initSign(kp.private); update(m); sign() }
    }
    private val imzaci = Imzaci()
    private var t = 1_800_000_000_000L
    private var kimlikSayac = 0L

    private fun duyuru(metin: String, imza: Imzaci = imzaci, sure: Long = 30L * 86_400_000): ByteArray {
        val govde = metin.toByteArray()
        val bas = java.nio.ByteBuffer.allocate(27).put(5).putLong(++kimlikSayac).putLong(t).putLong(t + sure).putShort(govde.size.toShort()).array()
        val imzasiz = bas + govde
        return imzasiz + imza.imzala(imzasiz)
    }
    private fun cimDuyurusu(id: String = "maras", pub: ByteArray = cimKimlik.pub) =
        duyuru("#cim1;$id;37.57;36.92;3;${Base64.getEncoder().encodeToString(pub)};Maraş Stadyum")

    private val rapor = "{\"tur\":\"enkaz\",\"kisi\":2}"

    private inner class Dunya(val uplink: (ByteArray, (ByteArray?) -> Unit) -> Unit) {
        val links = HashSet<String>()
        val online = HashSet<String>()
        val delivered = mutableMapOf("ayse" to mutableListOf<String>(), "kit" to mutableListOf())
        val duyurular = mutableListOf<String>()
        private val queue = ArrayDeque<() -> Unit>()
        val nodes: Map<String, Node> = listOf("ayse", "kit").associateWith { n ->
            Node(Identity.create(), { f -> for (m in listOf("ayse", "kit")) if ("$n>$m" in links) queue += { nodes[m]!!.receive(f) } },
                now = { t }, authority = afad.pub, online = { n in online }, uplink = uplink,
                onEmergencyDelivered = { delivered[n]!! += it }, authoritySign = imzaci.pub, onAnnouncement = { duyurular += it.text })
        }
        fun run(rounds: Int) = repeat(rounds) { t += 2000; nodes.values.forEach { it.tick() }; while (queue.isNotEmpty()) queue.removeFirst()() }
        fun meet(rounds: Int = 6) { links += "ayse>kit"; links += "kit>ayse"; run(rounds); links.clear() }
    }

    @Test fun aCallInTheAreaReachesTheOfflineCimThroughAKitAndTheCallerHearsOnce() {
        val cimdeki = mutableListOf<String>()
        // the kit's uplink is the ÇİM on the site network: it opens what is sealed to it and keeps the rest
        val w = Dunya { env, done ->
            val o = runCatching { open(cimKimlik, env.sub(0, env.size - 8)) }.getOrNull()
            if (o != null && hasWork(env)) { cimdeki += String(o.body, 24, o.body.size - 24); done(o.body.sub(0, 16)) } else done(null)
        }
        for (n in w.nodes.values) n.receive(cimDuyurusu())
        val ayse = w.nodes["ayse"]!!
        assertEquals(listOf("maras"), ayse.cimler.map { it.id })
        val c = Node.cimBul(ayse.cimler, 37.575, 36.92)!!
        assertNull(Node.cimBul(ayse.cimler, 38.5, 36.92))
        val id = ayse.sendEmergency(rapor, c.pub)
        assertEquals(2, ayse.carrying)
        w.online += "kit"
        w.meet(); w.meet(4)
        assertEquals(listOf(rapor), cimdeki)
        assertEquals(listOf(id), w.delivered["ayse"])
        assertTrue("machine notices are not shown as announcements", w.duyurular.all { it.startsWith("#") })
    }

    @Test fun forgedNoticesAreIgnoredAndAWithdrawalRemovesTheCim() {
        val w = Dunya { _, done -> done(null) }
        val ayse = w.nodes["ayse"]!!
        ayse.receive(cimDuyurusu())
        ayse.receive(duyuru("#cim1;kotu;37.57;36.92;50;${Base64.getEncoder().encodeToString(Identity.create().pub)};Sahte", Imzaci()))
        assertEquals(listOf("maras"), ayse.cimler.map { it.id })
        t += 1000
        ayse.receive(duyuru("#cim1;maras;-"))
        assertEquals(emptyList<Cim>(), ayse.cimler)
        // an older notice for the same id cannot bring it back
        t -= 500
        ayse.receive(cimDuyurusu())
        assertEquals(emptyList<Cim>(), ayse.cimler)
    }

    @Test fun machineNoticesNeverPushOutAnnouncementsPeopleRead() {
        val w = Dunya { _, done -> done(null) }
        val ayse = w.nodes["ayse"]!!
        val okunan = duyuru("Su dağıtımı 14:00", sure = 3_600_000)
        repeat(40) { ayse.receive(duyuru("#cim1;cim-$it;-")) }
        ayse.receive(okunan)
        assertTrue(ayse.noticeFrames.any { it.contentEquals(okunan) })
    }

    @Test fun aRestartKeepsTheCimCopyAsEmergencyMail() {
        val w = Dunya { _, done -> done(null) }
        val ayse = w.nodes["ayse"]!!
        ayse.receive(cimDuyurusu())
        ayse.sendEmergency(rapor, cimKimlik.pub)
        val yeni = Node(Identity.create(), {}, now = { t }, authority = afad.pub, authoritySign = imzaci.pub)
        yeni.yukle(ayse.kayit())
        assertEquals(2, yeni.kendiAcil)
        assertEquals(listOf("maras"), yeni.cimler.map { it.id })
    }

    @Test fun anUnansweredUploadWaitsBeforeTheNextTry() {
        var deneme = 0
        val w = Dunya { _, done -> deneme++; done(null) }
        w.online += "kit"
        w.nodes["kit"]!!.sendEmergency(rapor)
        w.run(10) // 20 s
        assertEquals(1, deneme)
        w.run(6)
        assertEquals(2, deneme)
    }
    @Test fun aCallSentBeforeTheCimWasKnownGetsItsCopyWhenTheNoticeArrivesEvenAfterARestart() {
        val kimlik = Identity.create()
        fun dugum() = Node(kimlik, {}, now = { t }, authority = afad.pub, authoritySign = imzaci.pub)
        val once = dugum()
        once.sendEmergency(rapor, null, doubleArrayOf(37.575, 36.92))
        once.sendEmergency(rapor, null, doubleArrayOf(39.9, 32.8)) // outside every ÇİM area
        assertEquals(2, once.carrying)
        val sonra = dugum() // the app restarted before the notice came
        sonra.yukle(once.kayit())
        val bildirim = cimDuyurusu()
        sonra.receive(bildirim)
        assertEquals(t, sonra.imzaliZaman)
        sonra.tick()
        assertEquals("one ÇİM copy, for the call in the area", 3, sonra.carrying)
        sonra.tick()
        assertEquals(3, sonra.carrying)
    }

    @Test fun aPhoneWithInternetUploadsItsCallOnceNotTwice() {
        var yuklenen = 0
        val w = Dunya { env, done ->
            yuklenen++
            val o = runCatching { open(afad, env.sub(0, env.size - 8)) }.getOrNull()
            done(o?.body?.sub(0, 16))
        }
        w.nodes["kit"]!!.receive(cimDuyurusu())
        w.online += "kit"
        val id = w.nodes["kit"]!!.sendEmergency(rapor, cimKimlik.pub)
        w.run(3)
        assertEquals(1, yuklenen)
        assertEquals(listOf(id), w.delivered["kit"])
    }

    @Test fun aWithdrawnAnnouncementGoesAndDoesNotComeBackEvenAfterARestart() {
        val w = Dunya { _, done -> done(null) }
        val ayse = w.nodes["ayse"]!!
        val yanlis = duyuru("Toplanma alanı: X Parkı")
        ayse.receive(yanlis); ayse.receive(duyuru("Su: meydanda"))
        assertEquals(2, ayse.duyurular.size)
        val id = yanlis.copyOfRange(1, 9).hex()
        ayse.receive(duyuru("#geri1;$id", Imzaci()))
        assertEquals("nobody else can withdraw", 2, ayse.duyurular.size)
        ayse.receive(duyuru("#geri1;$id"))
        ayse.receive(yanlis)
        assertEquals(listOf("Su: meydanda"), ayse.duyurular.map { it.text })
        val yeni = Node(Identity.create(), {}, now = { t }, authority = afad.pub, authoritySign = imzaci.pub)
        yeni.yukle(ayse.kayit()) // announcements survive a restart without internet, withdrawals too
        yeni.receive(yanlis)
        assertEquals(listOf("Su: meydanda"), yeni.duyurular.map { it.text })
    }

    @Test fun freeFramesWithTheAuthorityTagDoNotPushOutARealEmergency() {
        val w = Dunya { _, done -> done(null) }
        val kit = w.nodes["kit"]!!
        val gonderilen = mutableListOf<ByteArray>()
        val ayse = Node(Identity.create(), { gonderilen += it }, now = { t }, authority = afad.pub)
        val kitCikan = mutableListOf<ByteArray>()
        val kurye = Node(Identity.create(), { kitCikan += it }, now = { t }, authority = afad.pub)
        ayse.sendEmergency("{\"tur\":\"enkaz\",\"metin\":\"${"x".repeat(600)}\"}")
        ayse.tick(); kurye.receive(gonderilen.last()); ayse.receive(kitCikan.last())
        val data = gonderilen.filter { it[0].toInt() == 3 }
        data.take(2).forEach(kurye::receive)
        val r = java.util.Random(1)
        repeat(200) { // another transfer each time: random id, k = 150, the authority's public tag
            kurye.receive(data[0].copyOf().also { f -> ByteArray(8).also(r::nextBytes).copyInto(f, 17); f[58] = 0; f[59] = 150.toByte() })
        }
        data.drop(2).forEach(kurye::receive)
        assertEquals(1, kurye.carrying)
        assertEquals(0, kit.carrying)
    }
}
