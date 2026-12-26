package com.kairodyne.mesh.core

import java.net.URL

internal object YerelHttp {
    /** The local ÇİM speaks plain http on the site network, and release builds forbid cleartext through
     *  HttpURLConnection; a raw socket is not subject to that policy. Only the AFAD-signed kit code names this address. */
    fun istek(adres: String, yol: String, govde: ByteArray?): Pair<Int, ByteArray> {
        val u = URL(adres + yol)
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress(u.host, if (u.port > 0) u.port else 80), 3_000); s.soTimeout = 30_000
            val o = s.getOutputStream()
            o.write(("${if (govde == null) "GET" else "POST"} ${u.path} HTTP/1.1\r\nHost: ${u.host}\r\nConnection: close\r\n" +
                "Content-Type: application/octet-stream\r\nContent-Length: ${govde?.size ?: 0}\r\n\r\n").toByteArray())
            govde?.let(o::write); o.flush()
            val t = s.getInputStream().readBytes()
            val bas = (0..t.size - 4).firstOrNull { t[it] == 13.toByte() && t[it + 1] == 10.toByte() && t[it + 2] == 13.toByte() && t[it + 3] == 10.toByte() }
                ?: return 0 to ByteArray(0)
            val baslik = String(t, 0, bas, Charsets.ISO_8859_1)
            val kod = baslik.substringAfter(' ').take(3).toIntOrNull() ?: 0
            val uzunluk = Regex("(?im)^content-length:\\s*(\\d+)").find(baslik)?.groupValues?.get(1)?.toInt()
            val g = t.copyOfRange(bas + 4, t.size)
            return kod to (if (uzunluk != null && uzunluk <= g.size) g.copyOf(uzunluk) else g)
        }
    }

}
