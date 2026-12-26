package com.kairodyne.mesh.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

// Kit codes signed in JS (test/kit-kodu-ornek.json, node test/kit-kodu-ornek-uret.mjs): Kotlin must accept and
// reject the same ones.
class KitKoduTest {
    private val o = JSONObject(File("../../test/kit-kodu-ornek.json").readText())
    private val imza = Base64.getDecoder().decode(o.getString("imzaAcik"))

    @Test fun acceptsSignedKits() {
        val g = o.getJSONObject("gecerli")
        for (kod in g.keys()) {
            val k = KitKodu.ac(kod, imza)
            assertNotNull(kod, k); k!!
            val b = g.getJSONObject(kod)
            assertEquals(b.getString("id"), k.id)
            assertEquals(b.getString("ad"), k.ad)
            assertEquals(b.getString("adres"), k.yerel)
            assertEquals(b.getString("cim"), k.cim)
            assertEquals(b.getLong("bitis"), k.bitis)
        }
    }

    @Test fun rejectsAlteredForeignExpiredOrOldKits() {
        val g = o.getJSONObject("gecersiz")
        for (ad in g.keys()) assertNull(ad, KitKodu.ac(g.getString(ad), imza))
        assertNull(KitKodu.ac(o.getJSONObject("gecerli").keys().next(), ByteArray(32) { 3 }))
        val kod = o.getJSONObject("gecerli").keys().next()
        assertNull("bitiş anında", KitKodu.ac(kod, imza, o.getJSONObject("gecerli").getJSONObject(kod).getLong("bitis")))
    }

    @Test fun withdrawalNamesTheKitExactly() {
        val k = KitKodu.ac(o.getJSONObject("gecerli").keys().next(), imza)!!
        assertTrue(k.iptalMi("#kitiptal1;aaaaaaaaaaaa,${k.id}"))
        assertFalse(k.iptalMi("#kitiptal1;${k.id}0"))
        assertFalse(k.iptalMi("Duyuru: ${k.id}"))
    }
}
