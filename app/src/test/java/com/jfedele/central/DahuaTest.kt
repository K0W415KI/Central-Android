package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DahuaTest {
    @Test
    fun `digest segun el ejemplo de la RFC 2617`() {
        val r = Rtsp.respuestaDigest(
            "Mufasa", "testrealm@host.com", "Circle Of Life", "GET", "/dir/index.html",
            "dcd98b7102dd2f0e8b11d0f600bfb0c093", qop = "auth", nc = "00000001", cnonce = "0a4f113b",
        )
        assertEquals("6629fae49393a05397450978507c4ef1", r)
        val p = Rtsp.parametros("""Digest realm="Login to 0123abcd", nonce="n1", stale=FALSE""")
        assertEquals("Login to 0123abcd", p["realm"])
        assertEquals("n1", p["nonce"])
        assertEquals("FALSE", p["stale"])
    }

    @Test
    fun `tipo, rutas y usuario por defecto`() {
        val vieja = CamaraCentral.leer(JSONObject("""{"id":"a","nombre":"A","host":"10.0.0.5"}""")).getOrThrow()
        assertEquals(CamaraCentral.THINGINO, vieja.tipo)
        assertEquals("/ch0", vieja.rutaRtsp(true))
        assertEquals("/ch1", vieja.rutaRtsp(false))
        val d = CamaraCentral.leer(JSONObject("""{"id":"b","nombre":"B","host":"10.0.0.6","tipo":"Dahua"}""")).getOrThrow()
        assertEquals(CamaraCentral.DAHUA, d.tipo)
        assertEquals("admin", d.usuario)
        assertEquals("/cam/realmonitor?channel=1&subtype=0", d.rutaRtsp(true))
        assertEquals("/cam/realmonitor?channel=1&subtype=1", d.rutaRtsp(false))
        // Un cambio sin tipo conserva el que tenía; un tipo desconocido no pasa.
        val cambio = CamaraCentral.leer(JSONObject("""{"id":"b","nombre":"B2","host":"10.0.0.6"}"""), d).getOrThrow()
        assertEquals(CamaraCentral.DAHUA, cambio.tipo)
        assertTrue(CamaraCentral.leer(JSONObject("""{"id":"c","nombre":"C","host":"10.0.0.7","tipo":"hikvision"}""")).isFailure)
        // Guardado y vuelto a leer (las guardadas antes de esto no tienen tipo: thingino).
        assertEquals(listOf(vieja, d), CamaraCentral.listaDesdeJson(CamaraCentral.listaAJson(listOf(vieja, d))))
        assertEquals("dahua", d.json().getString("tipo"))
        assertEquals("dahua", d.jsonAdmin().getString("tipo"))
    }

    @Test
    fun `deduce el tipo por los scopes y por el realm`() {
        assertEquals(CamaraCentral.DAHUA, WsDiscovery.tipoPorFabricante("Dahua IPC-HDW"))
        assertEquals(CamaraCentral.DAHUA, WsDiscovery.tipoPorFabricante("IMOU Ranger"))
        assertEquals(CamaraCentral.THINGINO, WsDiscovery.tipoPorFabricante("Thingino"))
        assertNull(WsDiscovery.tipoPorFabricante("Otra"))
        val dahua = Rtsp.Respuesta(401, mapOf("www-authenticate" to listOf("""Digest realm="Login to 0123abcd", nonce="x"""")))
        assertEquals(CamaraCentral.DAHUA, Rtsp.tipoPorRealm(dahua))
        assertNull(Rtsp.tipoPorRealm(Rtsp.Respuesta(401, mapOf("www-authenticate" to listOf("""Digest realm="Streaming", nonce="x"""")))))
    }

    /** Cámara RTSP de mentira: 401 con Digest y, con la respuesta correcta, 200. */
    private fun camaraFalsa(contrasena: String): Int {
        val ss = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            ss.use { srv ->
                srv.accept().use { s ->
                    val entrada = s.getInputStream().bufferedReader()
                    val salida = s.getOutputStream()
                    repeat(2) {
                        val lineas = generateSequence { entrada.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        if (lineas.isEmpty()) return@use
                        val uri = lineas[0].split(' ')[1]
                        val cseq = lineas.first { it.startsWith("CSeq") }.substringAfter(':').trim()
                        val auth = lineas.firstOrNull { it.startsWith("Authorization") }
                        val esperada = Rtsp.respuestaDigest("admin", "Login to 0123abcd", contrasena, "DESCRIBE", uri, "abc")
                        val ok = auth != null && auth.contains("""response="$esperada"""") && auth.contains("""uri="$uri"""")
                        val cuerpo = "no"
                        val r = if (ok) "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nContent-Length: 0\r\n\r\n"
                        else "RTSP/1.0 401 Unauthorized\r\nCSeq: $cseq\r\n" +
                            "WWW-Authenticate: Digest realm=\"Login to 0123abcd\", nonce=\"abc\", stale=\"FALSE\"\r\n" +
                            "WWW-Authenticate: Basic realm=\"Login to 0123abcd\"\r\nContent-Length: ${cuerpo.length}\r\n\r\n$cuerpo"
                        salida.write(r.toByteArray()); salida.flush()
                    }
                }
            }
        }
        return ss.localPort
    }

    private fun verificar(contrasenaReal: String, probada: String): Verificacion = runBlocking {
        val puerto = camaraFalsa(contrasenaReal)
        val c = CamaraCentral("b", "B", "127.0.0.1", puerto, 80, "admin", probada, CamaraCentral.DAHUA)
        ApiCamaras.verificarPorRtsp(c) { Rtsp.describir("127.0.0.1", puerto, it.rutaRtsp(false), it.usuario, it.contrasena) }
    }

    @Test
    fun `verifica por RTSP con Digest, query incluida`() {
        assertEquals(Verificacion.VALIDA, verificar("buena", "buena"))
        assertEquals(Verificacion.CREDENCIALES, verificar("buena", "mala"))
        // Sin credenciales: sólo el 401 con el realm (así se deduce el tipo en la búsqueda).
        val puerto = camaraFalsa("x")
        val r = runBlocking { Rtsp.describir("127.0.0.1", puerto, "/") }
        assertEquals(401, r.codigo)
        assertEquals(CamaraCentral.DAHUA, Rtsp.tipoPorRealm(r))
        assertEquals(Verificacion.SIN_RESPUESTA, runBlocking {
            ApiCamaras.verificarPorRtsp(CamaraCentral("b", "B", "127.0.0.1", 1, 80, "admin", "x", CamaraCentral.DAHUA)) {
                error("sin conexión")
            }
        })
    }

    @Test
    fun `encontradas guardan el tipo`() {
        val e = CamaraEncontrada("x", "10.0.0.9", 80, "", "", 1, 2, tipo = CamaraCentral.DAHUA)
        assertEquals(listOf(e), CamaraEncontrada.listaDesdeJson(CamaraEncontrada.listaAJson(listOf(e))))
        assertEquals("dahua", e.json().getString("tipo"))
        assertTrue(CamaraEncontrada("y", "10.0.0.8", 80, "", "", 1, 2).json().isNull("tipo"))
    }
}
