package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class ApiTest {
    private val link = MonitorLink(listOf("192.168.0.4"), 47811, "clave-del-monitor-123456")
    private val conMonitor = Equipo(id = "pc", nombre = "PC", mac = "94:DE:80:6B:62:9D", ip = "192.168.0.4", monitor = link)
    private val sinMonitor = Equipo(id = "nb", nombre = "Notebook", mac = "A4:BB:6D:12:90:EE", ip = "192.168.0.20")
    private val sinIp = Equipo(id = "tv", nombre = "TV", mac = "00:11:22:33:44:55")

    private class Falsa(var monitor: ResultadoMonitor, var tcp: Boolean) : Acciones {
        val encendidos = mutableListOf<String>()
        override suspend fun encender(e: Equipo) { encendidos += e.id }
        override suspend fun responde(e: Equipo) = tcp
        override suspend fun monitor(link: MonitorLink) = monitor
    }

    private fun api(f: Falsa) = Api({ listOf(conMonitor, sinMonitor, sinIp) }, f, "1.0")
    private fun pedir(a: Api, ruta: String, metodo: String = "GET") =
        runBlocking { a.atender(Peticion(metodo, ruta, InetAddress.getLoopbackAddress())) }

    @Test fun listaConEstadoDeCadaUno() {
        val f = Falsa(ResultadoMonitor.Ok(JSONObject().put("equipo", "PC"), "192.168.0.4"), tcp = false)
        val r = pedir(api(f), "/api/v1/equipos")
        assertEquals(200, r.codigo)
        val l = r.cuerpo.getJSONArray("equipos")
        assertEquals(3, l.length())
        assertTrue(l.getJSONObject(0).getBoolean("encendida"))
        assertTrue(l.getJSONObject(0).getBoolean("monitor"))
        assertFalse(l.getJSONObject(0).has("estado"))          // la lista no trae el estado completo
        assertFalse(l.getJSONObject(1).getBoolean("encendida"))
        assertTrue(l.getJSONObject(2).isNull("encendida"))     // sin IP ni Monitor no hay cómo saberlo
        assertFalse(r.cuerpo.toString().contains("clave-del-monitor"))  // la clave del Monitor nunca sale
    }

    @Test fun detalleTraeElEstadoDelMonitor() {
        val f = Falsa(ResultadoMonitor.Ok(JSONObject().put("equipo", "PC"), "192.168.0.4"), tcp = false)
        val r = pedir(api(f), "/api/v1/equipos/pc")
        assertEquals("PC", r.cuerpo.getJSONObject("estado").getString("equipo"))
        assertTrue(r.cuerpo.getBoolean("encendida"))
    }

    @Test fun detalleConProblemasDelMonitor() {
        val f = Falsa(ResultadoMonitor.Clave, tcp = false)
        var r = pedir(api(f), "/api/v1/equipos/pc")
        assertEquals("clave_monitor", r.cuerpo.getString("problema"))
        assertTrue(r.cuerpo.getBoolean("encendida"))           // el Monitor contestó: la PC está prendida

        f.monitor = ResultadoMonitor.SinRespuesta
        r = pedir(api(f), "/api/v1/equipos/pc")
        assertEquals("sin_respuesta", r.cuerpo.getString("problema"))
        assertFalse(r.cuerpo.getBoolean("encendida"))

        f.tcp = true                                            // Monitor cerrado pero la PC prendida
        r = pedir(api(f), "/api/v1/equipos/pc")
        assertTrue(r.cuerpo.getBoolean("encendida"))
    }

    @Test fun encenderSoloPorPost() {
        val f = Falsa(ResultadoMonitor.SinRespuesta, tcp = false)
        val a = api(f)
        assertEquals(405, pedir(a, "/api/v1/equipos/pc/encender").codigo)
        assertEquals(202, pedir(a, "/api/v1/equipos/pc/encender", "POST").codigo)
        assertEquals(listOf("pc"), f.encendidos)
        assertEquals(404, pedir(a, "/api/v1/equipos/otro/encender", "POST").codigo)
    }

    @Test fun rutasDesconocidas() {
        val a = api(Falsa(ResultadoMonitor.SinRespuesta, false))
        assertEquals(404, pedir(a, "/").codigo)
        assertEquals(404, pedir(a, "/api/v2/equipos").codigo)
        assertEquals("1.0", pedir(a, "/api/v1/central").cuerpo.getString("version"))
    }
}
