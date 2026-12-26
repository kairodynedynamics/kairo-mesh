package com.kairodyne.mesh.core

import java.util.Base64

/**
 * A field-kit code (see src/kurum.js kitKoduImzala): turns an authority's phone into a kit at an assembly area or on a
 * vehicle. Signed with the authority's announcement key, which the phone already trusts through the approved
 * authority code: a stranger cannot point kits at his own laptop. Each code is issued to one person or device, has
 * its own id and an end date, and the authority can withdraw it on its own ("#kitiptal1" notices).
 *   KAIROKIT2 ; <kit id, 12 hex> ; <kit name> ; <local ÇİM address, or empty> ; <ÇİM id> ; <end, ms> ; <signature>
 */
internal class KitKodu(val id: String, val ad: String, val yerel: String, val cim: String, val bitis: Long) {
    /** Is this kit withdrawn by the notice text [metin] ("#kitiptal1;<id>,<id>,…")? */
    fun iptalMi(metin: String) = metin.startsWith(IPTAL) && id in metin.substring(IPTAL.length).split(",")

    companion object {
        private val ONEK = "kairo-kit-2\n".toByteArray()
        const val IPTAL = "#kitiptal1;"
        private val KIMLIK = Regex("^[0-9a-f]{12}$")
        private val CIM = Regex("^[a-z0-9-]{2,30}$")
        private val SAYI = Regex("^[0-9]{1,15}$")

        /** The kit, or null when the code is malformed, not signed by [signPub], or past its end date. */
        fun ac(code: String, signPub: ByteArray, simdi: Long = System.currentTimeMillis()): KitKodu? = runCatching {
            val p = code.trim().split(";")
            if (p.size != 7 || p[0] != "KAIROKIT2" || !KIMLIK.matches(p[1]) || p[2].isEmpty() || !CIM.matches(p[4]) || !SAYI.matches(p[5])) return null
            if (p[3].isNotEmpty() && !p[3].startsWith("http")) return null
            val msg = ONEK + p.subList(0, 6).joinToString(";").toByteArray()
            if (!verifySignature(signPub, msg, Base64.getDecoder().decode(p[6]))) return null
            val bitis = p[5].toLong()
            if (bitis <= simdi) return null
            KitKodu(p[1], p[2], p[3], p[4], bitis)
        }.getOrNull()
    }
}
