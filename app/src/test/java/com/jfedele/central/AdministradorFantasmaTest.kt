package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Issue #10: después de migrar desde la 1.6, el rol de administrador puede quedar en un registro viejo del mismo celular
 * (se volvió a vincular y la 1.6 lo tomó como un miembro nuevo). Estas pruebas reproducen ese grupo y verifican que hay
 * caminos para pasar el rol (panel, pantalla de la Central), que revocar el último dispositivo de alguien lo informa,
 * que se avisa de los administradores sin uso, que se respeta [Grupo.ULTIMO_ADMIN] y que un miembro común no puede
 * usar nada de esto.
 */
@RunWith(AndroidJUnit4::class)
class AdministradorFantasmaTest {
    private fun hora(dia: Int, h: Int, m: Int) =
        ZonedDateTime.of(2026, 12, dia, h, m, 0, 0, ZoneId.of("America/Argentina/Buenos_Aires")).toInstant().toEpochMilli()

    private var ahora = hora(17, 10, 0)
    private val guarda = object : GuardaGrupo {
        override var grupo: String? = null
        override var dispositivos: String? = null
    }
    private val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null }) { ahora }
    private val grupo = Grupo(guarda, { ahora }, novedades, iteraciones = 1_000)
    private val cuenta = Cuenta(object : GuardaCuenta {
        override var usuario: String? = null
        override var contrasena: String? = null
        override var sesiones: String? = null
    }, iteraciones = 1_000)

    private val datos = object : Datos {
        override var equipos: List<Equipo> = listOf(Equipo(id = "pc", nombre = "PC", mac = "02:1A:2B:3C:4D:5E"))
        override fun info() = JSONObject().put("nombre", "SM-A055M")
        override fun enlaceCelulares() = ""
        override fun cambiarClaveCelulares() = ""
        override fun qrPng(texto: String) = byteArrayOf()
        override val cuenta = this@AdministradorFantasmaTest.cuenta
        override fun actualizacion() = JSONObject()
        override suspend fun buscarActualizacion() = JSONObject()
        override fun instalarActualizacion() {}
        override fun actualizarSola(si: Boolean) {}
        override val grupo = this@AdministradorFantasmaTest.grupo
        override fun datosCentral() = JSONObject().put("nombre", "SM-A055M").put("hosts", JSONArray(listOf("100.64.0.10"))).put("puerto", 47812)
        override val novedades = this@AdministradorFantasmaTest.novedades
    }
    private val api = Api(datos, object : Acciones {
        override suspend fun encender(e: Equipo) {}
        override suspend fun responde(e: Equipo) = false
        override suspend fun monitor(link: MonitorLink) = ResultadoMonitor.SinRespuesta()
    }, "1.7.2")

    private val claveVieja = "clave-del-14-12-0123456789abcdef"
    private val claveNueva = "clave-del-15-12-0123456789abcdef"
    private val modelo = "motorola edge 60 fusion"

    /**
     * El grupo de la 1.6 del caso real: el Motorola se vinculó el 14/12 22:31 (primero: administra) y otra vez el
     * 15/12 09:06 (reinstalación: miembro nuevo, sin rol). Más un TCL que no tiene nada que ver.
     */
    private fun casaDeLa16() {
        fun viejo(id: String, nombre: String, modelo: String, clave: String, admin: Boolean, creado: Long, ultimo: Long) =
            JSONObject().put("id", id).put("nombre", nombre).put("modelo", modelo).put("app", "wol")
                .put("hash", Contrasenas.sha256(clave)).put("admin", admin).put("creado", creado).put("ultimo", ultimo)
        guarda.dispositivos = JSONArray()
            .put(viejo("viejo", modelo, modelo, claveVieja, true, hora(14, 22, 31), hora(14, 22, 40)))
            .put(viejo("nuevo", modelo, modelo, claveNueva, false, hora(15, 9, 6), hora(17, 9, 55)))
            .put(viejo("tcl", "Mamá", "TCL 40 SE", "clave-del-tcl-0123456789abcdef", false, hora(15, 12, 0), hora(17, 8, 0)))
            .toString()
    }

    private fun pedir(ruta: String, metodo: String = "GET", rol: Rol = Rol.PANEL, cuerpo: String = "", clave: String? = null) =
        runBlocking { api.atender(Peticion(metodo, ruta, InetAddress.getByName("192.168.0.20"), rol, cuerpo, clave)) }

    private fun comoCelular(clave: String, ruta: String, metodo: String = "GET", cuerpo: String = "") =
        pedir(ruta, metodo, Rol.DISPOSITIVO, cuerpo, clave)

    private fun miembros(): List<JSONObject> = pedir("/api/v1/grupo").cuerpo.getJSONArray("miembros").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    // ---------------------------------------------------------------- la migración y el problema

    @Test fun laMigracionDejaElRolEnElRegistroViejo() {
        casaDeLa16()
        val personas = grupo.personas()
        assertTrue(personas.first { it.id == "viejo" }.admin)
        assertFalse(personas.first { it.id == "nuevo" }.admin)
        // El celular que de verdad se usa (la clave del 15/12) no administra: Umbral oculta «Invitar a alguien».
        val r = comoCelular(claveNueva, "/api/v1/grupo")
        assertEquals(200, r.codigo)
        assertFalse(r.cuerpo.getBoolean("administro"))
        assertEquals(403, comoCelular(claveNueva, "/api/v1/grupo/invitaciones", "POST", """{"nombre":"Ana"}""").codigo)
    }

    // ---------------------------------------------------------------- caminos para pasar el rol

    @Test fun desdeElPanelSeVeQuienEsQuienYSePasaElRol() {
        casaDeLa16()
        // La sección Personas: los dos registros del mismo modelo se distinguen por vinculado y último uso.
        val lista = miembros()
        val viejo = lista.first { it.getString("id") == "viejo" }
        val nuevo = lista.first { it.getString("id") == "nuevo" }
        assertEquals(modelo, viejo.getJSONArray("dispositivos").getJSONObject(0).getString("modelo"))
        assertEquals(modelo, nuevo.getJSONArray("dispositivos").getJSONObject(0).getString("modelo"))
        assertEquals(hora(14, 22, 31), viejo.getJSONArray("dispositivos").getJSONObject(0).getLong("creado"))
        assertEquals(hora(17, 9, 55), nuevo.getJSONArray("dispositivos").getJSONObject(0).getLong("ultimo"))
        assertTrue(viejo.getBoolean("admin"))
        assertTrue(viejo.has("permisos"))

        // Nombrar al registro nuevo, después sacar al viejo.
        assertEquals(200, pedir("/api/v1/grupo/nuevo", "PUT", cuerpo = """{"admin":true}""").codigo)
        assertEquals(200, pedir("/api/v1/grupo/viejo", "DELETE").codigo)
        assertTrue(comoCelular(claveNueva, "/api/v1/grupo").cuerpo.getBoolean("administro"))
        assertNull(grupo.validar(claveVieja))                                          // la clave vieja dejó de valer
        // Queda en las novedades de los administradores, con el origen.
        val n = novedades.desde(0, grupo.persona("nuevo")).last { it.tipo == "rol_cambiado" }
        assertEquals("$modelo ahora administra la casa", n.titulo)
        assertEquals("Desde el panel web.", n.texto)
    }

    @Test fun desdeLaPantallaDeLaCentralSeElige() {
        casaDeLa16()
        // La lista de la pantalla, del uso más reciente al más viejo: el celular que se usa va primero.
        val fichas = grupo.fichas()
        assertEquals(listOf("nuevo", "tcl", "viejo"), fichas.map { it.persona.id })
        assertEquals(hora(17, 9, 55), fichas.first().ultimo)
        // Lo que hace la pantalla al confirmar.
        assertTrue(grupo.cambiar("nuevo", admin = true, origen = "Desde la pantalla de la Central.").isSuccess)
        assertTrue(grupo.cambiar("viejo", admin = false, origen = "Desde la pantalla de la Central.").isSuccess)
        assertTrue(comoCelular(claveNueva, "/api/v1/grupo").cuerpo.getBoolean("administro"))
        assertFalse(grupo.persona("tcl")!!.admin)                                      // al TCL no se lo tocó
        assertEquals("Desde la pantalla de la Central.", novedades.desde(0, grupo.persona("nuevo")).last().texto)
    }

    @Test fun laSesionDelPanelDiceQuienEs() {
        casaDeLa16()
        // La cuenta única de la 1.6 pasa al administrador más antiguo (el registro viejo): el panel tiene que mostrarlo.
        val heredera = grupo.adoptarCuentaPanel("juan", Contrasenas.hash("clave-del-panel-1", 1_000))!!
        assertEquals("viejo", heredera.id)
        val token = cuenta.entrarComo("viejo", false).token
        val r = pedir("/api/v1/admin/usuario", clave = token)
        assertEquals("viejo", r.cuerpo.getString("persona"))
    }

    // ---------------------------------------------------------------- revocar el último dispositivo

    @Test fun revocarElUltimoDispositivoDeUnAdministradorLoInforma() {
        casaDeLa16()
        grupo.adoptarCuentaPanel("juan", Contrasenas.hash("clave-del-panel-1", 1_000))   // el viejo tiene usuario
        grupo.cambiar("nuevo", admin = true)
        val lista = pedir("/api/v1/admin/dispositivos").cuerpo.getJSONArray("dispositivos")
        val delViejo = (0 until lista.length()).map { lista.getJSONObject(it) }.first { it.getString("persona") == "viejo" }
        assertTrue(delViejo.getBoolean("unico"))
        assertTrue(delViejo.getBoolean("admin"))
        assertTrue(delViejo.getBoolean("tieneUsuario"))

        val r = pedir("/api/v1/admin/dispositivos/${delViejo.getString("id")}", "DELETE")
        assertEquals(200, r.codigo)
        assertTrue(r.cuerpo.getBoolean("sinDispositivos"))
        assertFalse(r.cuerpo.getBoolean("personaSacada"))
        assertTrue(r.cuerpo.getJSONObject("persona").getBoolean("admin"))
        // Sigue administrando sin dispositivos: el aviso lo muestra.
        val sinUso = pedir("/api/v1/admin/central").cuerpo.getJSONArray("administradoresSinUso")
        assertEquals(1, sinUso.length())
        assertEquals("viejo", sinUso.getJSONObject(0).getString("id"))
        assertEquals(AdministradorSinUso.SIN_DISPOSITIVOS, sinUso.getJSONObject(0).getString("motivo"))
        // La acción que ofrece el aviso: sacarla de la casa.
        assertEquals(200, pedir("/api/v1/grupo/viejo", "DELETE").codigo)
        assertEquals(0, pedir("/api/v1/admin/central").cuerpo.getJSONArray("administradoresSinUso").length())
    }

    @Test fun revocarElUltimoDispositivoDeAlguienSinUsuarioLaSaca() {
        casaDeLa16()
        val d = grupo.dispositivosDe("tcl").single()
        val r = pedir("/api/v1/admin/dispositivos/${d.id}", "DELETE")
        assertEquals(200, r.codigo)
        assertTrue(r.cuerpo.getBoolean("personaSacada"))
        assertNull(grupo.persona("tcl"))
    }

    @Test fun revocarUnoQueNoEsElUltimoNoLoMarca() {
        casaDeLa16()
        grupo.cambiar("nuevo", admin = true)
        grupo.crearUsuario("nuevo", "juan", "otra-clave-larga").getOrThrow()
        val tablet = grupo.entrar("juan", "otra-clave-larga", "Galaxy Tab A9", "wol").getOrThrow()
        val r = pedir("/api/v1/grupo/nuevo/dispositivos/${tablet.dispositivo.id}", "DELETE")
        assertEquals(200, r.codigo)
        assertFalse(r.cuerpo.getBoolean("sinDispositivos"))
        assertFalse(r.cuerpo.getBoolean("personaSacada"))
    }

    @Test fun avisaDeLosAdministradoresSinUso() {
        casaDeLa16()
        assertTrue(grupo.administradoresSinUso().isEmpty())                       // el viejo se usó hace 3 días
        ahora = hora(22, 10, 0)                                                     // ocho días después del 14/12
        val r = pedir("/api/v1/admin/central")
        assertEquals(Grupo.DIAS_SIN_USO, r.cuerpo.getInt("diasSinUso"))
        val a = r.cuerpo.getJSONArray("administradoresSinUso").getJSONObject(0)
        assertEquals("viejo", a.getString("id"))
        assertEquals(AdministradorSinUso.SIN_USO, a.getString("motivo"))
        assertEquals(hora(14, 22, 40), a.getLong("ultimo"))
        assertNotNull(avisoAdministradores(grupo.administradoresSinUso()))
        // Un miembro común sin uso no cuenta: el aviso es sólo de administradores.
        assertFalse(grupo.administradoresSinUso().any { it.persona.id == "tcl" })
    }

    // ---------------------------------------------------------------- ULTIMO_ADMIN

    @Test fun noSeQuedaSinAdministradores() {
        casaDeLa16()
        val r = pedir("/api/v1/grupo/viejo", "PUT", cuerpo = """{"admin":false}""")
        assertEquals(409, r.codigo)
        assertEquals(Grupo.ULTIMO_ADMIN, r.cuerpo.getString("error"))
        assertEquals(409, pedir("/api/v1/grupo/viejo", "DELETE").codigo)
        // Tampoco desde la pantalla de la Central.
        assertEquals(Grupo.ULTIMO_ADMIN, (grupo.cambiar("viejo", admin = false).exceptionOrNull() as FalloGrupo).codigo)
        // Ni revocando el último dispositivo de un administrador sin usuario (eso lo sacaría de la casa).
        val d = grupo.dispositivosDe("viejo").single()
        assertEquals(409, pedir("/api/v1/admin/dispositivos/${d.id}", "DELETE").codigo)
        assertTrue(grupo.persona("viejo")!!.admin)
        assertEquals(1, grupo.dispositivosDe("viejo").size)
    }

    // ---------------------------------------------------------------- autorizaciones

    @Test fun unMiembroComunNoPuedeUsarNadaDeEsto() {
        casaDeLa16()
        val idViejo = grupo.dispositivosDe("viejo").single().id
        val prohibidos = listOf(
            Triple("/api/v1/grupo/nuevo", "PUT", """{"admin":true}"""),               // nombrarse a sí mismo
            Triple("/api/v1/grupo/viejo", "PUT", """{"admin":false}"""),
            Triple("/api/v1/grupo/viejo", "DELETE", ""),
            Triple("/api/v1/grupo/viejo/dispositivos/$idViejo", "DELETE", ""),
            Triple("/api/v1/admin/dispositivos", "GET", ""),
            Triple("/api/v1/admin/dispositivos/$idViejo", "DELETE", ""),
            Triple("/api/v1/admin/central", "GET", ""),
        )
        for ((ruta, metodo, cuerpo) in prohibidos) {
            val r = comoCelular(claveNueva, ruta, metodo, cuerpo)
            assertEquals("$metodo $ruta", 403, r.codigo)
        }
        // Lo propio sólo cambia el nombre: «admin» se ignora.
        assertEquals(200, comoCelular(claveNueva, "/api/v1/grupo/yo", "PUT", """{"nombre":"Juan","admin":true}""").codigo)
        assertFalse(grupo.persona("nuevo")!!.admin)
        // La lista que ve un miembro común no trae dispositivos ni usuarios de los demás.
        val visto = comoCelular(claveNueva, "/api/v1/grupo").cuerpo.getJSONArray("miembros")
        for (i in 0 until visto.length()) assertFalse(visto.getJSONObject(i).has("dispositivos"))
        // Nada cambió.
        assertTrue(grupo.persona("viejo")!!.admin)
        assertEquals(3, grupo.personas().size)
        assertEquals(3, grupo.dispositivos().size)
    }

    @Test fun conLaClaveDeAvisosDeUnAdministradorTampoco() {
        val primera = grupo.vincular("moto edge", "wol", "juan", "una-clave-larga").getOrThrow()
        val (_, codigo) = grupo.invitar("Mamá", false, Permisos.TODOS, 48 * 3_600_000L, primera.persona.id).getOrThrow()
        val mama = grupo.unirse(codigo, "mama", "otra-clave-larga", "TCL 40 SE", "wol").getOrThrow()
        val r = comoCelular(primera.claveAvisos, "/api/v1/grupo/${mama.persona.id}", "PUT", """{"admin":true}""")
        assertEquals(403, r.codigo)
        assertEquals(403, comoCelular(primera.claveAvisos, "/api/v1/admin/central").codigo)
        assertFalse(grupo.persona(mama.persona.id)!!.admin)
        // Con la clave completa, sí.
        assertEquals(200, comoCelular(primera.clave, "/api/v1/grupo/${mama.persona.id}", "PUT", """{"admin":true}""").codigo)
    }
}
