package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApiCamarasTest {
    private class Memoria : GuardaCamaras { override var camaras: List<CamaraCentral> = emptyList() }

    private val guarda = Memoria()
    private val reenviados = mutableListOf<Triple<String, String, String>>()
    private val api = ApiCamaras(guarda, { 47813 }) { c, servicio, sobre ->
        reenviados += Triple(c.id, servicio, sobre)
        RespuestaOnvif(200, "<ok/>")
    }

    private fun pedir(ruta: String, metodo: String = "GET", rol: Rol = Rol.CELULAR, cuerpo: String = "",
                      permisos: Permisos = Permisos.TODOS) = runBlocking {
        val seg = ruta.trim('/').split('/')
        // Con rol DISPOSITIVO, una persona de la casa con [permisos] (la Api la resuelve antes de llegar acá).
        val acceso = if (rol == Rol.DISPOSITIVO) Acceso(Persona("p", "Mamá", permisos = permisos), Dispositivo("d", "p", "A14", "wol", "h"), true) else null
        api.atender(Peticion(metodo, ruta, InetAddress.getLoopbackAddress(), rol, cuerpo, acceso = acceso), seg)
    }

    private val alta = """{"id":"cam-1","nombre":"Frente","host":"192.168.0.70"}"""

    @Test
    fun `alta solo con administracion y solo IP de casa`() {
        assertEquals(403, pedir("/api/v1/admin/camaras", "POST", Rol.CELULAR, alta)!!.codigo)
        assertEquals(201, pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, alta)!!.codigo)
        assertEquals(200, pedir("/api/v1/admin/camaras", "POST", Rol.PANEL, alta)!!.codigo) // mismo id: cambio
        val afuera = """{"id":"x","nombre":"X","host":"8.8.8.8"}"""
        assertEquals(400, pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, afuera)!!.codigo)
        for (id in listOf("encontradas", "buscar")) {
            val reservado = """{"id":"$id","nombre":"X","host":"192.168.0.71"}"""
            assertEquals(400, pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, reservado)!!.codigo)
        }
        assertEquals(1, guarda.camaras.size)
        assertEquals(554, guarda.camaras[0].puertoRtsp)
    }

    @Test
    fun `una sesion del panel ve la lista sin direcciones y el puerto de la pasarela`() {
        // Antes era la clave fija de celulares del QR (Rol.CELULAR): desde la 1.7 no tiene permisos (ver Credenciales).
        pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, alta)
        val r = pedir("/api/v1/camaras", rol = Rol.PANEL)!!
        val o = r.cuerpo
        assertEquals(47813, o.getInt("pasarela"))
        val c = o.getJSONArray("camaras").getJSONObject(0)
        assertEquals("cam-1", c.getString("id"))
        assertFalse(c.has("host"))
    }

    @Test
    fun `reenvia ONVIF solo a servicios conocidos de camaras dadas de alta`() {
        pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, alta)
        val r = pedir("/api/v1/camaras/cam-1/onvif/ptz_service", "POST", Rol.DISPOSITIVO, cuerpo = "<s:Envelope/>")!!
        assertEquals(200, r.codigo)
        assertEquals("<ok/>", String(r.datos))
        assertEquals(listOf(Triple("cam-1", "ptz_service", "<s:Envelope/>")), reenviados)
        assertEquals(404, pedir("/api/v1/camaras/cam-1/onvif/../../etc", "POST", Rol.DISPOSITIVO)!!.codigo)
        assertEquals(404, pedir("/api/v1/camaras/otra/onvif/ptz_service", "POST", Rol.DISPOSITIVO)!!.codigo)
        // Ni la clave de administración del QR ni un pedido sin persona mueven cámaras.
        assertEquals(403, pedir("/api/v1/camaras/cam-1/onvif/ptz_service", "POST", Rol.ADMIN, "<s:Envelope/>")!!.codigo)
        assertEquals(403, pedir("/api/v1/camaras/cam-1/onvif/ptz_service", "POST", Rol.CELULAR, "<s:Envelope/>")!!.codigo)
    }

    @Test
    fun `baja y rutas ajenas`() {
        pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, alta)
        assertEquals(200, pedir("/api/v1/admin/camaras/cam-1", "DELETE", Rol.ADMIN)!!.codigo)
        assertTrue(guarda.camaras.isEmpty())
        assertEquals(null, pedir("/api/v1/equipos"))
        assertEquals(null, pedir("/api/v1/admin/equipos", rol = Rol.ADMIN))
    }

    @Test
    fun `validacion de IP de casa`() {
        assertTrue(CamaraCentral.ipDeCasa("192.168.0.70"))
        assertTrue(CamaraCentral.ipDeCasa("10.1.2.3"))
        assertTrue(CamaraCentral.ipDeCasa("172.20.0.1"))
        assertFalse(CamaraCentral.ipDeCasa("172.32.0.1"))
        assertFalse(CamaraCentral.ipDeCasa("100.64.0.1"))
        assertFalse(CamaraCentral.ipDeCasa("camara.local"))
        assertFalse(CamaraCentral.ipDeCasa("192.168.0.300"))
        assertEquals(JSONObject().put("a", 1).toString(), """{"a":1}""")
    }

    @Test
    fun `las credenciales se guardan y solo las recibe un dispositivo vinculado`() {
        val conClave = """{"id":"cam-1","nombre":"Frente","host":"192.168.0.70","usuario":"admin","contrasena":"secreta-123"}"""
        assertEquals(201, pedir("/api/v1/admin/camaras", "POST", Rol.ADMIN, conClave)!!.codigo)
        // La administración nunca ve la contraseña.
        val admin = pedir("/api/v1/admin/camaras", rol = Rol.PANEL)!!.cuerpo.toString()
        assertFalse(admin.contains("secreta-123"))
        assertTrue(admin.contains("\"tieneContrasena\":true"))
        // Editar sin contraseña conserva la que estaba.
        pedir("/api/v1/admin/camaras", "POST", Rol.PANEL, """{"id":"cam-1","nombre":"Frente nuevo","host":"192.168.0.70"}""")
        assertEquals("secreta-123", guarda.camaras[0].contrasena)
        assertEquals("admin", guarda.camaras[0].usuario)
        // La clave vieja del QR ve sólo la lista; un dispositivo vinculado, la cámara completa.
        assertFalse(pedir("/api/v1/camaras", rol = Rol.CELULAR)!!.cuerpo.toString().contains("secreta-123"))
        val c = pedir("/api/v1/camaras", rol = Rol.DISPOSITIVO)!!.cuerpo.getJSONArray("camaras").getJSONObject(0)
        assertEquals("secreta-123", c.getString("contrasena"))
        assertEquals("192.168.0.70", c.getString("host"))
        // Sin permiso para esa cámara, ni aparece ni se mueve.
        val sinPermiso = Permisos(camaras = setOf("otra"))
        assertEquals(0, pedir("/api/v1/camaras", rol = Rol.DISPOSITIVO, permisos = sinPermiso)!!.cuerpo.getJSONArray("camaras").length())
        assertEquals(403, pedir("/api/v1/camaras/cam-1/onvif/ptz", "POST", Rol.DISPOSITIVO, "<x/>", sinPermiso)!!.codigo)
    }
}