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

    private class Memoria(override var equipos: List<Equipo>) : Datos {
        var clave = "c1"
        override fun info() = JSONObject().put("nombre", "moto g7")
        override fun enlaceCelulares() = "wolcentral://vincular?v=1&k=$clave"
        override fun cambiarClaveCelulares(): String { clave = "c2"; return enlaceCelulares() }
        override fun qrPng(texto: String) = byteArrayOf(1, 2, 3)
        override val cuenta = Cuenta(object : GuardaCuenta {
            override var usuario: String? = null
            override var contrasena: String? = null
            override var sesiones: String? = null
        }, iteraciones = 1_000)
        var sola = true
        var instalando = 0
        override fun actualizacion() = JSONObject().put("actual", "1.1").put("automatica", sola).put("disponible", JSONObject.NULL)
        override suspend fun buscarActualizacion() = actualizacion()
        override fun instalarActualizacion() { instalando++ }
        override fun actualizarSola(si: Boolean) { sola = si }
        override val dispositivos = Dispositivos(object : GuardaDispositivos { override var dispositivos: String? = null })
        override fun datosCentral() = JSONObject().put("nombre", "SM-A055M").put("hosts", org.json.JSONArray(listOf("100.82.129.79"))).put("puerto", 47812).put("pasarela", 47813)
    }

    private val datos = Memoria(listOf(conMonitor, sinMonitor, sinIp))
    private fun api(f: Falsa = Falsa(ResultadoMonitor.SinRespuesta(), false)) = Api(datos, f, "1.0")
    private fun pedir(a: Api, ruta: String, metodo: String = "GET", rol: Rol = Rol.CELULAR, cuerpo: String = "") =
        runBlocking { a.atender(Peticion(metodo, ruta, InetAddress.getLoopbackAddress(), rol, cuerpo)) }

    // ---- Celulares ----

    @Test fun listaConEstadoDeCadaUno() {
        val f = Falsa(ResultadoMonitor.Ok(JSONObject().put("equipo", "PC"), "192.168.0.4"), tcp = false)
        val r = pedir(api(f), "/api/v1/equipos")
        assertEquals(200, r.codigo)
        val l = r.cuerpo.getJSONArray("equipos")
        assertEquals(3, l.length())
        assertTrue(l.getJSONObject(0).getBoolean("encendida"))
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

        f.monitor = ResultadoMonitor.SinRespuesta()
        r = pedir(api(f), "/api/v1/equipos/pc")
        assertEquals("sin_respuesta", r.cuerpo.getString("problema"))
        assertFalse(r.cuerpo.getBoolean("encendida"))

        f.tcp = true                                            // Monitor cerrado pero la PC prendida
        r = pedir(api(f), "/api/v1/equipos/pc")
        assertTrue(r.cuerpo.getBoolean("encendida"))
    }

    @Test fun encenderSoloPorPost() {
        val f = Falsa(ResultadoMonitor.SinRespuesta(), tcp = false)
        val a = api(f)
        assertEquals(405, pedir(a, "/api/v1/equipos/pc/encender").codigo)
        assertEquals(202, pedir(a, "/api/v1/equipos/pc/encender", "POST").codigo)
        assertEquals(listOf("pc"), f.encendidos)
        assertEquals(404, pedir(a, "/api/v1/equipos/otro/encender", "POST").codigo)
    }

    @Test fun rutasDesconocidas() {
        val a = api()
        assertEquals(404, pedir(a, "/").codigo)
        assertEquals(404, pedir(a, "/api/v2/equipos").codigo)
        assertEquals("1.0", pedir(a, "/api/v1/central").cuerpo.getString("version"))
    }

    // ---- Panel de administración ----

    @Test fun administracionSoloConSuClave() {
        val a = api()
        assertEquals(403, pedir(a, "/api/v1/admin/equipos").codigo)
        assertEquals(403, pedir(a, "/api/v1/admin/vinculo/clave", "POST").codigo)
        assertEquals("c1", datos.clave)
        assertEquals(200, pedir(a, "/api/v1/admin/central", rol = Rol.ADMIN).codigo)
    }

    @Test fun configuracionSinLaClaveDelMonitor() {
        val r = pedir(api(), "/api/v1/admin/equipos", rol = Rol.ADMIN)
        val pc = r.cuerpo.getJSONArray("equipos").getJSONObject(0)
        assertEquals("192.168.0.4", pc.getString("ip"))
        assertEquals(47811, pc.getJSONObject("monitor").getInt("puerto"))
        assertFalse(r.cuerpo.toString().contains("clave-del-monitor"))
    }

    @Test fun altaCambioYBaja() {
        val a = api()
        var r = pedir(a, "/api/v1/admin/equipos", "POST", Rol.ADMIN, """{"nombre":"Servidor","mac":"00-11-32-ab-cd-01","ip":"192.168.0.10","puerto":22}""")
        assertEquals(201, r.codigo)
        val id = r.cuerpo.getString("id")
        assertEquals("00:11:32:AB:CD:01", datos.equipos.last().mac)

        r = pedir(a, "/api/v1/admin/equipos/$id", "PUT", Rol.ADMIN, """{"nombre":"Plex","mac":"00:11:32:AB:CD:01","ip":"","puerto":445}""")
        assertEquals(200, r.codigo)
        assertEquals("Plex", datos.equipos.last().nombre)
        assertEquals(445, datos.equipos.last().puerto)

        // El vínculo con el Monitor se conserva al editar desde el panel.
        pedir(a, "/api/v1/admin/equipos/pc", "PUT", Rol.ADMIN, """{"nombre":"Escritorio","mac":"94:DE:80:6B:62:9D","ip":"192.168.0.4"}""")
        assertEquals(link, datos.equipos.first { it.id == "pc" }.monitor)

        assertEquals(200, pedir(a, "/api/v1/admin/equipos/$id", "DELETE", Rol.ADMIN).codigo)
        assertNull(datos.equipos.firstOrNull { it.id == id })
    }

    @Test fun rechazaDatosInvalidos() {
        val a = api()
        listOf(
            """{"nombre":"","mac":"94:DE:80:6B:62:9D"}""",
            """{"nombre":"X","mac":"no-es-mac"}""",
            """{"nombre":"X","mac":"11:22:33:44:55:66","ip":"1.2.3.4/../x"}""",
            """{"nombre":"X","mac":"11:22:33:44:55:66","puerto":70000}""",
            "no es json",
        ).forEach { assertEquals(it, 400, pedir(a, "/api/v1/admin/equipos", "POST", Rol.ADMIN, it).codigo) }
        assertEquals(3, datos.equipos.size)
        // Otra PC con una MAC que ya está.
        val r = pedir(a, "/api/v1/admin/equipos/nb", "PUT", Rol.ADMIN, """{"nombre":"NB","mac":"94:DE:80:6B:62:9D"}""")
        assertEquals(400, r.codigo)
    }

    @Test fun altaDesdeElEnlaceDelMonitor() {
        val enlace = "wolmon://vincular?v=1&n=GAMER&h=192.168.0.9&p=47811&k=Qk1tY3J0eV9jbGF2ZV9kZV9wcnVlYmFfMTIz&m=AA:BB:CC:DD:EE:01"
        val r = pedir(api(), "/api/v1/admin/equipos", "POST", Rol.ADMIN, JSONObject().put("enlace", enlace).toString())
        assertEquals(201, r.codigo)
        assertEquals("GAMER", datos.equipos.last().nombre)
        assertNotNull(datos.equipos.last().monitor)
        assertFalse(r.cuerpo.toString().contains("Qk1tY3J0eV9jbGF2ZV9kZV9wcnVlYmFfMTIz"))
    }

    @Test fun claveDeLosCelulares() {
        val a = api()
        assertTrue(pedir(a, "/api/v1/admin/vinculo", rol = Rol.ADMIN).cuerpo.getString("enlace").endsWith("k=c1"))
        assertEquals("image/png", pedir(a, "/api/v1/admin/vinculo.png", rol = Rol.ADMIN).tipo)
        assertTrue(pedir(a, "/api/v1/admin/vinculo/clave", "POST", Rol.ADMIN).cuerpo.getString("enlace").endsWith("k=c2"))
    }

    // ---- Usuario y contraseña del panel ----

    private fun publico(a: Api, metodo: String, cuerpo: String = "") =
        a.publico(Peticion(metodo, "/api/v1/sesion", InetAddress.getLoopbackAddress(), cuerpo = cuerpo))!!

    @Test fun crearUsuarioConElQrYEntrar() {
        val a = api()
        assertFalse(publico(a, "GET").cuerpo.getBoolean("hayUsuario"))
        assertEquals(409, publico(a, "POST", """{"usuario":"jonatan","contrasena":"una-clave-larga"}""").codigo)
        // Con la clave del QR (rol ADMIN) se crea sin contraseña actual.
        assertEquals(200, pedir(a, "/api/v1/admin/usuario", "POST", Rol.ADMIN, """{"usuario":"jonatan","contrasena":"una-clave-larga"}""").codigo)
        assertTrue(publico(a, "GET").cuerpo.getBoolean("hayUsuario"))
        assertEquals(401, publico(a, "POST", """{"usuario":"jonatan","contrasena":"otra"}""").codigo)
        val r = publico(a, "POST", """{"usuario":"jonatan","contrasena":"una-clave-larga","recordar":true}""")
        assertEquals(200, r.codigo)
        assertTrue(datos.cuenta.valida(r.cuerpo.getString("token")))
    }

    @Test fun desdeUnaSesionHaceFaltaLaContrasenaActual() {
        val a = api()
        datos.cuenta.crear("jonatan", "una-clave-larga")
        val token = datos.cuenta.entrar("jonatan", "una-clave-larga", false)!!.token
        fun cambiar(cuerpo: String) = runBlocking {
            a.atender(Peticion("POST", "/api/v1/admin/usuario", InetAddress.getLoopbackAddress(), Rol.PANEL, cuerpo, token))
        }
        assertEquals(403, cambiar("""{"usuario":"jonatan","contrasena":"nueva-clave-larga","actual":"mal"}""").codigo)
        assertEquals(200, cambiar("""{"usuario":"jonatan","contrasena":"nueva-clave-larga","actual":"una-clave-larga"}""").codigo)
        assertFalse(datos.cuenta.valida(token))   // cambiar la contraseña cierra las sesiones
    }

    @Test fun lasSesionesAdministranPeroLosCelularesNo() {
        val a = api()
        assertEquals(200, pedir(a, "/api/v1/admin/equipos", rol = Rol.PANEL).codigo)
        assertEquals(403, pedir(a, "/api/v1/admin/usuario", rol = Rol.CELULAR).codigo)
        assertEquals(403, pedir(a, "/api/v1/admin/usuario", "POST", Rol.CELULAR, """{"usuario":"x","contrasena":"una-clave-larga"}""").codigo)
    }

    // ---- Actualizaciones ----

    @Test fun actualizacionesSoloDesdeLaAdministracion() {
        val a = api()
        assertEquals(403, pedir(a, "/api/v1/admin/actualizacion/instalar", "POST").codigo)
        assertEquals(0, datos.instalando)
        assertEquals("1.1", pedir(a, "/api/v1/admin/actualizacion", rol = Rol.PANEL).cuerpo.getString("actual"))
        assertEquals(202, pedir(a, "/api/v1/admin/actualizacion/instalar", "POST", Rol.PANEL).codigo)
        assertEquals(1, datos.instalando)
        assertEquals(400, pedir(a, "/api/v1/admin/actualizacion", "PUT", Rol.PANEL, "{}").codigo)
        assertFalse(pedir(a, "/api/v1/admin/actualizacion", "PUT", Rol.PANEL, """{"automatica":false}""").cuerpo.getBoolean("automatica"))
        assertFalse(datos.sola)
    }

    // ---- Vínculo automático (sin QR) ----

    private fun vincular(a: Api, ip: String, cabeceras: Map<String, String>, cuerpo: String = """{"dispositivo":"moto edge 60"}""") =
        a.publico(Peticion("POST", "/api/v1/vincular", InetAddress.getByName(ip), cuerpo = cuerpo, cabeceras = cabeceras))!!

    @Test fun vinculaSoloPorTailscaleConElHeaderYSinOrigin() {
        val a = api()
        assertEquals(403, vincular(a, "192.168.0.5", mapOf("x-central-app" to "wol")).codigo)          // desde la LAN, no
        assertEquals(400, vincular(a, "100.90.246.2", emptyMap()).codigo)                               // sin header (navegador)
        assertEquals(400, vincular(a, "100.90.246.2", mapOf("x-central-app" to "otra")).codigo)
        assertEquals(403, vincular(a, "100.90.246.2", mapOf("x-central-app" to "wol", "origin" to "https://malo.com")).codigo)
        assertTrue(datos.dispositivos.lista().isEmpty())
        val r = vincular(a, "100.90.246.2", mapOf("x-central-app" to "wol"))
        assertEquals(201, r.codigo)
        assertTrue(r.contarIntento)                                                                     // cuenta para el bloqueo
        val clave = r.cuerpo.getString("clave")
        assertEquals("100.82.129.79", r.cuerpo.getJSONObject("central").getJSONArray("hosts").getString(0))
        val d = datos.dispositivos.validar(clave)!!
        assertEquals("moto edge 60", d.nombre)
        assertEquals("wol", d.app)
        assertFalse(datos.dispositivos.lista().toString().contains(clave))                             // se guarda sólo el hash
    }

    @Test fun losDispositivosSeVenYSeRevocanDesdeLaAdministracion() {
        val a = api()
        val clave = vincular(a, "100.90.246.2", mapOf("x-central-app" to "camaras")).cuerpo.getString("clave")
        val l = pedir(a, "/api/v1/admin/dispositivos", rol = Rol.PANEL).cuerpo.getJSONArray("dispositivos")
        assertEquals(1, l.length())
        assertFalse(l.toString().contains("hash"))
        assertEquals(403, pedir(a, "/api/v1/admin/dispositivos", rol = Rol.DISPOSITIVO).codigo)         // un dispositivo no administra
        val id = l.getJSONObject(0).getString("id")
        assertEquals(200, pedir(a, "/api/v1/admin/dispositivos/$id", "DELETE", Rol.PANEL).codigo)
        assertNull(datos.dispositivos.validar(clave))
        assertEquals(404, pedir(a, "/api/v1/admin/dispositivos/$id", "DELETE", Rol.PANEL).codigo)
    }
}