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
    private val accesos = mutableListOf<InetAddress>()
    private lateinit var s: Servidor

    @Before fun iniciar() {
        s = Servidor(0, { clave }, { p ->
            if (p.ruta == "/hola") Respuesta(200, JSONObject().put("metodo", p.metodo)) else Respuesta.error(404, "no_existe")
        }, alAcceder = { accesos += it })
        s.iniciar()
    }

    @After fun detener() = s.detener()

    private fun pedir(ruta: String, key: String? = clave, metodo: String = "GET"): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${s.puertoReal}$ruta").openConnection() as HttpURLConnection
        c.requestMethod = metodo
        key?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
        c.disconnect()
        return code to body
    }

    @Test fun conClaveResponde() {
        val (code, body) = pedir("/hola")
        assertEquals(200, code)
        assertEquals("GET", JSONObject(body).getString("metodo"))
        assertEquals(1, accesos.size)
    }

    @Test fun sinClaveOClaveErronea401() {
        assertEquals(401, pedir("/hola", key = null).first)
        assertEquals(401, pedir("/hola", key = "otra").first)
        assertTrue(accesos.isEmpty())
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
}
