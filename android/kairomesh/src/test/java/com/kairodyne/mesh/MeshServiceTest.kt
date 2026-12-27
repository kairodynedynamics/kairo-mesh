package com.kairodyne.mesh

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import com.kairodyne.mesh.core.Identity
import com.kairodyne.mesh.core.open
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.DataInputStream
import java.net.ServerSocket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** The service on a simulated Android, without a radio or a network: what it does with the caller's taps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class MeshServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun kurum() {
        // test/kurum-kodu-ornek.json, approved by the public test root (test/kok-test)
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData = Bundle().apply {
            putString("com.kairodyne.mesh.KURUM", "rgExj/KgKZhYcPxK/NqXSk3/nmndBd5JIsybQuPvEXg=;9sbrD4AbOZNuhvB+CDzzHS+lxvMaqOmg5eulfRvSH7k=;https://kurum.example;Test Kurumu (yalnız test);epNYkhZFP0A8TRWKthNdQg0KDvNv8fwfdUA2DI5r/v6Uz+3wXYe2jrn/WFPJ8+9MpXv1/zJNzndXsG1N5tPXBA==")
            putString("com.kairodyne.mesh.EK_KOK", "mCZWxnPAXq0pTVoc5wwzaPbHgJvMARPQX626+hmR+zs=")
        }
        Profile(app).acik = true
    }

    /** Hands the service the orders at once, as quick taps would, and waits until all are done (closing it finishes them). */
    private fun dokun(vararg emirler: Pair<String, String>): Profile {
        val s = Robolectric.buildService(MeshService::class.java).create()
        for ((ad, deger) in emirler) s.get().onStartCommand(Intent().putExtra(ad, deger), 0, 1)
        s.destroy()
        for (ad in listOf("isler", "yazici")) { // the orders, then what they wrote to disk
            val sira = MeshService::class.java.getDeclaredField(ad).apply { isAccessible = true }.get(s.get()) as java.util.concurrent.ExecutorService
            assertTrue(sira.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS))
        }
        return Profile(app)
    }

    @Test fun `a call right after a mistaken I am safe still goes out, and is the one that counts`() {
        val p = dokun("acil" to "guvende|||", "acil" to "enkaz|3|bebek|")
        assertEquals("enkaz", p.cagri?.tur)
        assertEquals("enkaz", org.json.JSONObject(p.bekleyenAcil!!).getString("tur"))
        assertNull(p.bekleyenForm)
    }

    @Test fun `I am safe right after a call replaces it and can be undone`() {
        val p = dokun("acil" to "enkaz|3||", "acil" to "guvende|||")
        assertEquals("guvende", p.cagri?.tur)
        assertEquals("enkaz", org.json.JSONObject(p.oncekiAcil!!).getString("tur"))
    }

    @Test fun `a double tap is one call`() {
        val p = dokun("acil" to "enkaz|3||", "acil" to "enkaz|3||")
        assertEquals(1, p.cagri?.idler?.size)
    }

    @Test fun `withdrawing a call keeps it for undo and stops resending it`() {
        val ilk = dokun("acil" to "enkaz|3||")
        val p = dokun("iptal" to ilk.cagri!!.idler.last())
        assertTrue(p.cagri!!.iptal.isNotEmpty())
        assertNull(p.bekleyenAcil)
        assertEquals("enkaz", org.json.JSONObject(p.oncekiAcil!!).getString("tur"))
        dokun("geriAl" to "1")
        assertEquals("enkaz", org.json.JSONObject(Profile(app).bekleyenAcil!!).getString("tur"))
        assertTrue(Profile(app).cagri!!.iptal.isEmpty())
    }

    /** Runs the service's beat until [oldu], or fails after 30 s. */
    private fun bekle(oldu: () -> Boolean) {
        val son = System.nanoTime() + 30_000_000_000
        while (!oldu()) {
            assertTrue("30 s passed", System.nanoTime() < son)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            Thread.sleep(50)
        }
    }

    /** An authority on this machine: opens every sealed call of a batch and answers with its receipt at once. */
    private fun yerelKurum(sunucu: ServerSocket, gelen: MutableList<String>) = thread(isDaemon = true) {
        val kimlik = Identity.create(ByteArray(32) { 7 })
        while (true) runCatching { sunucu.accept() }.getOrElse { return@thread }.use { c ->
            val g = DataInputStream(c.getInputStream())
            var satir = g.readLine() ?: return@use
            val yol = satir.split(" ")[1]
            var boy = 0
            while (satir.isNotEmpty()) { satir = g.readLine(); if (satir.startsWith("content-length:", ignoreCase = true)) boy = satir.substringAfter(':').trim().toInt() }
            val govde = ByteBuffer.wrap(ByteArray(boy).also(g::readFully))
            var cevap = "[]".toByteArray()
            if (yol == "/v1/acil/toplu") {
                cevap = ByteArray(0)
                while (govde.hasRemaining()) {
                    val icerik = open(kimlik, ByteArray(govde.int).also(govde::get).let { it.copyOf(it.size - 8) }).body // without its proof of work
                    gelen += String(icerik, 24, icerik.size - 24) // 16 bytes of receipt, 8 of time, the report
                    cevap += byteArrayOf(1) + icerik.copyOf(16)
                }
            }
            c.getOutputStream().write("HTTP/1.1 200 OK\r\ncontent-length: ${cevap.size}\r\nconnection: close\r\n\r\n".toByteArray() + cevap)
        }
    }

    @Test fun `with internet a tap reaches the authority and its receipt reaches the screen`() {
        // a local server has no https, which only a debuggable app accepts
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.run { flags = flags or ApplicationInfo.FLAG_DEBUGGABLE }
        // the authority of yerelKurum, approved by the public test root
        Profile(app).kurum = "E75P6uryBMf9M1j8nAByGIHRdCeBKCJ+xnTzf3/pe20=;/RckOFqgx1tk+3jNYC+h2ZH96/drE8WO1wLqyDXp9hg=;http://127.0.0.1:47811;Yerel Test;N1zZ4iA8GqAy/pSnEnZoNj4pcmoI/sgCf5a/70G0zD+xBmFMSbOrlZ35eVUxB1fhNH3OHq721lWKGydcHf11BQ=="
        val ag = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(ag).setNetworkCapabilities(ag.activeNetwork, ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) })
        val gelen = java.util.Collections.synchronizedList(ArrayList<String>())
        ServerSocket(47811).use { sunucu ->
            yerelKurum(sunucu, gelen)
            val s = Robolectric.buildService(MeshService::class.java).create()
            s.get().onStartCommand(Intent().putExtra("acil", "enkaz|3|bebek|ikinci kat"), 0, 1)
            bekle { (Profile(app).cagri?.aldi ?: 0) > 0 }
            s.destroy()
        }
        assertEquals(1, gelen.size)
        assertEquals("ikinci kat", org.json.JSONObject(gelen[0]).getString("metin"))
        assertNull("the authority has it: not sent again", Profile(app).bekleyenAcil)
        assertEquals(1, Profile(app).cagri!!.adim)
    }

    @Test fun `a phone clock set back does not stop the resending of a call`() {
        val s = Robolectric.buildService(MeshService::class.java).create()
        s.get().onStartCommand(Intent().putExtra("acil", "enkaz|3||"), 0, 1)
        bekle { Profile(app).cagri?.idler?.size == 1 }
        Profile(app).bekleyenZaman = System.currentTimeMillis() + 5 * 86_400_000L // sent before the clock went back
        bekle { Profile(app).cagri!!.idler.size == 2 }
        s.destroy()
    }
}
