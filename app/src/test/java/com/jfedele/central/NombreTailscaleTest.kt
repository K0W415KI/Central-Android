package com.jfedele.central

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/** m5 del QA de la 2.3: el nombre MagicDNS de la Central para el enlace de invitación. */
class NombreTailscaleTest {
    /** Un DNS de mentira en localhost: contesta cada PTR con [nombre] (con un puntero de compresión), o no contesta. */
    private class DnsFalso(private val nombre: String?) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        var pedidos = 0
        init {
            thread(isDaemon = true) {
                val buf = ByteArray(512)
                while (!socket.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    runCatching { socket.receive(p) }.getOrElse { return@thread }
                    pedidos++
                    if (nombre == null) continue
                    val q = buf.copyOf(p.length)
                    val o = ByteArrayOutputStream()
                    o.write(q, 0, 2)                                   // mismo id
                    o.write(0x81); o.write(0x80)                       // respuesta, sin error
                    o.write(0); o.write(1); o.write(0); o.write(1); o.write(0); o.write(0); o.write(0); o.write(0)
                    o.write(q, 12, q.size - 12)                        // la pregunta tal cual
                    o.write(0xC0); o.write(12)                         // nombre: puntero a la pregunta
                    o.write(0); o.write(12); o.write(0); o.write(1)    // PTR, IN
                    o.write(0); o.write(0); o.write(0); o.write(60)    // TTL
                    val datos = ByteArrayOutputStream().apply {
                        nombre.split('.').filter { it.isNotEmpty() }.forEach { write(it.length); write(it.toByteArray()) }; write(0)
                    }.toByteArray()
                    o.write(datos.size shr 8); o.write(datos.size and 0xFF); o.write(datos)
                    val r = o.toByteArray()
                    socket.send(DatagramPacket(r, r.size, p.socketAddress))
                }
            }
        }
        val direccion get() = InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort)
        override fun close() = socket.close()
    }

    @Test fun leeElNombreDeLaRespuesta() = DnsFalso("a05-de-juan.tail1234.ts.net.").use { dns ->
        assertEquals("a05-de-juan.tail1234.ts.net", NombreTailscale(dns.direccion, 1000).de("100.82.129.79"))
    }

    @Test fun soloAceptaNombresDeTailscale() = DnsFalso("central.ejemplo.com.").use { dns ->
        assertNull(NombreTailscale(dns.direccion, 1000).de("100.82.129.79"))
    }

    @Test fun sinRespuestaNoHayNombreYNoTraba() = DnsFalso(null).use { dns ->
        val t = System.currentTimeMillis()
        assertNull(NombreTailscale(dns.direccion, 300).de("100.82.129.79"))
        assertTrue(System.currentTimeMillis() - t < 2000)
    }

    @Test fun guardaElNombreUnRato() = DnsFalso("a05.tail1234.ts.net").use { dns ->
        var ahora = 0L
        val n = NombreTailscale(dns.direccion, 1000) { ahora }
        repeat(3) { assertEquals("a05.tail1234.ts.net", n.de("100.82.129.79")) }
        Thread.sleep(200)
        assertEquals(1, dns.pedidos)
        ahora += 11 * 60_000L
        n.de("100.82.129.79"); Thread.sleep(200)
        assertEquals(2, dns.pedidos)
    }

    @Test fun elNombreVaDespuesDeLaIpDeTailscale() {
        val hosts = listOf("100.82.129.79", "192.168.0.50")
        assertEquals(listOf("100.82.129.79", "a05.tail1234.ts.net", "192.168.0.50"), Red.conNombreTailscale(hosts) { "a05.tail1234.ts.net" })
        assertEquals(hosts, Red.conNombreTailscale(hosts) { null })
        assertEquals(listOf("192.168.0.50"), Red.conNombreTailscale(listOf("192.168.0.50")) { error("sin Tailscale no se pregunta") })
    }

    @Test fun elPedidoEsUnPtrBienFormado() {
        val p = NombreTailscale.pedidoPtr(0x1234, "79.129.82.100.in-addr.arpa")
        assertEquals(0x12, p[0].toInt()); assertEquals(0x34, p[1].toInt())
        assertEquals(12, p[p.size - 3].toInt())                     // tipo PTR
    }

    /** Contra el DNS de Tailscale de verdad: sólo con QA_TAILSCALE_IP (una IP 100.x de un equipo del tailnet). */
    @Test fun contraElDnsDeTailscale() {
        val ip = System.getenv("QA_TAILSCALE_IP")
        assumeTrue("sin QA_TAILSCALE_IP", ip != null)
        val n = NombreTailscale().de(ip!!)
        println("nombre de $ip: $n")
        assertTrue("$n", n != null && n.endsWith(".ts.net"))
    }
}
