package com.kairodyne.mesh.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

// The kit's raw-socket http to a local ÇİM: the request body arrives whole; status and body come back.
class YerelHttpTest {
    private fun sunucu(yanit: (String, ByteArray) -> ByteArray): ServerSocket {
        val ss = ServerSocket(0)
        thread(isDaemon = true) {
            while (!ss.isClosed) runCatching {
                ss.accept().use { s ->
                    val g = s.getInputStream()
                    val bas = StringBuilder()
                    while (!bas.endsWith("\r\n\r\n")) bas.append(g.read().toChar())
                    val n = Regex("(?im)^content-length:\\s*(\\d+)").find(bas)!!.groupValues[1].toInt()
                    val govde = ByteArray(n).also { var o = 0; while (o < n) o += g.read(it, o, n - o) }
                    s.getOutputStream().write(yanit(bas.lines().first(), govde))
                }
            }
        }
        return ss
    }

    @Test fun postsAndReadsBack() {
        val ss = sunucu { ilk, govde ->
            if (ilk.startsWith("GET /saglik")) "HTTP/1.1 503 X\r\nContent-Length: 0\r\n\r\n".toByteArray()
            else { val b = byteArrayOf(govde.size.toByte()) + govde.reversedArray(); "HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\n\r\n".toByteArray() + b }
        }
        ss.use {
            val adres = "http://127.0.0.1:${ss.localPort}"
            val (kod, govde) = YerelHttp.istek(adres, "/v1/acil/toplu", byteArrayOf(1, 2, 3, 4, 5))
            assertEquals(200, kod)
            assertArrayEquals(byteArrayOf(5, 5, 4, 3, 2, 1), govde)
            assertEquals(503, YerelHttp.istek(adres, "/saglik", null).first)
        }
    }
}
