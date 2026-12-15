package com.jfedele.central

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lo mínimo de RTSP que necesita la Central: un DESCRIBE para saber qué cámara es (sin credenciales, por el realm del
 * 401) y para probar usuario y contraseña cuando la cámara no tiene ONVIF (con Digest, o Basic si es lo que pide).
 * Una sola prueba por alta: las Dahua bloquean al usuario tras varios intentos fallidos.
 */
object Rtsp {
    /** Respuesta de un pedido RTSP: código y cabeceras (nombres en minúscula; las repetidas, juntas). */
    class Respuesta(val codigo: Int, val cabeceras: Map<String, List<String>>)

    /** Las Dahua/Imou piden `Digest realm="Login to <serie>"`. */
    fun tipoPorRealm(r: Respuesta): String? {
        val auth = r.cabeceras["www-authenticate"].orEmpty()
        return CamaraCentral.DAHUA.takeIf { auth.any { Regex("""realm="Login to""", RegexOption.IGNORE_CASE).containsMatchIn(it) } }
    }

    /** Parámetros de un `WWW-Authenticate: Digest a="b", c=d`. */
    fun parametros(cabecera: String): Map<String, String> =
        Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^\s,]+))""").findAll(cabecera.substringAfter(' ', ""))
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }

    private fun md5(t: String) = MessageDigest.getInstance("MD5").digest(t.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    /** RFC 2617: sin qop, MD5(HA1:nonce:HA2); con qop=auth, MD5(HA1:nonce:nc:cnonce:auth:HA2). */
    fun respuestaDigest(
        usuario: String, realm: String, contrasena: String, metodo: String, uri: String, nonce: String,
        qop: String? = null, nc: String = "00000001", cnonce: String = "",
    ): String {
        val ha1 = md5("$usuario:$realm:$contrasena")
        val ha2 = md5("$metodo:$uri")
        return if (qop == null) md5("$ha1:$nonce:$ha2") else md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
    }

    /** Cabecera `Authorization` para lo que pidió el 401 (Digest si lo ofrece; si no, Basic). Null si no pidió nada. */
    fun autorizacion(r: Respuesta, usuario: String, contrasena: String, metodo: String, uri: String): String? {
        val ofrecidas = r.cabeceras["www-authenticate"].orEmpty()
        ofrecidas.firstOrNull { it.trim().startsWith("Digest", ignoreCase = true) }?.let { d ->
            val p = parametros(d.trim())
            val realm = p["realm"] ?: return null
            val nonce = p["nonce"] ?: return null
            val qop = p["qop"]?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }
            val cnonce = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val resp = respuestaDigest(usuario, realm, contrasena, metodo, uri, nonce, qop, cnonce = cnonce)
            return buildString {
                append("""Digest username="$usuario", realm="$realm", nonce="$nonce", uri="$uri", response="$resp"""")
                p["opaque"]?.let { append(""", opaque="$it"""") }
                if (qop != null) append(""", qop=$qop, nc=00000001, cnonce="$cnonce"""")
            }
        }
        if (ofrecidas.any { it.trim().startsWith("Basic", ignoreCase = true) }) {
            return "Basic " + Base64.getEncoder().encodeToString("$usuario:$contrasena".toByteArray(Charsets.UTF_8))
        }
        return null
    }

    /**
     * DESCRIBE a `rtsp://host:puerto<ruta>`. Con usuario, si la cámara contesta 401 repite una vez con la autorización
     * que pide (en la misma conexión). Devuelve la última respuesta.
     */
    suspend fun describir(
        host: String, puerto: Int, ruta: String, usuario: String? = null, contrasena: String = "", timeoutMs: Int = 3000,
    ): Respuesta = withContext(Dispatchers.IO) {
        val uri = "rtsp://$host:$puerto$ruta"
        Socket().use { s ->
            s.connect(InetSocketAddress(host, puerto), timeoutMs)
            s.soTimeout = timeoutMs
            val entrada = s.getInputStream().buffered()
            fun pedir(cseq: Int, auth: String?): Respuesta {
                val pedido = "DESCRIBE $uri RTSP/1.0\r\nCSeq: $cseq\r\nAccept: application/sdp\r\nUser-Agent: Central\r\n" +
                    (auth?.let { "Authorization: $it\r\n" } ?: "") + "\r\n"
                s.getOutputStream().apply { write(pedido.toByteArray(Charsets.UTF_8)); flush() }
                return leer(entrada)
            }
            val primera = pedir(1, null)
            if (primera.codigo != 401 || usuario == null) return@use primera
            val auth = autorizacion(primera, usuario, contrasena, "DESCRIBE", uri) ?: return@use primera
            pedir(2, auth)
        }
    }

    /** Lee la línea de estado, las cabeceras y descarta el cuerpo (Content-Length). */
    fun leer(entrada: InputStream): Respuesta {
        fun linea(): String {
            val b = StringBuilder()
            while (true) {
                val c = entrada.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) b.append(c.toChar())
                if (b.length > 8192) error("línea RTSP demasiado larga")
            }
            return b.toString()
        }
        val estado = linea()
        val codigo = Regex("""^RTSP/\d\.\d\s+(\d{3})""").find(estado)?.groupValues?.get(1)?.toInt()
            ?: error("no es una respuesta RTSP")
        val cab = mutableMapOf<String, MutableList<String>>()
        repeat(100) {
            val l = linea()
            if (l.isEmpty()) {
                val largo = cab["content-length"]?.firstOrNull()?.trim()?.toIntOrNull() ?: 0
                repeat(largo.coerceAtMost(65_536)) { if (entrada.read() < 0) return Respuesta(codigo, cab) }
                return Respuesta(codigo, cab)
            }
            val i = l.indexOf(':')
            if (i > 0) cab.getOrPut(l.substring(0, i).trim().lowercase()) { mutableListOf() } += l.substring(i + 1).trim()
        }
        return Respuesta(codigo, cab)
    }
}
