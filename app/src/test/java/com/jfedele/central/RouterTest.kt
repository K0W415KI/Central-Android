package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.URLDecoder

@RunWith(AndroidJUnit4::class)
class RouterTest {
    /**
     * Router Sagemcom de mentira: verifica cada `auth-key` como el real (SHA-512) y contesta logIn, getValue y logOut.
     * Rechaza cualquier otro método: si la Central intentara escribir, el test lo vería.
     */
    private class RouterFalso(val usuario: String = "admin", val contrasena: String = "clave-del-router") {
        var hosts = JSONArray()
        val metodos = mutableListOf<String>()
        var sesionesAbiertas = 0
        private val nonce = "98765"

        fun responder(cuerpo: String): String {
            val req = JSONObject(URLDecoder.decode(cuerpo.removePrefix("req="), "UTF-8")).getJSONObject("request")
            val accion = req.getJSONArray("actions").getJSONObject(0)
            val metodo = accion.getString("method")
            metodos += metodo
            val enSesion = req.getLong("session-id") != 0L
            val credencial = Xmo.sha512("$usuario:${if (enSesion) nonce else ""}:${Xmo.sha512(contrasena)}")
            val esperada = Xmo.sha512("$credencial:${req.getInt("id")}:${req.getInt("cnonce")}:JSON:/cgi/json-req")
            if (req.getString("auth-key") != esperada) return error("XMO_AUTHENTICATION_ERR")
            return when (metodo) {
                "logIn" -> { sesionesAbiertas++; ok(JSONObject().put("id", 4242).put("nonce", nonce)) }
                "getValue" -> ok(JSONObject().put("value", hosts))
                "logOut" -> { sesionesAbiertas--; ok(JSONObject()) }
                else -> error("XMO_ACCESS_RESTRICTION_ERR")
            }
        }

        private fun ok(parametros: JSONObject) = JSONObject().put("reply", JSONObject()
            .put("error", JSONObject().put("description", "XMO_REQUEST_NO_ERR"))
            .put("actions", JSONArray().put(JSONObject().put("callbacks", JSONArray().put(JSONObject().put("parameters", parametros)))))).toString()

        private fun error(d: String) = JSONObject().put("reply", JSONObject()
            .put("error", JSONObject().put("description", "XMO_REQUEST_ACTION_ERR"))
            .put("actions", JSONArray().put(JSONObject().put("error", JSONObject().put("description", d))))).toString()
    }

    private fun host(mac: String, ip: String, nombre: String, activo: Boolean) = JSONObject()
        .put("PhysAddress", mac).put("IPAddress", ip).put("HostName", nombre).put("Active", activo).put("InterfaceType", "WiFi")

    private val falso = RouterFalso()
    private val guarda = object : GuardaRouter { override var router: String? = null; override var conocidos: String? = null }
    private var ahora = 1_000_000L
    private val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null }) { ahora }
    private var huellaVista = "ab12"
    private val router = Router(guarda, novedades, { _, alVer -> { cuerpo -> alVer(huellaVista); falso.responder(cuerpo) } }, { ahora })

    @Test fun entraLeeYSaleSinEscribirNada() = runBlocking {
        falso.hosts = JSONArray().put(host("aa:bb:cc:00:11:22", "192.0.2.20", "notebook", true)).put(host("aa:bb:cc:00:11:33", "192.0.2.21", "", false))
        assertTrue(router.configurar(ConfigRouter("https://192.0.2.1", "admin", "clave-del-router")).isSuccess)
        assertEquals("ab12", router.config!!.huella)                                    // fijó el certificado que vio
        val l = router.equipos().getOrThrow()
        assertEquals(listOf("notebook", "AA:BB:CC:00:11:33"), l.map { it.nombre })      // activos primero; sin nombre, la MAC
        assertTrue(l[0].activo)
        assertEquals("192.0.2.20", l[0].ip)
        assertEquals(setOf("logIn", "getValue", "logOut"), falso.metodos.toSet())        // nada de setValue
        assertEquals(0, falso.sesionesAbiertas)                                          // siempre cierra la sesión
    }

    @Test fun contrasenaIncorrectaNoGuarda() = runBlocking {
        val r = router.configurar(ConfigRouter("https://192.0.2.1", "admin", "otra"))
        assertEquals(ErrorRouter.CREDENCIALES, (r.exceptionOrNull() as ErrorRouter).codigo)
        assertNull(guarda.router)
    }

    @Test fun usaLaCacheUnRato() = runBlocking {
        router.configurar(ConfigRouter("https://192.0.2.1", "admin", "clave-del-router"))
        falso.metodos.clear()
        router.equipos(); router.equipos()
        assertEquals(1, falso.metodos.count { it == "getValue" })
        ahora += 31_000
        router.equipos()
        assertEquals(2, falso.metodos.count { it == "getValue" })
    }

    @Test fun avisaLosEquiposNuevosDesdeLaSegundaVez() {
        val a = EquipoRed("AA", "192.0.2.20", "notebook", true, "WiFi", "")
        val b = EquipoRed("BB", "192.0.2.30", "celu-visita", true, "WiFi", "")
        router.revisarNuevos(listOf(a))                       // la primera vez sólo aprende
        assertTrue(novedades.lista().isEmpty())
        router.revisarNuevos(listOf(a, b))
        val n = novedades.lista().single()
        assertEquals("equipo_nuevo", n.tipo)
        assertTrue(n.soloAdmin)
        assertTrue(n.texto.startsWith("celu-visita (192.0.2.30)"))
        router.revisarNuevos(listOf(a, b))                    // ya conocido
        assertEquals(1, novedades.lista().size)
    }

    @Test fun direccionesDelRouter() {
        assertEquals("https://192.168.0.1", ConfigRouter.normalizarUrl("192.168.0.1"))
        assertEquals("http://10.0.0.1:8080", ConfigRouter.normalizarUrl("http://10.0.0.1:8080/"))
        assertNull(ConfigRouter.normalizarUrl("https://example.com"))                   // sólo la red de casa
        assertNull(ConfigRouter.normalizarUrl("ftp://192.168.0.1"))
    }

    @Test fun laApiConservaLaContrasenaYNuncaLaDevuelve() = runBlocking {
        val api = ApiRouter(router)
        fun pedir(metodo: String, ruta: String, cuerpo: String = "") =
            runBlocking { api.atender(Peticion(metodo, "/api/v1/admin/$ruta", InetAddress.getLoopbackAddress(), Rol.PANEL, cuerpo), listOf(ruta))!! }
        assertFalse(pedir("GET", "router").cuerpo.getBoolean("configurado"))
        assertEquals(409, pedir("GET", "red").codigo)
        assertEquals(400, pedir("PUT", "router", """{"url":"192.168.0.1","usuario":"admin"}""").codigo)   // falta la contraseña
        val r = pedir("PUT", "router", """{"url":"192.168.0.1","usuario":"admin","contrasena":"clave-del-router"}""")
        assertEquals(200, r.codigo)
        assertFalse(r.cuerpo.toString().contains("clave-del-router"))
        assertTrue(r.cuerpo.getBoolean("tieneContrasena"))
        // Volver a guardar sin contraseña conserva la que estaba.
        assertEquals(200, pedir("PUT", "router", """{"url":"192.168.0.1","usuario":"admin"}""").codigo)
        assertEquals(400, pedir("PUT", "router", """{"url":"192.168.0.1","usuario":"admin","contrasena":"mal"}""").codigo)
        assertEquals("clave-del-router", router.config!!.contrasena)
        assertEquals(200, pedir("GET", "red").codigo)
        pedir("DELETE", "router")
        assertNull(router.config)
    }
}
