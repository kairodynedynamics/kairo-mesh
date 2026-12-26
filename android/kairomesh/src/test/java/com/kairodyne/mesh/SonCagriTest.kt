package com.kairodyne.mesh

import com.kairodyne.mesh.core.Cevap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonCagriTest {
    private val c = SonCagri("enkaz", 3, 1000, listOf("a1"))

    @Test fun theStepsFollowTheAuthoritysNewestWordOnThisCall() {
        assertEquals(0, c.adim)
        assertEquals(1, c.ulasti("a1", 2000).adim)
        assertEquals("a follow-up's receipt is not the call's", 0, c.ulasti("b2", 2000).adim)
        val yolda = c.yanit(Cevap("a1", false, "yolda", "Ekip yola çıktı", 3000))
        assertEquals(2, yolda.adim)
        assertTrue("the answer proves the call arrived", yolda.aldi > 0)
        assertEquals("an older word does not step back", 2, yolda.yanit(Cevap("a1", false, "ekip", "x", 2500)).adim)
        assertEquals(3, yolda.yanit(Cevap("a1", true, "arama", "arıyoruz", 4000)).adim)
        val baska = c.yanit(Cevap("eski", true, "arama", "arıyoruz", 4000))
        assertEquals("another call's answer never moves this one", 0, baska.adim)
        assertEquals(listOf("Önceki çağrınız için: arıyoruz"), baska.mesajlar.map { it.second })
        assertEquals(0, c.yanit(Cevap(null, false, "yolda", "x", 1)).adim)
    }

    @Test fun aWithdrawnCallWaitsForTheCorrectionsReceipt() {
        val i = c.ulasti("a1", 2000).copy(iptal = "d1", aldi = 0)
        assertEquals(0L, i.ulasti("a1", 3000).aldi)
        assertEquals(3000L, i.ulasti("d1", 3000).aldi)
        assertTrue(i.gecerli(1000 + 3_599_000)); assertFalse(i.gecerli(1000 + 3_601_000)); assertTrue(c.gecerli(1000 + 3_601_000))
    }

    @Test fun survivesTheDisk() {
        val d = c.yanit(Cevap("a1", false, "", "Sizi duyduk; \"ses\" verin\n", 5000)).copy(kisi = null)
        assertEquals(d, SonCagri.oku(d.json()))
        assertNull(SonCagri.oku(null)); assertNull(SonCagri.oku("{bozuk"))
        assertEquals(SonCagri("barinma", 2, 9, listOf("x"), "var"), SonCagri.rapordan("{\"tur\":\"barinma\",\"kisi\":2,\"konum\":{}}", 9, listOf("x")))
    }
}
