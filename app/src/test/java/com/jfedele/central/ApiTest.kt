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
    private val link = MonitorLink(listOf("192.168.0.50"), 47811, "clave-del-monitor-123456")
    private val conMonitor = Equipo(id = "pc", nombre = "PC", mac = "02:1A:2B:3C:4D:5E", ip = "192.168.0.50", monitor = link)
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
        override val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null })
        override val grupo = Grupo(object : GuardaGrupo {
            override var grupo: String? = null
            override var dispositivos: String? = null
        }, novedades = novedades, iteraciones = 1_000)
        override fun datosCentral() = JSONObject().put("nombre", "SM-A055M").put("hosts", org.json.JSONArray(listOf("100.64.0.10"))).put("puerto", 47812).put("pasarela", 47813)
    }

    private val datos = Memoria(listOf(conMonitor, sinMonitor, sinIp))
    private fun api(f: Falsa = Falsa(ResultadoMonitor.SinRespuesta(), false)) = Api(datos, f, "1.0")
    private fun pedir(a: Api, ruta: String, metodo: String = "GET", rol: Rol = Rol.CELULAR, cuerpo: String = "") =
        runBlocking { a.atender(Peticion(metodo, ruta, InetAddress.getLoopbackAddress(), rol, cuerpo)) }

    // ---- Equipos ----
    // Con una sesión del panel (todos los permisos). Antes se probaba con la clave fija de celulares del QR (Rol.CELULAR),
    // que desde la 1.7 no tiene permisos ni se acepta (ver Credenciales).

    @Test fun listaConEstadoDeCadaUno() {
        val f = Falsa(ResultadoMonitor.Ok(JSONObject().put("equipo", "PC"), "192.168.0.50"), tcp = false)
        val r = pedir(api(f), "/api/v1/equipos", rol = Rol.PANEL)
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
        val f = Falsa(ResultadoMonitor.Ok(JSONObject().put("equipo", "PC"), "192.168.0.50"), tcp = false)
        val r = pedir(api(f), "/api/v1/equipos/pc", rol = Rol.PANEL)
        assertEquals("PC", r.cuerpo.getJSONObject("estado").getString("equipo"))
        assertTrue(r.cuerpo.getBoolean("encendida"))
    }

    @Test fun detalleConProblemasDelMonitor() {
        val f = Falsa(ResultadoMonitor.Clave, tcp = false)
        var r = pedir(api(f), "/api/v1/equipos/pc", rol = Rol.PANEL)
        assertEquals("clave_monitor", r.cuerpo.getString("problema"))
        assertTrue(r.cuerpo.getBoolean("encendida"))           // el Monitor contestó: la PC está prendida

        f.monitor = ResultadoMonitor.SinRespuesta()
        r = pedir(api(f), "/api/v1/equipos/pc", rol = Rol.PANEL)
        assertEquals("sin_respuesta", r.cuerpo.getString("problema"))
        assertFalse(r.cuerpo.getBoolean("encendida"))

        f.tcp = true                                            // Monitor cerrado pero la PC prendida
        r = pedir(api(f), "/api/v1/equipos/pc", rol = Rol.PANEL)
        assertTrue(r.cuerpo.getBoolean("encendida"))
    }

    @Test fun encenderSoloPorPost() {
        val f = Falsa(ResultadoMonitor.SinRespuesta(), tcp = false)
        val a = api(f)
        assertEquals(405, pedir(a, "/api/v1/equipos/pc/encender", rol = Rol.PANEL).codigo)
        assertEquals(202, pedir(a, "/api/v1/equipos/pc/encender", "POST", rol = Rol.PANEL).codigo)
        assertEquals(listOf("pc"), f.encendidos)
        assertEquals(404, pedir(a, "/api/v1/equipos/otro/encender", "POST", rol = Rol.PANEL).codigo)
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
        assertEquals("192.168.0.50", pc.getString("ip"))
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
        pedir(a, "/api/v1/admin/equipos/pc", "PUT", Rol.ADMIN, """{"nombre":"Escritorio","mac":"02:1A:2B:3C:4D:5E","ip":"192.168.0.50"}""")
        assertEquals(link, datos.equipos.first { it.id == "pc" }.monitor)

        assertEquals(200, pedir(a, "/api/v1/admin/equipos/$id", "DELETE", Rol.ADMIN).codigo)
        assertNull(datos.equipos.firstOrNull { it.id == id })
    }

    @Test fun rechazaDatosInvalidos() {
        val a = api()
        listOf(
            """{"nombre":"","mac":"02:1A:2B:3C:4D:5E"}""",
            """{"nombre":"X","mac":"no-es-mac"}""",
            """{"nombre":"X","mac":"11:22:33:44:55:66","ip":"1.2.3.4/../x"}""",
            """{"nombre":"X","mac":"11:22:33:44:55:66","puerto":70000}""",
            "no es json",
        ).forEach { assertEquals(it, 400, pedir(a, "/api/v1/admin/equipos", "POST", Rol.ADMIN, it).codigo) }
        assertEquals(3, datos.equipos.size)
        // Otra PC con una MAC que ya está.
        val r = pedir(a, "/api/v1/admin/equipos/nb", "PUT", Rol.ADMIN, """{"nombre":"NB","mac":"02:1A:2B:3C:4D:5E"}""")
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
        assertEquals(409, publico(a, "POST", """{"usuario":"ana","contrasena":"una-clave-larga"}""").codigo)
        // Con la clave del QR (rol ADMIN) se crea sin contraseña actual.
        assertEquals(200, pedir(a, "/api/v1/admin/usuario", "POST", Rol.ADMIN, """{"usuario":"ana","contrasena":"una-clave-larga"}""").codigo)
        assertTrue(publico(a, "GET").cuerpo.getBoolean("hayUsuario"))
        assertEquals(401, publico(a, "POST", """{"usuario":"ana","contrasena":"otra"}""").codigo)
        val r = publico(a, "POST", """{"usuario":"ana","contrasena":"una-clave-larga","recordar":true}""")
        assertEquals(200, r.codigo)
        assertTrue(datos.cuenta.valida(r.cuerpo.getString("token")))
    }

    @Test fun desdeUnaSesionHaceFaltaLaContrasenaActual() {
        val a = api()
        datos.cuenta.crear("ana", "una-clave-larga")
        val token = datos.cuenta.entrar("ana", "una-clave-larga", false)!!.token
        fun cambiar(cuerpo: String) = runBlocking {
            a.atender(Peticion("POST", "/api/v1/admin/usuario", InetAddress.getLoopbackAddress(), Rol.PANEL, cuerpo, token))
        }
        assertEquals(403, cambiar("""{"usuario":"ana","contrasena":"nueva-clave-larga","actual":"mal"}""").codigo)
        assertEquals(200, cambiar("""{"usuario":"ana","contrasena":"nueva-clave-larga","actual":"una-clave-larga"}""").codigo)
        assertFalse(datos.cuenta.valida(token))   // cambiar la contraseña cierra las sesiones
    }

    @Test fun lasSesionesAdministranPeroLosCelularesNo() {
        val a = api()
        assertEquals(200, pedir(a, "/api/v1/admin/equipos", rol = Rol.PANEL).codigo)
        assertEquals(403, pedir(a, "/api/v1/admin/usuario", rol = Rol.CELULAR).codigo)
        assertEquals(403, pedir(a, "/api/v1/admin/usuario", "POST", Rol.CELULAR, """{"usuario":"x","contrasena":"una-clave-larga"}""").codigo)
    }

    @Test fun laCuentaUnicaPasaAlAdministradorMasAntiguo() {
        val a = api()
        datos.cuenta.crear("ana", "una-clave-larga")
        val primera = datos.grupo.vincular("moto edge", "wol").getOrThrow().persona        // de antes: sin usuario
        val r = publico(a, "POST", """{"usuario":"ana","contrasena":"una-clave-larga"}""")
        assertEquals(200, r.codigo)
        assertEquals(primera.id, datos.cuenta.personaDe(r.cuerpo.getString("token")))
        assertEquals("ana", datos.grupo.persona(primera.id)!!.usuario)                     // mismo usuario y contraseña
        assertFalse(datos.cuenta.hayUsuario)                                                // la cuenta única ya no existe
        assertTrue(publico(a, "GET").cuerpo.getBoolean("hayUsuario"))
        // Desde ahora entra con su persona, y con la misma contraseña también desde Umbral.
        assertEquals(200, publico(a, "POST", """{"usuario":"ana","contrasena":"una-clave-larga"}""").codigo)
        assertTrue(datos.grupo.entrar("ana", "una-clave-larga", "Tablet", "wol").isSuccess)
    }

    @Test fun alPanelEntranLosAdministradoresConSuUsuario() {
        val a = api()
        val admin = primera(a)
        val idAdmin = datos.grupo.validar(admin)!!.persona.id
        datos.grupo.crearUsuario(idAdmin, "juan", "una-clave-larga").getOrThrow()
        invitada(a, admin)                                                                   // mama, no administra
        assertEquals(401, publico(a, "POST", """{"usuario":"juan","contrasena":"equivocada!!"}""").codigo)
        val no = publico(a, "POST", """{"usuario":"mama","contrasena":"otra-clave-larga"}""")
        assertEquals(403, no.codigo)
        assertEquals("solo_administracion", no.cuerpo.getString("error"))
        val token = publico(a, "POST", """{"usuario":"juan","contrasena":"una-clave-larga"}""").cuerpo.getString("token")
        assertEquals(idAdmin, datos.cuenta.personaDe(token))
        val yo = runBlocking { a.atender(Peticion("GET", "/api/v1/admin/usuario", InetAddress.getLoopbackAddress(), Rol.PANEL, "", token)) }.cuerpo
        assertEquals("juan", yo.getString("usuario"))
        assertTrue(yo.getBoolean("personas"))

        // Cambiar la contraseña desde el panel es cambiar la de Umbral, y cierra sus sesiones del panel.
        fun cambiar(cuerpo: String) = runBlocking {
            a.atender(Peticion("POST", "/api/v1/admin/usuario", InetAddress.getLoopbackAddress(), Rol.PANEL, cuerpo, token))
        }
        assertEquals(403, cambiar("""{"usuario":"juan","contrasena":"nueva-clave-larga","actual":"mal"}""").codigo)
        assertEquals(200, cambiar("""{"usuario":"juan","contrasena":"nueva-clave-larga","actual":"una-clave-larga"}""").codigo)
        assertFalse(datos.cuenta.valida(token))
        assertTrue(datos.grupo.entrar("juan", "nueva-clave-larga", "Tablet", "wol").isSuccess)

        // Si la olvida, con el QR de la Central (rol ADMIN) se restablece sin la actual; una sesión común no puede.
        assertEquals(403, pedir(a, "/api/v1/admin/usuario", "POST", Rol.PANEL, """{"usuario":"juan","contrasena":"recuperada-123"}""").codigo)
        assertEquals(200, pedir(a, "/api/v1/admin/usuario", "POST", Rol.ADMIN, """{"usuario":"juan","contrasena":"recuperada-123"}""").codigo)
        assertEquals(404, pedir(a, "/api/v1/admin/usuario", "POST", Rol.ADMIN, """{"usuario":"mama","contrasena":"recuperada-123"}""").codigo)
        assertEquals(200, publico(a, "POST", """{"usuario":"juan","contrasena":"recuperada-123"}""").codigo)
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

    // ---- Vínculo automático (sólo la casa vacía) ----

    private val app = mapOf("x-central-app" to "wol")

    private fun publicoApp(a: Api, ruta: String, cuerpo: String, ip: String = "100.64.0.20", cabeceras: Map<String, String> = app) =
        a.publico(Peticion("POST", ruta, InetAddress.getByName(ip), cuerpo = cuerpo, cabeceras = cabeceras))!!

    private fun vincular(a: Api, ip: String, cabeceras: Map<String, String>, cuerpo: String = """{"dispositivo":"moto edge 60"}""") =
        publicoApp(a, "/api/v1/vincular", cuerpo, ip, cabeceras)

    @Test fun vinculaSoloPorTailscaleConElHeaderYSinOrigin() {
        val a = api()
        assertEquals(403, vincular(a, "192.168.0.5", app).codigo)                                     // desde la LAN, no
        assertEquals(400, vincular(a, "100.64.0.20", emptyMap()).codigo)                               // sin header (navegador)
        assertEquals(400, vincular(a, "100.64.0.20", mapOf("x-central-app" to "otra")).codigo)
        assertEquals(403, vincular(a, "100.64.0.20", mapOf("x-central-app" to "wol", "origin" to "https://malo.com")).codigo)
        assertTrue(datos.grupo.vacia())
        val r = vincular(a, "100.64.0.20", app)
        assertEquals(201, r.codigo)
        assertTrue(r.contarIntento)                                                                     // cuenta para el bloqueo
        val clave = r.cuerpo.getString("clave")
        assertEquals("100.64.0.10", r.cuerpo.getJSONObject("central").getJSONArray("hosts").getString(0))
        val acceso = datos.grupo.validar(clave)!!
        assertEquals("moto edge 60", acceso.dispositivo.modelo)
        assertEquals("wol", acceso.dispositivo.app)
        assertTrue(acceso.persona.admin)
        assertFalse(datos.grupo.validar(r.cuerpo.getString("claveAvisos"))!!.completa)
        // Las apps anteriores leen el id de la persona en «dispositivo».
        assertEquals(acceso.persona.id, r.cuerpo.getJSONObject("dispositivo").getString("id"))
    }

    @Test fun conLaCasaArmadaHaceFaltaUnaInvitacion() {
        val a = api()
        vincular(a, "100.64.0.20", app)
        val r = vincular(a, "100.64.0.21", app, """{"dispositivo":"moto g7"}""")
        assertEquals(403, r.codigo)
        assertEquals("necesita_invitacion", r.cuerpo.getString("error"))
        assertEquals(1, datos.grupo.personas().size)
    }

    @Test fun losDispositivosSeVenYSeSacanDesdeLaAdministracion() {
        val a = api()
        val clave = vincular(a, "100.64.0.20", mapOf("x-central-app" to "camaras")).cuerpo.getString("clave")
        val l = pedir(a, "/api/v1/admin/dispositivos", rol = Rol.PANEL).cuerpo.getJSONArray("dispositivos")
        assertEquals(1, l.length())
        assertFalse(l.toString().contains("hash"))
        assertEquals(401, pedir(a, "/api/v1/admin/dispositivos", rol = Rol.DISPOSITIVO).codigo)         // sin clave válida
        val id = l.getJSONObject(0).getString("id")
        assertEquals(200, pedir(a, "/api/v1/admin/dispositivos/$id", "DELETE", Rol.PANEL).codigo)
        assertNull(datos.grupo.validar(clave))
        assertEquals(404, pedir(a, "/api/v1/admin/dispositivos/$id", "DELETE", Rol.PANEL).codigo)
    }

    // ---- Grupo de la casa ----

    private fun miembro(a: Api, ruta: String, clave: String, metodo: String = "GET", cuerpo: String = "",
                        ip: String = "100.64.0.20", cabeceras: Map<String, String> = emptyMap()) =
        runBlocking { a.atender(Peticion(metodo, ruta, InetAddress.getByName(ip), Rol.DISPOSITIVO, cuerpo, clave, cabeceras)) }

    /** La primera persona, que administra: su clave. */
    private fun primera(a: Api): String = vincular(a, "100.64.0.20", app).cuerpo.getString("clave")

    /** Invita y se une: la respuesta de `/unirse`. */
    private fun invitada(a: Api, admin: String, permisos: String = "{}", usuario: String = "mama", esAdmin: Boolean = false): Respuesta {
        val inv = miembro(a, "/api/v1/grupo/invitaciones", admin, "POST",
            """{"nombre":"Mamá","admin":$esAdmin,"permisos":$permisos,"venceHoras":24}""")
        assertEquals(201, inv.codigo)
        val codigo = inv.cuerpo.getString("codigo")
        return publicoApp(a, "/api/v1/unirse", """{"codigo":"$codigo","usuario":"$usuario","contrasena":"otra-clave-larga","dispositivo":"Galaxy A14"}""")
    }

    @Test fun invitarYUnirseDesdeAfuera() {
        val a = api()
        val admin = primera(a)
        val inv = miembro(a, "/api/v1/grupo/invitaciones", admin, "POST", """{"nombre":"Mamá","permisos":{"equipos":["pc"]}}""").cuerpo
        val codigo = inv.getString("codigo")
        val enlace = inv.getString("enlace")
        assertTrue(enlace.startsWith("umbral://unirse?v=1&n=SM-A055M&h=100.64.0.10&p=47812&c="))
        assertTrue(enlace.endsWith(codigo))
        val pendientes = miembro(a, "/api/v1/grupo/invitaciones", admin).cuerpo.getJSONArray("invitaciones")
        assertEquals(1, pendientes.length())
        assertFalse(pendientes.toString().contains(codigo))                       // la lista no trae el código
        assertFalse(pendientes.toString().contains("hash"))

        // Sin header de app (una página web) no se atiende.
        assertEquals(400, publicoApp(a, "/api/v1/unirse", """{"codigo":"$codigo"}""", cabeceras = emptyMap()).codigo)
        val mal = publicoApp(a, "/api/v1/unirse", """{"codigo":"otro","usuario":"mama","contrasena":"otra-clave-larga"}""")
        assertEquals(401, mal.codigo)                                              // cuenta como intento fallido
        val r = publicoApp(a, "/api/v1/unirse", """{"codigo":"$codigo","usuario":"mama","contrasena":"otra-clave-larga","dispositivo":"A14"}""")
        assertEquals(201, r.codigo)
        assertEquals("Mamá", r.cuerpo.getJSONObject("persona").getString("nombre"))
        assertFalse(r.cuerpo.getJSONObject("persona").getBoolean("admin"))
        val otra = publicoApp(a, "/api/v1/unirse", """{"codigo":"$codigo","usuario":"otra","contrasena":"otra-clave-larga"}""")
        assertEquals(410, otra.codigo)
        assertEquals("codigo_usado", otra.cuerpo.getString("error"))
        assertTrue(otra.contarIntento)
        // Un miembro común no puede invitar.
        assertEquals(403, miembro(a, "/api/v1/grupo/invitaciones", r.cuerpo.getString("clave"), "POST", """{"nombre":"X"}""").codigo)
    }

    @Test fun cadaUnoVeSoloLoQueLePermitieron() {
        val a = api(Falsa(ResultadoMonitor.Ok(JSONObject().put("cpu", 10), "192.168.0.50"), tcp = true))
        val admin = primera(a)
        val r = invitada(a, admin, """{"equipos":["pc"],"monitor":false,"camaras":[],"presencia":false}""")
        val clave = r.cuerpo.getString("clave")

        val equipos = miembro(a, "/api/v1/equipos", clave).cuerpo.getJSONArray("equipos")
        assertEquals(1, equipos.length())
        assertEquals("pc", equipos.getJSONObject(0).getString("id"))
        val pc = miembro(a, "/api/v1/equipos/pc", clave).cuerpo
        assertTrue(pc.getBoolean("encendida"))
        assertFalse(pc.has("estado"))                                               // sin permiso de Monitor
        assertEquals(403, miembro(a, "/api/v1/equipos/nb", clave).codigo)
        assertEquals(403, miembro(a, "/api/v1/equipos/nb/encender", clave, "POST").codigo)
        assertEquals(202, miembro(a, "/api/v1/equipos/pc/encender", clave, "POST").codigo)

        // Sin presencia ve a los demás pero no dónde están (a sí misma sí).
        miembro(a, "/api/v1/grupo", admin, cabeceras = mapOf("x-central-lugar" to "casa"))
        val g = miembro(a, "/api/v1/grupo", clave).cuerpo
        val yo = g.getString("yo")
        val miembros = (0 until g.getJSONArray("miembros").length()).map { g.getJSONArray("miembros").getJSONObject(it) }
        assertTrue(miembros.first { it.getString("id") != yo }.isNull("lugar"))
        assertFalse(g.getJSONObject("permisos").getBoolean("presencia"))
        assertFalse(miembros.first().has("permisos"))                              // los permisos de los demás, sólo administradores

        // El administrador ve todo y le puede cambiar los permisos.
        assertEquals(3, miembro(a, "/api/v1/equipos", admin).cuerpo.getJSONArray("equipos").length())
        val cambio = miembro(a, "/api/v1/grupo/$yo", admin, "PUT", """{"permisos":{"equipos":"todos","monitor":true}}""")
        assertEquals(200, cambio.codigo)
        assertEquals("todos", cambio.cuerpo.getJSONObject("permisos").getString("equipos"))
        assertEquals(3, miembro(a, "/api/v1/equipos", clave).cuerpo.getJSONArray("equipos").length())
        assertTrue(miembro(a, "/api/v1/equipos/pc", clave).cuerpo.has("estado"))
    }

    @Test fun lasNovedadesRespetanLosPermisos() {
        val a = api()
        val admin = primera(a)
        val r = invitada(a, admin, """{"equipos":["pc"],"presencia":false}""")
        val avisos = r.cuerpo.getString("claveAvisos")
        datos.novedades.anotar("pc_encendida", "PC", "", objeto = "pc:pc")
        datos.novedades.anotar("pc_encendida", "Notebook", "", objeto = "pc:nb")
        datos.novedades.anotar("llego", "Juan llegó", "", objeto = Novedad.LUGAR)
        datos.novedades.anotar("camara_encontrada", "Cámara", "", soloAdmin = true)
        val n = miembro(a, "/api/v1/novedades", avisos).cuerpo
        val titulos = (0 until n.getJSONArray("novedades").length()).map { n.getJSONArray("novedades").getJSONObject(it).getString("titulo") }
        assertEquals(listOf("PC"), titulos.filterNot { it.endsWith("se unió a la casa") })
        assertEquals(r.cuerpo.getJSONObject("persona").getString("id"), n.getString("yo"))
        assertEquals(6, miembro(a, "/api/v1/novedades", admin).cuerpo.getJSONArray("novedades").length())   // 2 «se unió» + 4
    }

    @Test fun laClaveDeAvisosSoloLeeNovedades() {
        val a = api()
        primera(a)
        val r = vincular(a, "100.64.0.20", app)                                      // ya hay casa: 403
        assertEquals(403, r.codigo)
        val admin = datos.grupo.personas().first()
        val alta = datos.grupo.entrar("x", "y", "z", "wol")                          // sin usuario: no entra
        assertTrue(alta.isFailure)
        datos.grupo.crearUsuario(admin.id, "juan", "una-clave-larga").getOrThrow()
        val tablet = publicoApp(a, "/api/v1/entrar", """{"usuario":"juan","contrasena":"una-clave-larga","dispositivo":"Tablet"}""").cuerpo
        val avisos = tablet.getString("claveAvisos")
        assertEquals(200, miembro(a, "/api/v1/novedades", avisos).codigo)
        for (ruta in listOf("/api/v1/equipos", "/api/v1/grupo", "/api/v1/admin/equipos", "/api/v1/camaras")) {
            val x = miembro(a, ruta, avisos)
            assertEquals(ruta, 403, x.codigo)
            assertEquals("clave_de_avisos", x.cuerpo.getString("error"))
        }
        assertEquals(200, miembro(a, "/api/v1/admin/equipos", tablet.getString("clave")).codigo)
    }

    @Test fun entrarYRecuperarLaContrasena() {
        val a = api()
        val admin = primera(a)
        val mama = invitada(a, admin)
        val id = mama.cuerpo.getJSONObject("persona").getString("id")
        assertEquals(401, publicoApp(a, "/api/v1/entrar", """{"usuario":"mama","contrasena":"equivocada!!","dispositivo":"X"}""").codigo)
        assertEquals(201, publicoApp(a, "/api/v1/entrar", """{"usuario":"mama","contrasena":"otra-clave-larga","dispositivo":"Tablet"}""").codigo)
        assertEquals(2, miembro(a, "/api/v1/grupo/yo/dispositivos", mama.cuerpo.getString("clave")).cuerpo.getJSONArray("dispositivos").length())

        assertEquals(403, miembro(a, "/api/v1/grupo/$id/recuperacion", mama.cuerpo.getString("clave"), "POST").codigo)
        val codigo = miembro(a, "/api/v1/grupo/$id/recuperacion", admin, "POST").cuerpo.getString("codigo")
        assertEquals(200, publicoApp(a, "/api/v1/recuperar", """{"codigo":"$codigo","contrasena":"recuperada-123"}""").codigo)
        assertEquals(201, publicoApp(a, "/api/v1/entrar", """{"usuario":"mama","contrasena":"recuperada-123","dispositivo":"Otro"}""").codigo)
        assertEquals(410, publicoApp(a, "/api/v1/recuperar", """{"codigo":"$codigo","contrasena":"otra-vez-1234"}""").codigo)
    }

    @Test fun cadaUnoManejaLoSuyo() {
        val a = api()
        val admin = primera(a)
        val mama = invitada(a, admin)
        val clave = mama.cuerpo.getString("clave")
        assertEquals("Mami", miembro(a, "/api/v1/grupo/yo", clave, "PUT", """{"nombre":" Mami "}""").cuerpo.getString("nombre"))
        assertEquals(400, miembro(a, "/api/v1/grupo/yo", clave, "PUT", """{"nombre":"  "}""").codigo)
        assertEquals(403, miembro(a, "/api/v1/grupo/yo/contrasena", clave, "PUT", """{"actual":"mala-mala-mala","nueva":"nueva-clave-larga"}""").codigo)
        assertEquals(200, miembro(a, "/api/v1/grupo/yo/contrasena", clave, "PUT", """{"actual":"otra-clave-larga","nueva":"nueva-clave-larga"}""").codigo)
        // Se va de la casa: su clave deja de valer.
        assertEquals(200, miembro(a, "/api/v1/grupo/yo", clave, "DELETE").codigo)
        assertNull(datos.grupo.validar(clave))
    }

    @Test fun elPrimeroAdministraYPuedeNombrarAOtros() {
        val a = api()
        val admin = primera(a)
        val r = invitada(a, admin)
        val otro = r.cuerpo.getString("clave")
        val idOtro = r.cuerpo.getJSONObject("persona").getString("id")

        val g = miembro(a, "/api/v1/grupo", otro)
        assertEquals(200, g.codigo)
        assertEquals(idOtro, g.cuerpo.getString("yo"))
        assertFalse(g.cuerpo.getBoolean("administro"))
        assertEquals(2, g.cuerpo.getJSONArray("miembros").length())
        assertFalse(g.cuerpo.toString().contains("hash"))

        assertEquals(403, miembro(a, "/api/v1/admin/equipos", otro).codigo)
        assertEquals(403, miembro(a, "/api/v1/grupo/$idOtro", otro, "PUT", """{"admin":true}""").codigo)
        assertEquals(200, miembro(a, "/api/v1/admin/equipos", admin).codigo)
        assertTrue(miembro(a, "/api/v1/grupo", admin).cuerpo.getBoolean("administro"))
        assertTrue(miembro(a, "/api/v1/grupo/$idOtro", admin, "PUT", """{"admin":true,"nombre":"Ana"}""").cuerpo.getBoolean("admin"))
        assertEquals(200, miembro(a, "/api/v1/admin/equipos", otro).codigo)
        assertEquals("Ana", datos.grupo.persona(idOtro)!!.nombre)
    }

    @Test fun nuncaQuedaLaCasaSinAdministrador() {
        val a = api()
        val clave = primera(a)
        val id = datos.grupo.validar(clave)!!.persona.id
        invitada(a, clave)
        val quitar = miembro(a, "/api/v1/grupo/$id", clave, "PUT", """{"admin":false}""")
        assertEquals(409, quitar.codigo)
        assertEquals("ultimo_admin", quitar.cuerpo.getString("error"))
        assertEquals(409, miembro(a, "/api/v1/grupo/$id", clave, "DELETE").codigo)
        assertEquals(409, miembro(a, "/api/v1/grupo/yo", clave, "DELETE").codigo)
        assertNotNull(datos.grupo.validar(clave))
    }

    @Test fun cadaUnoDiceDondeEsta() {
        val a = api()
        val clave = primera(a)
        val id = datos.grupo.validar(clave)!!.persona.id
        fun lugar() = datos.grupo.lugar(id, datos.grupo.dispositivos())
        assertNull(lugar())
        miembro(a, "/api/v1/grupo", clave)                                          // por Tailscale sin decir nada: no se sabe
        assertNull(lugar())
        miembro(a, "/api/v1/grupo", clave, cabeceras = mapOf("x-central-lugar" to "afuera"))
        assertEquals("afuera", lugar())
        miembro(a, "/api/v1/grupo", clave, ip = "192.168.0.60")                     // por la red local: en casa
        assertEquals("casa", lugar())
        miembro(a, "/api/v1/grupo", clave, cabeceras = mapOf("x-central-lugar" to "cualquiera"))
        assertEquals("casa", lugar())                                               // un valor raro no cambia nada
    }

    @Test fun sinSerMiembroNoSeVeElGrupo() {
        val a = api()
        assertEquals(403, pedir(a, "/api/v1/grupo").codigo)                         // la clave del QR no es miembro
        assertEquals(401, pedir(a, "/api/v1/grupo", rol = Rol.DISPOSITIVO).codigo)  // clave que ya no existe
        assertEquals(200, pedir(a, "/api/v1/grupo", rol = Rol.PANEL).codigo)        // el panel sí
    }
}
