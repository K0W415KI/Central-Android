package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class EquiposTest {
    @Test fun leeElCodigoDelMonitor() {
        val v = VinculoMonitor.parse(
            "wolmon://vincular?v=1&n=DESKTOP-65278U8&h=192.168.0.4%2C100.101.7.3&p=47811&k=Qk1tY3J0eV9jbGF2ZV9kZV9wcnVlYmFfMTIz&m=94-de-80-6b-62-9d"
        )!!
        val e = v.comoEquipo()!!
        assertEquals("DESKTOP-65278U8", e.nombre)
        assertEquals("94:DE:80:6B:62:9D", e.mac)
        assertEquals("192.168.0.4", e.ip)                       // la de casa, no la de Tailscale
        assertEquals(listOf("192.168.0.4", "100.101.7.3"), e.monitor!!.hosts)
    }

    @Test fun rechazaOtrosCodigos() {
        listOf("https://example.com", "wolmon://vincular?v=2&h=1.2.3.4&k=abcdefghijklmnopqrstu", "wolcentral://vincular?v=1")
            .forEach { assertNull(it, VinculoMonitor.parse(it)) }
    }

    @Test fun sinMacNoArmaEquipo() {
        val v = VinculoMonitor.parse("wolmon://vincular?v=1&n=PC&h=10.0.0.5&k=abcdefghijklmnopqrstuvwxyz012345")!!
        assertNull(v.comoEquipo())
    }

    @Test fun equiposIdaYVuelta() {
        val l = listOf(
            Equipo(nombre = "PC", mac = "94:DE:80:6B:62:9D", ip = "192.168.0.4", monitor = MonitorLink(listOf("192.168.0.4"), 47811, "k".repeat(20))),
            Equipo(nombre = "NB", mac = "A4:BB:6D:12:90:EE", puerto = 22),
        )
        assertEquals(l, Equipo.listaDesdeJson(Equipo.listaAJson(l)))
    }

    @Test fun enlaceDeVinculo() {
        val e = Vinculo.enlace("moto g7", listOf("100.90.1.2", "192.168.0.30"), 47812, "a_b-c")
        assertEquals("wolcentral://vincular?v=1&n=moto+g7&h=100.90.1.2%2C192.168.0.30&p=47812&k=a_b-c", e)
    }

    @Test fun broadcastYMagicPacket() {
        assertEquals("192.168.0.255", Red.calcularBroadcast(InetAddress.getByName("192.168.0.30").address, 24).hostAddress)
        val p = Red.magicPacket(Red.bytesMac("94:DE:80:6B:62:9D"))
        assertEquals(102, p.size)
        assertEquals(0x94.toByte(), p[6])
        assertEquals(0x9D.toByte(), p[101])
    }
}
