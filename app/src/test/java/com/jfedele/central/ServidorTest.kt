package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

@RunWith(AndroidJUnit4::class)
class ServidorTest {
    private val clave = "clave-de-prueba-0123456789abcdef"
    private val admin = "clave-admin-0123456789abcdefghij"
    private val accesos = mutableListOf<Peticion>()
    private lateinit var s: Servidor

    @Before fun iniciar() {
        s = Servidor(
            0, Servidor.porClaves { mapOf(Rol.ADMIN to admin, Rol.CELULAR to clave) },
            { p ->
                if (p.ruta == "/hola") Respuesta(200, JSONObject().put("metodo", p.metodo).put("rol", p.rol.name).put("cuerpo", p.cuerpo))
                else Respuesta.error(404, "no_existe")
            },
            alAcceder = { accesos += it },
            publico = { p ->
                when {
                    p.metodo == "GET" && p.ruta == "/" -> Respuesta(200, "<h1>panel</h1>".toByteArray(), "text/html")
                    p.ruta == "/entrar" -> if (p.cuerpo == "bien") Respuesta(200, JSONObject()) else Respuesta.error(401, "credenciales")
                    else -> null
                }
            },
        )
        s.iniciar()
    }

    @After fun detener() = s.detener()

    private fun pedir(ruta: String, key: String? = clave, metodo: String = "GET", cuerpo: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${s.puertoReal}$ruta").openConnection() as HttpURLConnection
        c.requestMethod = metodo
        key?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (cuerpo != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(cuerpo.toByteArray()) }
        }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
        c.disconnect()
        return code to body
    }

    @Test fun conClaveResponde() {
        val (code, body) = pedir("/hola")
        assertEquals(200, code)
        assertEquals("GET", JSONObject(body).getString("metodo"))
        assertEquals("CELULAR", JSONObject(body).getString("rol"))
        assertEquals(1, accesos.size)
    }

    @Test fun distingueLaClaveDeAdministracion() {
        assertEquals("ADMIN", JSONObject(pedir("/hola", key = admin).second).getString("rol"))
    }

    @Test fun leeElCuerpo() {
        val (code, body) = pedir("/hola", metodo = "POST", cuerpo = """{"nombre":"Señal ñ"}""")
        assertEquals(200, code)
        assertEquals("""{"nombre":"Señal ñ"}""", JSONObject(body).getString("cuerpo"))
    }

    @Test fun paginaDelPanelSinClave() {
        val (code, body) = pedir("/", key = null)
        assertEquals(200, code)
        assertEquals("<h1>panel</h1>", body)
        assertTrue(accesos.isEmpty())
    }

    @Test fun sinClaveOClaveErronea401() {
        assertEquals(401, pedir("/hola", key = null).first)
        assertEquals(401, pedir("/hola", key = "otra").first)
        assertTrue(accesos.isEmpty())
    }

    @Test fun loginFallidoCuentaParaElBloqueo() {
        repeat(10) { assertEquals(401, pedir("/entrar", key = null, metodo = "POST", cuerpo = "mal").first) }
        assertEquals(429, pedir("/entrar", key = null, metodo = "POST", cuerpo = "bien").first)
        assertEquals(200, pedir("/", key = null).first)   // las páginas siguen cargando
    }

    @Test fun rutaDesconocida404() = assertEquals(404, pedir("/nada").first)

    @Test fun bloqueaTrasDiezFallos() {
        repeat(10) { assertEquals(401, pedir("/hola", key = "mala$it").first) }
        assertEquals(429, pedir("/hola", key = "mala").first)
        assertEquals(429, pedir("/hola").first)   // también con la buena mientras dura el bloqueo
    }

    @Test fun soloRedDeCasaYTailscale() {
        fun ip(s: String) = InetAddress.getByName(s)
        listOf("127.0.0.1", "192.168.0.4", "10.0.0.8", "172.20.1.1", "100.101.7.3", "100.64.0.1", "fe80::1", "fd7a:115c:a1e0::1")
            .forEach { assertTrue(it, Red.permitida(ip(it))) }
        listOf("8.8.8.8", "181.46.164.65", "100.63.255.255", "100.128.0.1", "2800:810::1")
            .forEach { assertFalse(it, Red.permitida(ip(it))) }
    }

    @Test fun hostYOrigenPropiosSolamente() {
        fun ok(h: String) = Red.hostPermitido(h) { listOf("192.168.0.81", "100.82.129.79", "fd7a:115c:a1e0::1") }
        listOf("192.168.0.81:47812", "100.82.129.79:47812", "127.0.0.1:47812", "central:47812", "sm-a055m.tail1234.ts.net:47812", "[fd7a:115c:a1e0::1]:47812")
            .forEach { assertTrue(it, ok(it)) }
        listOf("malo.com", "malo.com:47812", "192.168.0.99:47812", "", "central.malo.com")
            .forEach { assertFalse(it, ok(it)) }
    }

    /** Pedido crudo por socket: HttpURLConnection descarta en silencio los headers Origin y Host propios. */
    private fun crudo(host: String, origen: String?): String = java.net.Socket("127.0.0.1", s.puertoReal!!).use { so ->
        val pedido = buildString {
            append("GET /hola HTTP/1.1\r\nHost: $host\r\nAuthorization: Bearer $clave\r\n")
            origen?.let { append("Origin: $it\r\n") }
            append("Connection: close\r\n\r\n")
        }
        so.getOutputStream().write(pedido.toByteArray())
        so.getInputStream().bufferedReader().readLine()
    }

    @Test fun rechazaPedidosDeOtraPaginaODeOtroDominio() {
        val propio = "127.0.0.1:${s.puertoReal}"
        assertTrue(crudo(propio, null).contains(" 200 "))
        assertTrue(crudo(propio, "http://$propio").contains(" 200 "))          // el propio panel
        assertTrue(crudo(propio, "https://malo.com").contains(" 403 "))        // otra página
        assertTrue(crudo("malo.com:${s.puertoReal}", null).contains(" 403 "))  // DNS rebinding
    }
}