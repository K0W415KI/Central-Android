package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pruebas de punta a punta de la Central 1.7: un servidor de verdad en localhost (ver [CasaDePrueba]) y pedidos HTTP
 * como los que mandan Umbral 2.3 y Umbral 2.2.
 */
@RunWith(AndroidJUnit4::class)
class PuntaAPuntaTest {
    private var casa: CasaDePrueba? = null
    private fun nueva(c: CasaDePrueba) = c.also { casa = it }

    @After fun cerrar() { casa?.cerrar() }

    private fun sha(s: String) = Contrasenas.sha256(s)

    /** Lista de miembros de la Central 1.6 (un objeto por celular, con el SHA-256 de su clave). */
    private fun viejo(id: String, nombre: String, clave: String, admin: Boolean = false, creado: Long = 1_000, lugar: String? = null) =
        JSONObject().put("id", id).put("nombre", nombre).put("app", "wol").put("hash", sha(clave)).put("creado", creado)
            .put("ultimo", creado).put("modelo", "Moto $nombre").put("admin", admin).put("lugar", lugar ?: JSONObject.NULL)

    // ---------------------------------------------------------------- migración desde la 1.6

    @Test fun migracionDesdeLa16ConservaMiembrosYClaves() {
        val viejos = JSONArray().put(viejo("a1", "Juan", "clave-juan-0123456789abcdef", admin = true, creado = 10, lugar = "casa"))
            .put(viejo("b2", "Mamá", "clave-mama-0123456789abcdef", creado = 20, lugar = "afuera"))
        val c = nueva(CasaDePrueba(dispositivosViejos = viejos.toString()))

        val juan = c.pedir("GET", "/api/v1/grupo", "clave-juan-0123456789abcdef")
        assertEquals(200, juan.codigo)
        assertEquals("a1", juan.json.getString("yo"))               // el id de la persona es el del miembro viejo
        assertTrue(juan.json.getBoolean("administro"))
        assertFalse(juan.json.getBoolean("tieneUsuario"))           // todavía tiene que crear su usuario
        assertEquals(2, juan.json.getJSONArray("miembros").length())
        val mama = c.pedir("GET", "/api/v1/grupo", "clave-mama-0123456789abcdef")
        assertEquals(200, mama.codigo)
        assertFalse(mama.json.getBoolean("administro"))
        // Migrados con todos los permisos: ve los equipos, las cámaras y dónde está cada uno.
        assertEquals(2, c.pedir("GET", "/api/v1/equipos", "clave-mama-0123456789abcdef").json.getJSONArray("equipos").length())
        assertEquals(2, c.pedir("GET", "/api/v1/camaras", "clave-mama-0123456789abcdef").json.getJSONArray("camaras").length())
        val lugares = mama.json.getJSONArray("miembros").let { a -> (0 until a.length()).associate { a.getJSONObject(it).getString("id") to a.getJSONObject(it).opt("lugar") } }
        assertEquals("casa", lugares["a1"])
        // La migración quedó guardada: el grupo nuevo existe y la siguiente lectura no la repite.
        assertNotNull(c.guardaGrupo.grupo)
        assertEquals(200, c.pedir("GET", "/api/v1/grupo", "clave-juan-0123456789abcdef").codigo)
    }

    @Test fun migracionSinAdministradorYConEntradasRotas() {
        val viejos = JSONArray()
            .put(viejo("z9", "Tablet", "clave-tablet-0123456789abcdef", creado = 50))
            .put(viejo("y8", "Abuela", "clave-abuela-0123456789abcdef", creado = 5))
            .put("esto no es un objeto")
            .put(JSONObject().put("id", "sin-hash").put("nombre", "Roto"))
            .put(JSONObject().put("hash", sha("x")).put("nombre", "Sin id"))
            .put(JSONObject().put("id", "raro").put("hash", sha("clave-rara-0123456789abcdef")).put("creado", 100).put("ultimo", "ayer").put("lugar", "marte"))
        val c = nueva(CasaDePrueba(dispositivosViejos = viejos.toString()))
        val abuela = c.pedir("GET", "/api/v1/grupo", "clave-abuela-0123456789abcdef")
        assertEquals(200, abuela.codigo)
        assertTrue("la más antigua pasa a administrar", abuela.json.getBoolean("administro"))
        assertEquals(3, abuela.json.getJSONArray("miembros").length())   // tablet, abuela y la del dato raro
        assertEquals(200, c.pedir("GET", "/api/v1/grupo", "clave-tablet-0123456789abcdef").codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/grupo", "clave-rara-0123456789abcdef").codigo)
    }

    /** Lo que hace Umbral 2.2 con una clave de miembro de la 1.6: sin clave de avisos, `/grupo`, `/novedades`, cámaras y video. */
    @Test fun umbral22SigueAndandoParaUnMiembroExistente() {
        val clave = "clave-vieja-0123456789abcdefgh"
        val c = nueva(CasaDePrueba(dispositivosViejos = JSONArray().put(viejo("m1", "Juan", clave, admin = true)).put(viejo("m2", "Ana", "clave-ana-0123456789abcdefghij")).toString()))
        assertEquals(200, c.pedir("GET", "/api/v1/grupo", clave, cabeceras = mapOf("X-Central-Lugar" to "casa")).codigo)
        val nov = c.pedir("GET", "/api/v1/novedades/0", clave)
        assertEquals(200, nov.codigo)
        assertTrue(nov.json.has("novedades"))
        val cams = c.pedir("GET", "/api/v1/camaras", clave)
        assertEquals(200, cams.codigo)
        assertEquals("clave-camara-frente", cams.json.getJSONArray("camaras").getJSONObject(0).optString("contrasena"))
        assertEquals("OK ECO DESCRIBE rtsp://x", c.video("frente", clave))
        assertEquals(202, c.pedir("POST", "/api/v1/equipos/pc/encender", clave).codigo)
        assertEquals(200, c.pedir("PUT", "/api/v1/grupo/m2", clave, JSONObject().put("admin", true).toString()).codigo)
        // Un celular nuevo con la 2.2 ya no se puede vincular solo: la casa tiene miembros.
        val v = c.deApp("/api/v1/vincular", JSONObject().put("dispositivo", "Moto nuevo"))
        assertEquals(403, v.codigo)
        assertEquals("necesita_invitacion", v.error)
        // La 2.3 pide su clave de avisos con la clave vieja, y desde ahí la usa en segundo plano.
        val avisos = c.pedir("POST", "/api/v1/grupo/yo/avisos", clave)
        assertEquals(200, avisos.codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/novedades/0", avisos.json.getString("claveAvisos")).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/grupo", clave).codigo)   // la completa sigue valiendo
    }

    // ---------------------------------------------------------------- invitaciones

    private fun parametros(enlace: String): Map<String, String> = URI(enlace).rawQuery.split('&').associate {
        val i = it.indexOf('='); URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
    }

    @Test fun invitacionDeUnSoloUsoDePuntaAPunta() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val r = c.pedir("POST", "/api/v1/grupo/invitaciones", admin,
            JSONObject().put("nombre", "Mamá").put("admin", false).put("permisos", JSONObject().put("equipos", "todos").put("monitor", false).put("camaras", JSONArray().put("frente")).put("presencia", true)).toString())
        assertEquals(201, r.codigo)
        val enlace = r.json.getString("enlace")
        assertTrue(enlace, enlace.startsWith("umbral://unirse?v=1&"))
        val q = parametros(enlace)
        assertEquals("Casa de Mamá & Papá", q["n"])
        assertEquals("100.64.0.10", q["h"]!!.split(',').first())       // Tailscale primero
        assertEquals("47812", q["p"])
        val codigo = q["c"]!!
        assertEquals(r.json.getString("codigo"), codigo)
        assertFalse(c.guardaGrupo.grupo!!.contains(codigo))             // sólo se guarda el hash

        val pendientes = c.pedir("GET", "/api/v1/grupo/invitaciones", admin).json.getJSONArray("invitaciones")
        assertEquals(1, pendientes.length())
        assertFalse(pendientes.getJSONObject(0).has("hash"))

        val u = c.unirse(codigo, "Mama.Gomez")
        assertEquals(201, u.codigo)
        assertEquals("mama.gomez", u.json.getJSONObject("persona").getString("usuario"))
        val clave = u.json.getString("clave")
        val g = c.pedir("GET", "/api/v1/grupo", clave).json
        assertFalse(g.getBoolean("administro"))
        assertEquals(1, c.pedir("GET", "/api/v1/camaras", clave).json.getJSONArray("camaras").length())
        // Segundo uso: 410, y ya no aparece como pendiente.
        val otra = c.unirse(codigo, "intruso")
        assertEquals(410, otra.codigo)
        assertEquals("codigo_usado", otra.error)
        assertEquals(0, c.pedir("GET", "/api/v1/grupo/invitaciones", admin).json.getJSONArray("invitaciones").length())
        // La novedad para la casa.
        val nov = c.pedir("GET", "/api/v1/novedades/0", admin).json.getJSONArray("novedades")
        assertTrue((0 until nov.length()).any { nov.getJSONObject(it).getString("texto").contains("invitación de") })
    }

    @Test fun usuarioOcupadoOContrasenaDebilNoGastanElCodigo() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin("juan")
        val codigo = c.invitar(admin, "Ana")
        assertEquals("usuario_ocupado", c.unirse(codigo, "JUAN").error)
        assertEquals("contrasena_debil", c.unirse(codigo, "ana", "corta").error)
        assertEquals("contrasena_debil", c.unirse(codigo, "ana", "1234567890").error)
        assertEquals("usuario_invalido", c.unirse(codigo, "a").error)
        assertEquals(201, c.unirse(codigo, "ana").codigo)
    }

    @Test fun invitacionVencidaRevocadaYMaximoDeDiez() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val vence = c.invitar(admin, "Primo", horas = 1)
        c.reloj.avanzar(3_600_001)
        val v = c.unirse(vence, "primo")
        assertEquals(410, v.codigo)
        assertEquals("codigo_vencido", v.error)

        val revocar = c.pedir("POST", "/api/v1/grupo/invitaciones", admin, JSONObject().put("nombre", "Tío").toString()).json
        assertEquals(200, c.pedir("DELETE", "/api/v1/grupo/invitaciones/${revocar.getString("id")}", admin).codigo)
        val r = c.unirse(revocar.getString("codigo"), "tio")
        assertEquals(401, r.codigo)
        assertEquals("codigo_invalido", r.error)
        assertEquals("codigo_invalido", c.unirse("no-existe-0123456789abcdef", "nadie").error)

        repeat(10) { c.invitar(admin, "Persona $it") }
        val once = c.pedir("POST", "/api/v1/grupo/invitaciones", admin, JSONObject().put("nombre", "Once").toString())
        assertEquals(409, once.codigo)
        assertEquals("demasiadas_invitaciones", once.error)
        // Vigencia fuera de rango.
        assertEquals(400, c.pedir("POST", "/api/v1/grupo/invitaciones", admin, JSONObject().put("nombre", "X").put("venceHoras", 24 * 8).toString()).codigo)
    }

    @Test fun dosUnirseALaVezConElMismoCodigoSoloUnoEntra() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val codigo = c.invitar(admin, "Ana")
        val n = 8
        val listos = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(n)
        val futuros = (1..n).map { i ->
            pool.submit<Int> {
                listos.await()
                c.deApp("/api/v1/unirse", JSONObject().put("codigo", codigo).put("usuario", "ana$i").put("contrasena", "otra-clave-larga-$i").put("dispositivo", "X")).codigo
            }
        }
        listos.countDown()
        val codigos = futuros.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals("respuestas: $codigos", 1, codigos.count { it == 201 })
        val miembros = c.pedir("GET", "/api/v1/grupo", admin).json.getJSONArray("miembros")
        assertEquals(2, miembros.length())
    }

    // ---------------------------------------------------------------- seguridad

    @Test fun sinClaveSoloLoPublico() {
        val c = nueva(CasaDePrueba())
        c.primerAdmin()
        for (ruta in listOf("/api/v1/equipos", "/api/v1/grupo", "/api/v1/camaras", "/api/v1/novedades", "/api/v1/admin/central", "/api/v1/grupo/invitaciones")) {
            assertEquals(ruta, 401, c.pedir("GET", ruta).codigo)
            c.relojServidor.avanzar(61_000)
        }
        assertEquals(200, c.pedir("GET", "/api/v1/sesion").codigo)
        // Sin X-Central-App o con Origin, las rutas de las apps no se atienden.
        val cuerpo = JSONObject().put("usuario", "juan").put("contrasena", "una-clave-larga-1").put("dispositivo", "X").toString()
        assertEquals("app_desconocida", c.pedir("POST", "/api/v1/entrar", cuerpo = cuerpo).error)
        assertEquals("app_desconocida", c.pedir("POST", "/api/v1/entrar", cuerpo = cuerpo, app = "navegador").error)
        // (HttpURLConnection no deja mandar Origin: se arma el pedido a mano.)
        assertTrue(c.crudo("POST", "/api/v1/entrar", cuerpo, mapOf("X-Central-App" to "wol", "Origin" to "http://malo.com")).startsWith("HTTP/1.1 403"))
        val mismo = c.crudo("POST", "/api/v1/entrar", cuerpo, mapOf("X-Central-App" to "wol", "Origin" to "http://127.0.0.1:${c.puertoTailscale}"))
        assertTrue(mismo, mismo.startsWith("HTTP/1.1 403") && mismo.contains("origen_no_permitido"))
        assertTrue(c.crudo("POST", "/api/v1/unirse", "{}", mapOf("X-Central-App" to "wol", "Origin" to "null")).startsWith("HTTP/1.1 403"))
        // Un Host ajeno (DNS rebinding) tampoco.
        assertTrue(c.crudo("GET", "/api/v1/sesion", null, emptyMap(), host = "malo.com").startsWith("HTTP/1.1 403"))
        assertEquals(405, c.pedir("GET", "/api/v1/unirse").codigo)
    }

    @Test fun diezFallosBloqueanLaIpUnMinuto() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        repeat(10) { assertEquals(401, c.pedir("GET", "/api/v1/equipos", "clave-falsa-$it").codigo) }
        assertEquals(429, c.pedir("GET", "/api/v1/equipos", admin).codigo)
        assertEquals(429, c.deApp("/api/v1/entrar", JSONObject().put("usuario", "juan").put("contrasena", "una-clave-larga-1")).codigo)
        c.relojServidor.avanzar(61_000)
        assertEquals(200, c.pedir("GET", "/api/v1/equipos", admin).codigo)
    }

    @Test fun claveDeAvisosSoloLeeNovedades() {
        val c = nueva(CasaDePrueba())
        val (_, avisos, _) = c.primerAdmin()
        assertEquals(200, c.pedir("GET", "/api/v1/novedades", avisos).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/novedades/0", avisos, cabeceras = mapOf("X-Central-Lugar" to "afuera")).codigo)
        for ((m, ruta) in listOf("GET" to "/api/v1/equipos", "GET" to "/api/v1/equipos/pc", "POST" to "/api/v1/equipos/pc/encender",
                "GET" to "/api/v1/grupo", "GET" to "/api/v1/camaras", "POST" to "/api/v1/camaras/frente/onvif/ptz_service",
                "GET" to "/api/v1/grupo/invitaciones", "POST" to "/api/v1/grupo/invitaciones", "POST" to "/api/v1/grupo/yo/avisos",
                "GET" to "/api/v1/admin/central", "GET" to "/api/v1/admin/camaras", "GET" to "/api/v1/central")) {
            val r = c.pedir(m, ruta, avisos, if (m == "POST") "{}" else null)
            assertEquals("$m $ruta", 403, r.codigo)
            assertEquals("$m $ruta", "clave_de_avisos", r.error)
        }
        assertEquals(405, c.pedir("POST", "/api/v1/novedades", avisos, "{}").codigo)
        assertTrue(c.video("frente", avisos).startsWith("ERROR"))
        assertTrue(c.encendidos.isEmpty())
    }

    @Test fun unMiembroComunNoAdministra() {
        val c = nueva(CasaDePrueba())
        val (admin, _, adminId) = c.primerAdmin()
        val clave = c.unirse(c.invitar(admin, "Ana"), "ana").json.getString("clave")
        for ((m, ruta, cuerpo) in listOf(
            Triple("GET", "/api/v1/grupo/invitaciones", null), Triple("POST", "/api/v1/grupo/invitaciones", JSONObject().put("nombre", "x").toString()),
            Triple("PUT", "/api/v1/grupo/$adminId", JSONObject().put("admin", false).toString()), Triple("DELETE", "/api/v1/grupo/$adminId", null),
            Triple("POST", "/api/v1/grupo/$adminId/recuperacion", null), Triple("GET", "/api/v1/admin/central", null),
            Triple("GET", "/api/v1/admin/dispositivos", null), Triple("GET", "/api/v1/admin/camaras", null),
            Triple("POST", "/api/v1/admin/equipos", JSONObject().put("nombre", "x").put("mac", "02:00:00:00:00:01").toString()),
            Triple("GET", "/api/v1/admin/vinculo", null),
        )) {
            assertEquals("$m $ruta", 403, c.pedir(m, ruta, clave, cuerpo).codigo)
        }
        // Lo suyo sí.
        assertEquals(200, c.pedir("PUT", "/api/v1/grupo/yo", clave, JSONObject().put("nombre", "Anita").toString()).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/grupo/yo/dispositivos", clave).codigo)
    }

    @Test fun quitarElRolOSacarAAlguienCortaEnseguida() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val alta = c.unirse(c.invitar(admin, "Ana", admin = true), "ana", "otra-clave-larga-2").json
        val claveAna = alta.getString("clave")
        val avisosAna = alta.getString("claveAvisos")
        val idAna = alta.getJSONObject("persona").getString("id")
        // Ana entra al panel con su usuario.
        val token = c.pedir("POST", "/api/v1/sesion", cuerpo = JSONObject().put("usuario", "ana").put("contrasena", "otra-clave-larga-2").toString()).json.getString("token")
        assertEquals(200, c.pedir("GET", "/api/v1/admin/central", token).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/grupo/invitaciones", claveAna).codigo)
        // Le quitan el rol: el panel y la administración desde el celular se cortan en el próximo pedido.
        assertEquals(200, c.pedir("PUT", "/api/v1/grupo/$idAna", admin, JSONObject().put("admin", false).toString()).codigo)
        assertEquals(401, c.pedir("GET", "/api/v1/admin/central", token).codigo)
        assertEquals(403, c.pedir("GET", "/api/v1/grupo/invitaciones", claveAna).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/equipos", claveAna).codigo)
        // La sacan: ninguna de sus claves sirve, ni el video.
        assertEquals(200, c.pedir("DELETE", "/api/v1/grupo/$idAna", admin).codigo)
        c.relojServidor.avanzar(61_000)
        assertEquals(401, c.pedir("GET", "/api/v1/equipos", claveAna).codigo)
        assertEquals(401, c.pedir("GET", "/api/v1/novedades", avisosAna).codigo)
        assertEquals("ERROR clave", c.video("frente", claveAna))
        assertEquals("credenciales", c.deApp("/api/v1/entrar", JSONObject().put("usuario", "ana").put("contrasena", "otra-clave-larga-2")).error)
    }

    @Test fun nuncaQuedaLaCasaSinAdministrador() {
        val c = nueva(CasaDePrueba())
        val (admin, _, adminId) = c.primerAdmin()
        val ana = c.unirse(c.invitar(admin, "Ana"), "ana").json.getString("clave")
        assertEquals("ultimo_admin", c.pedir("PUT", "/api/v1/grupo/$adminId", admin, JSONObject().put("admin", false).toString()).error)
        assertEquals("ultimo_admin", c.pedir("DELETE", "/api/v1/grupo/yo", admin).error)
        assertEquals("ultimo_admin", c.pedir("DELETE", "/api/v1/grupo/$adminId", admin).error)
        // Un miembro común sí se puede ir solo.
        assertEquals(200, c.pedir("DELETE", "/api/v1/grupo/yo", ana).codigo)
        // Dos administradores que se quitan el rol a la vez: queda uno.
        val bea = c.unirse(c.invitar(admin, "Bea", admin = true), "bea").json
        val claveBea = bea.getString("clave"); val idBea = bea.getJSONObject("persona").getString("id")
        val pool = Executors.newFixedThreadPool(2)
        val a = pool.submit<Int> { c.pedir("PUT", "/api/v1/grupo/$idBea", admin, JSONObject().put("admin", false).toString()).codigo }
        val b = pool.submit<Int> { c.pedir("PUT", "/api/v1/grupo/$adminId", claveBea, JSONObject().put("admin", false).toString()).codigo }
        a.get(); b.get(); pool.shutdown()
        assertTrue(c.datos.grupo.personas().any { it.admin })
    }

    @Test fun nuncaSalenHashesNiClaves() {
        val c = nueva(CasaDePrueba())
        c.datos.cuenta.crear("panel", "clave-del-panel-1")
        val (admin, avisos, adminId) = c.primerAdmin()
        val alta = c.unirse(c.invitar(admin, "Ana"), "ana").json
        val ana = alta.getString("clave")
        val idAna = alta.getJSONObject("persona").getString("id")
        c.pedir("POST", "/api/v1/grupo/$idAna/recuperacion", admin)
        c.pedir("GET", "/api/v1/grupo", admin); c.pedir("GET", "/api/v1/grupo", ana)
        c.pedir("GET", "/api/v1/grupo/yo/dispositivos", ana); c.pedir("GET", "/api/v1/admin/dispositivos", admin)
        c.pedir("GET", "/api/v1/grupo/invitaciones", admin); c.pedir("GET", "/api/v1/novedades", admin)
        c.pedir("GET", "/api/v1/admin/usuario", admin); c.pedir("GET", "/api/v1/admin/camaras", admin)
        val prohibidos = listOf("pbkdf2$", sha(admin), sha(avisos), sha(ana), "\"hash\"", "\"hashAvisos\"", "clave-del-monitor")
        // Las respuestas de vincular/unirse traen sus propias claves (la única vez); fuera de esas, ninguna clave.
        val resto = c.vistas.filterNot { it.contains("\"claveAvisos\"") && it.contains("\"clave\"") }
        for (p in prohibidos) assertFalse("salió $p", resto.any { it.contains(p) })
        assertFalse(resto.filterNot { it.contains("\"codigo\"") }.any { it.contains(admin) || it.contains(ana) || it.contains(avisos) })
        assertNotEquals(adminId, idAna)
    }

    // ---------------------------------------------------------------- bloqueo por usuario

    @Test fun cincoFallosBloqueanAlUsuarioYElBloqueoSeDuplica() {
        val c = nueva(CasaDePrueba())
        val (_, _, id) = c.primerAdmin("juan", "una-clave-larga-1")
        fun entrar(contrasena: String) = c.deApp("/api/v1/entrar", JSONObject().put("usuario", "juan").put("contrasena", contrasena).put("dispositivo", "X"))
            .also { c.relojServidor.avanzar(61_000) }
        // Hasta cuándo está bloqueado no sale en la respuesta (delataría que el usuario existe): se lee de lo guardado.
        fun hasta() = c.datos.grupo.persona(id)!!.bloqueoHasta
        val duraciones = mutableListOf<Long>()
        repeat(9) { racha ->
            repeat(4) { assertEquals(401, entrar("mal-mal-mal-$it").codigo) }
            val quinto = entrar("mal-mal-mal-5")
            assertEquals(401, quinto.codigo)
            val bloqueado = entrar("una-clave-larga-1")      // aun con la buena
            assertEquals("racha $racha", 401, bloqueado.codigo)
            assertEquals("credenciales", bloqueado.error)
            assertFalse(bloqueado.json.has("hasta"))
            duraciones += hasta() - c.reloj.ahora
            c.reloj.ahora = hasta() + 1
        }
        assertEquals(listOf(15L, 30, 60, 120, 240, 480, 960, 1440, 1440), duraciones.map { it / 60_000 })
        assertEquals(201, entrar("una-clave-larga-1").codigo)
        // Después de entrar bien, vuelve a empezar de 15 minutos.
        repeat(5) { entrar("mal-mal-mal-$it") }
        assertEquals(15L, (hasta() - c.reloj.ahora) / 60_000)
        // El panel también queda bloqueado para ese usuario, con la misma respuesta que una contraseña mala.
        val token = c.pedir("POST", "/api/v1/sesion", cuerpo = JSONObject().put("usuario", "juan").put("contrasena", "una-clave-larga-1").toString())
        assertEquals(401, token.codigo)
        assertEquals("credenciales", token.error)
    }

    // ---------------------------------------------------------------- permisos

    @Test fun permisosFiltranEquiposMonitorCamarasPresenciaYNovedades() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val permisos = JSONObject().put("equipos", JSONArray().put("nb")).put("monitor", false).put("camaras", JSONArray().put("frente")).put("presencia", false)
        val alta = c.unirse(c.invitar(admin, "Ana", permisos = permisos), "ana").json
        val ana = alta.getString("clave"); val avisosAna = alta.getString("claveAvisos")
        val todos = c.unirse(c.invitar(admin, "Beto"), "beto").json.getString("clave")

        val eq = c.pedir("GET", "/api/v1/equipos", ana).json.getJSONArray("equipos")
        assertEquals(listOf("nb"), (0 until eq.length()).map { eq.getJSONObject(it).getString("id") })
        assertEquals(1, c.pedir("GET", "/api/v1/central", ana).json.getInt("equipos"))
        assertEquals("sin_permiso", c.pedir("GET", "/api/v1/equipos/pc", ana).error)
        assertEquals("sin_permiso", c.pedir("POST", "/api/v1/equipos/pc/encender", ana).error)
        assertEquals(202, c.pedir("POST", "/api/v1/equipos/nb/encender", ana).codigo)
        assertEquals(listOf("nb"), c.encendidos)
        // Monitor: Beto (todos menos monitor por defecto en la app, pero acá con todo) ve el estado; Ana no.
        c.datos.equipos = c.datos.equipos.map { if (it.id == "nb") it.copy(monitor = MonitorLink(listOf("192.168.0.20"), 47811, "clave-monitor-nb-123456")) else it }
        assertFalse(c.pedir("GET", "/api/v1/equipos/nb", ana).json.has("estado"))
        assertTrue(c.pedir("GET", "/api/v1/equipos/nb", todos).json.has("estado"))
        // Cámaras: lista, PTZ y video.
        val cams = c.pedir("GET", "/api/v1/camaras", ana).json.getJSONArray("camaras")
        assertEquals(listOf("frente"), (0 until cams.length()).map { cams.getJSONObject(it).getString("id") })
        assertEquals("sin_permiso", c.pedir("POST", "/api/v1/camaras/patio/onvif/ptz_service", ana, "<x/>").error)
        assertEquals(200, c.pedir("POST", "/api/v1/camaras/frente/onvif/ptz_service", ana, "<x/>").codigo)
        assertEquals("ERROR sin_permiso", c.video("patio", ana))
        assertEquals("OK ECO DESCRIBE rtsp://x", c.video("frente", ana))
        // Equipo y cámara nuevos: con «todos» se ven solos; con una lista, no.
        c.datos.equipos = c.datos.equipos + Equipo(id = "tv", nombre = "TV", mac = "00:11:22:33:44:55")
        c.guardaCamaras.camaras = c.guardaCamaras.camaras + CamaraCentral("garage", "Garage", "127.0.0.1")
        assertEquals(3, c.pedir("GET", "/api/v1/equipos", todos).json.getJSONArray("equipos").length())
        assertEquals(1, c.pedir("GET", "/api/v1/equipos", ana).json.getJSONArray("equipos").length())
        assertEquals(3, c.pedir("GET", "/api/v1/camaras", todos).json.getJSONArray("camaras").length())
        assertEquals(1, c.pedir("GET", "/api/v1/camaras", ana).json.getJSONArray("camaras").length())
        // Presencia: Ana ve la lista sin el lugar de los demás (el suyo sí).
        c.pedir("GET", "/api/v1/equipos", admin, cabeceras = mapOf("X-Central-Lugar" to "casa"))
        val g = c.pedir("GET", "/api/v1/grupo", ana).json
        val m = g.getJSONArray("miembros")
        assertTrue((0 until m.length()).map { m.getJSONObject(it) }.filter { it.getString("id") != g.getString("yo") }.all { it.isNull("lugar") && it.isNull("ultimo") })
        assertFalse(g.getJSONArray("miembros").getJSONObject(0).has("usuario"))   // usuario y permisos de otros: sólo admin
        // Novedades: las de una PC sólo a quien la ve; las de presencia sólo con presencia.
        val v = Vigilante(c.datos.novedades)
        v.equipos(listOf(EstadoEquipo("pc", "PC escritorio", false), EstadoEquipo("nb", "Notebook", false)))
        v.equipos(listOf(EstadoEquipo("pc", "PC escritorio", true), EstadoEquipo("nb", "Notebook", true)))
        c.pedir("GET", "/api/v1/equipos", todos, cabeceras = mapOf("X-Central-Lugar" to "casa"))
        c.reloj.avanzar(120_000)
        c.pedir("GET", "/api/v1/equipos", todos, cabeceras = mapOf("X-Central-Lugar" to "afuera"))
        val tipos = { clave: String -> c.pedir("GET", "/api/v1/novedades/0", clave).json.getJSONArray("novedades").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("titulo") } } }
        val deAna = tipos(avisosAna)
        assertTrue(deAna.toString(), deAna.contains("Notebook se encendió"))
        assertFalse(deAna.toString(), deAna.contains("PC escritorio se encendió"))
        assertFalse(deAna.toString(), deAna.any { it.contains("salió de casa") })
        assertTrue(tipos(admin).toString(), tipos(admin).any { it.contains("salió de casa") })
        // Un administrador ve todo aunque tenga permisos guardados más chicos.
        val idAna = alta.getJSONObject("persona").getString("id")
        assertEquals(200, c.pedir("PUT", "/api/v1/grupo/$idAna", admin, JSONObject().put("admin", true).toString()).codigo)
        assertEquals(3, c.pedir("GET", "/api/v1/equipos", ana).json.getJSONArray("equipos").length())
        assertEquals("OK ECO DESCRIBE rtsp://x", c.video("patio", ana))
    }

    // ---------------------------------------------------------------- panel web

    @Test fun laCuentaUnicaPasaAlAdministradorMasAntiguo() {
        val viejos = JSONArray().put(viejo("a1", "Juan", "clave-juan-0123456789abcdef", admin = true, creado = 10))
            .put(viejo("b2", "Mamá", "clave-mama-0123456789abcdef", admin = true, creado = 20))
        val c = nueva(CasaDePrueba(dispositivosViejos = viejos.toString()))
        c.datos.cuenta.crear("Panel.Casa", "clave-del-panel-1")
        fun sesion(u: String, p: String) = c.pedir("POST", "/api/v1/sesion", cuerpo = JSONObject().put("usuario", u).put("contrasena", p).toString(), porTailscale = false)
            .also { c.relojServidor.avanzar(61_000) }
        val s = sesion("Panel.Casa", "clave-del-panel-1")
        assertEquals(200, s.codigo)
        assertEquals("panel.casa", s.json.getString("usuario"))
        val juan = c.datos.grupo.persona("a1")!!
        assertEquals("panel.casa", juan.usuario)
        assertNull(c.datos.grupo.persona("b2")!!.usuario)
        assertFalse(c.datos.cuenta.hayUsuario)
        assertEquals(200, c.pedir("GET", "/api/v1/admin/central", s.json.getString("token")).codigo)
        // Juan, desde Umbral, ve que ya tiene usuario.
        assertTrue(c.pedir("GET", "/api/v1/grupo", "clave-juan-0123456789abcdef").json.getBoolean("tieneUsuario"))
        // Un miembro común no entra al panel.
        val codigo = c.invitar("clave-juan-0123456789abcdef", "Ana")
        c.unirse(codigo, "ana")
        assertEquals("solo_administracion", sesion("ana", "otra-clave-larga-2").error)
        // Recuperación con la clave del QR de administración (rol ADMIN).
        val rec = c.pedir("POST", "/api/v1/admin/usuario", c.claveAdmin, JSONObject().put("usuario", "panel.casa").put("contrasena", "nueva-clave-larga-9").toString())
        assertEquals(200, rec.codigo)
        assertEquals(401, c.pedir("GET", "/api/v1/admin/central", s.json.getString("token")).codigo)   // cerró sus sesiones
        assertEquals(200, sesion("panel.casa", "nueva-clave-larga-9").codigo)
        // Con la clave del QR de celulares (no de administración) no se restablece: desde la 1.7 ni siquiera se la
        // reconoce (401, como una clave desconocida; ver Credenciales).
        assertEquals(401, c.pedir("POST", "/api/v1/admin/usuario", c.claveQr, JSONObject().put("usuario", "panel.casa").put("contrasena", "otra-clave-larga-7").toString()).codigo)
    }

    @Test fun recuperarContrasenaConCodigoDeUnAdministrador() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        val alta = c.unirse(c.invitar(admin, "Ana"), "ana").json
        val idAna = alta.getJSONObject("persona").getString("id")
        val r = c.pedir("POST", "/api/v1/grupo/$idAna/recuperacion", admin)
        assertEquals(201, r.codigo)
        val codigo = r.json.getString("codigo")
        assertEquals("contrasena_debil", c.deApp("/api/v1/recuperar", JSONObject().put("codigo", codigo).put("contrasena", "corta")).error)
        assertEquals(200, c.deApp("/api/v1/recuperar", JSONObject().put("codigo", codigo).put("contrasena", "recuperada-larga-1")).codigo)
        assertEquals(410, c.deApp("/api/v1/recuperar", JSONObject().put("codigo", codigo).put("contrasena", "recuperada-larga-2")).codigo)
        c.relojServidor.avanzar(61_000)
        assertEquals(201, c.deApp("/api/v1/entrar", JSONObject().put("usuario", "ana").put("contrasena", "recuperada-larga-1").put("dispositivo", "Tablet")).codigo)
        // Los dispositivos anteriores de Ana siguen andando.
        assertEquals(200, c.pedir("GET", "/api/v1/equipos", alta.getString("clave")).codigo)
        assertEquals(2, c.pedir("GET", "/api/v1/grupo/yo/dispositivos", alta.getString("clave")).json.getJSONArray("dispositivos").length())
    }
}
