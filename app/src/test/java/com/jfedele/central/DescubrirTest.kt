package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescubrirTest {
    private class Memoria : GuardaCamaras, GuardaEncontradas {
        override var camaras: List<CamaraCentral> = emptyList()
        override var encontradas: List<CamaraEncontrada> = emptyList()
        override var ultimaBusqueda: Long = 0L
    }

    private val guarda = Memoria()
    private var reloj = 1_000_000L
    private var enRed: List<Hallazgo> = emptyList()
    private val buscador = Buscador(guarda, { guarda.camaras }, { enRed }, { reloj })

    // Respuesta real de una cámara ONVIF, con IPs de documentación (prefijo de SOAP con guion, como Thingino).
    private val probeMatches = """<?xml version="1.0" encoding="UTF-8"?>
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">
        <SOAP-ENV:Body><d:ProbeMatches><d:ProbeMatch>
          <wsa:EndpointReference><wsa:Address>urn:uuid:2419d68a-2dd2-21b2-a205-ec3dc5f9a1b0</wsa:Address></wsa:EndpointReference>
          <d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types>
          <d:Scopes>onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/hardware/Pan%20v3 onvif://www.onvif.org/name/Thingino</d:Scopes>
          <d:XAddrs>http://10.0.0.80:8080/onvif/device_service</d:XAddrs>
          <d:MetadataVersion>1</d:MetadataVersion>
        </d:ProbeMatch><d:ProbeMatch>
          <wsa:EndpointReference><wsa:Address>urn:uuid:aaaaaaaa-0000-0000-0000-000000000001</wsa:Address></wsa:EndpointReference>
          <d:XAddrs>http://203.0.113.5/onvif/device_service</d:XAddrs>
        </d:ProbeMatch></d:ProbeMatches></SOAP-ENV:Body></SOAP-ENV:Envelope>"""

    @Test
    fun `lee el ProbeMatch y descarta direcciones de afuera`() {
        val l = WsDiscovery.leer(probeMatches)
        assertEquals(1, l.size)
        val h = l[0]
        assertEquals("2419d68a-2dd2-21b2-a205-ec3dc5f9a1b0", h.id)
        assertEquals("10.0.0.80", h.host)
        assertEquals(8080, h.puertoOnvif)
        assertEquals("Thingino", h.fabricante)
        assertEquals("Pan v3", h.modelo)
        assertTrue(WsDiscovery.leer("<nada/>").isEmpty())
        assertEquals("ip-10-0-0-80", WsDiscovery.idDesde("", "10.0.0.80"))
    }

    @Test
    fun `el Probe pide NetworkVideoTransmitter`() {
        val p = WsDiscovery.probe("abc")
        assertTrue(p.contains("<d:Types>dn:NetworkVideoTransmitter</d:Types>"))
        assertTrue(p.contains("urn:uuid:abc"))
    }

    @Test
    fun `guarda, actualiza por host y conserva id y puerto`() {
        buscador.incorporar(listOf(Hallazgo("ip-10-0-0-81", "10.0.0.81")))
        reloj += 1000
        // Ahora contesta por ONVIF: mismo host, mismo registro (id estable), con puerto y modelo.
        buscador.incorporar(listOf(Hallazgo("uuid-1234-5678", "10.0.0.81", 8080, "Thingino", "Pan v3")))
        reloj += 1000
        // Una vuelta en que sólo respondió el 554: no pierde el puerto ONVIF ni el modelo.
        buscador.incorporar(listOf(Hallazgo("ip-10-0-0-81", "10.0.0.81")))
        val e = guarda.encontradas.single()
        assertEquals("ip-10-0-0-81", e.id)
        assertEquals(8080, e.puertoOnvif)
        assertEquals("Pan v3", e.modelo)
        assertEquals(1_000_000L, e.primeraVez)
        assertEquals(1_002_000L, e.ultimaVez)
        assertEquals(1_002_000L, guarda.ultimaBusqueda)
    }

    @Test
    fun `no lista las dadas de alta ni las ignoradas, y olvida las viejas`() {
        guarda.camaras = listOf(CamaraCentral("frente", "Frente", "10.0.0.80"))
        buscador.incorporar(listOf(Hallazgo("a", "10.0.0.80"), Hallazgo("b", "10.0.0.82"), Hallazgo("c", "10.0.0.83")))
        assertEquals(listOf("b", "c"), buscador.visibles().map { it.id })
        assertTrue(buscador.ignorar("c"))
        assertFalse(buscador.ignorar("no-existe"))
        assertEquals(listOf("b"), buscador.visibles().map { it.id })
        // La ignorada vuelve a aparecer en la red: sigue ignorada.
        buscador.incorporar(listOf(Hallazgo("c", "10.0.0.83")))
        assertEquals(listOf("b"), buscador.visibles().map { it.id })
        reloj += Buscador.OLVIDO + 1
        buscador.incorporar(listOf(Hallazgo("c", "10.0.0.83")))
        assertEquals(listOf("c"), guarda.encontradas.map { it.id })
    }

    @Test
    fun `la persistencia conserva todo`() {
        val l = listOf(CamaraEncontrada("x", "10.0.0.90", 80, "F", "M", 1, 2, ignorada = true))
        assertEquals(l, CamaraEncontrada.listaDesdeJson(CamaraEncontrada.listaAJson(l)))
    }

    // ---- API ----

    private var verificacion = Verificacion.VALIDA
    private val probadas = mutableListOf<CamaraCentral>()
    private val api = ApiCamaras(guarda, { 47813 }, buscador, { c -> probadas += c; verificacion }) { _, _, _ -> RespuestaOnvif(200, "") }

    private fun pedir(ruta: String, metodo: String = "GET", rol: Rol = Rol.ADMIN, cuerpo: String = "") = runBlocking {
        api.atender(Peticion(metodo, ruta, InetAddress.getLoopbackAddress(), rol, cuerpo), ruta.trim('/').split('/'))!!
    }

    @Test
    fun `rutas de encontradas solo para la administracion`() {
        enRed = listOf(Hallazgo("b", "10.0.0.82", 80, "Thingino", ""))
        assertEquals(403, pedir("/api/v1/admin/camaras/encontradas", rol = Rol.CELULAR).codigo)
        assertEquals(403, pedir("/api/v1/admin/camaras/buscar", "POST", Rol.DISPOSITIVO).codigo)
        assertEquals(202, pedir("/api/v1/admin/camaras/buscar", "POST").codigo)
        // La búsqueda corre en segundo plano: esperar a que termine.
        val hasta = System.currentTimeMillis() + 5000
        while (buscador.buscando && System.currentTimeMillis() < hasta) Thread.sleep(10)
        val r = pedir("/api/v1/admin/camaras/encontradas", rol = Rol.PANEL).cuerpo
        assertFalse(r.getBoolean("buscando"))
        assertEquals(reloj, r.getLong("ultimaBusqueda"))
        val c = r.getJSONArray("camaras").getJSONObject(0)
        assertEquals("b", c.getString("id"))
        assertEquals("10.0.0.82", c.getString("host"))
        assertFalse(c.has("ignorada"))
        assertEquals(200, pedir("/api/v1/admin/camaras/encontradas/b/ignorar", "POST").codigo)
        assertEquals(404, pedir("/api/v1/admin/camaras/encontradas/zz/ignorar", "POST").codigo)
        assertEquals(0, pedir("/api/v1/admin/camaras/encontradas").cuerpo.getJSONArray("camaras").length())
        assertEquals(405, pedir("/api/v1/admin/camaras/encontradas", "POST").codigo)
    }

    @Test
    fun `el alta prueba usuario y contrasena`() {
        val alta = """{"id":"cam-2","nombre":"Patio","host":"10.0.0.82","usuario":"u","contrasena":"x"}"""
        verificacion = Verificacion.CREDENCIALES
        val mal = pedir("/api/v1/admin/camaras", "POST", cuerpo = alta)
        assertEquals(400, mal.codigo)
        assertEquals("credenciales", mal.cuerpo.getString("error"))
        assertTrue(guarda.camaras.isEmpty())

        verificacion = Verificacion.SIN_RESPUESTA   // apagada: se guarda igual, avisando
        val sin = pedir("/api/v1/admin/camaras", "POST", cuerpo = alta)
        assertEquals(201, sin.codigo)
        assertFalse(sin.cuerpo.getBoolean("verificada"))

        // Sólo cambia el nombre: no vuelve a probar.
        probadas.clear()
        assertEquals(200, pedir("/api/v1/admin/camaras", "POST", cuerpo = """{"id":"cam-2","nombre":"Patio 2","host":"10.0.0.82"}""").codigo)
        assertTrue(probadas.isEmpty())

        verificacion = Verificacion.VALIDA
        val bien = pedir("/api/v1/admin/camaras", "POST", cuerpo = """{"id":"cam-2","nombre":"Patio","host":"10.0.0.82","contrasena":"y"}""")
        assertEquals(200, bien.codigo)
        assertTrue(bien.cuerpo.getBoolean("verificada"))
        assertEquals("y", probadas.single().contrasena)
        // Ya dada de alta: deja de figurar entre las encontradas.
        buscador.incorporar(listOf(Hallazgo("b", "10.0.0.82")))
        assertTrue(buscador.visibles().isEmpty())
    }

    @Test
    fun `firma y hora de ONVIF`() {
        val xml = "<tt:UTCDateTime><tt:Time><tt:Hour>3</tt:Hour><tt:Minute>4</tt:Minute><tt:Second>5</tt:Second></tt:Time>" +
            "<tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>15</tt:Day></tt:Date></tt:UTCDateTime>"
        assertEquals(java.time.Instant.parse("2026-12-15T03:04:05Z").toEpochMilli(), ApiCamaras.leerHoraUtc(xml))
        // Vector conocido: SHA-1(nonce + creado + contraseña) en Base64.
        val nonce = ByteArray(16) { it.toByte() }
        val s = ApiCamaras.seguridad("admin", "clave", nonce, java.time.Instant.parse("2026-12-15T03:04:05Z").toEpochMilli())
        val sha = java.security.MessageDigest.getInstance("SHA-1")
        sha.update(nonce); sha.update("2026-12-15T03:04:05Z".toByteArray()); sha.update("clave".toByteArray())
        assertTrue(s.contains(java.util.Base64.getEncoder().encodeToString(sha.digest())))
        assertTrue(s.contains("<Created xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">2026-12-15T03:04:05Z</Created>"))
        assertTrue(ApiCamaras.esErrorDeAutenticacion(401, ""))
        assertTrue(ApiCamaras.esErrorDeAutenticacion(400, "<env:Value>ter:NotAuthorized</env:Value>"))
        assertFalse(ApiCamaras.esErrorDeAutenticacion(200, "<GetDeviceInformationResponse/>"))
    }

    @Test fun avisaSoloLasCamarasNuevasQueNoEstanDeAlta() {
        val nuevas = mutableListOf<String>()
        val g = Memoria()
        g.camaras = listOf(CamaraCentral("frente", "Frente", "10.0.0.80"))
        val b = Buscador(g, { g.camaras }, { emptyList() }, { 1L }, alNueva = { nuevas += it.host })
        b.incorporar(listOf(Hallazgo("a", "10.0.0.80"), Hallazgo("b", "10.0.0.81", 80, "Thingino")))
        assertEquals(listOf("10.0.0.81"), nuevas)                 // la Frente ya está dada de alta
        b.incorporar(listOf(Hallazgo("b", "10.0.0.81")))
        assertEquals(1, nuevas.size)                              // ya conocida: no repite
    }
}