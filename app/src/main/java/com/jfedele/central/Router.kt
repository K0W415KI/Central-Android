package com.jfedele.central

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Router de casa, **sólo lectura**: la Central entra con el usuario del router y lee qué equipos están conectados.
 * Sólo existen `logIn`, `getValue` y `logOut`: no hay forma de cambiar nada del router desde acá.
 *
 * Protocolo XMO de los Sagemcom F@st (`/cgi/json-req`, el de Telecentro), con hash SHA-512:
 *  - clave = sha512(contraseña); credencial = sha512(usuario:nonceDelServidor:clave);
 *  - cada pedido lleva `auth-key` = sha512(credencial:idPedido:cnonce:JSON:/cgi/json-req).
 */

/** Un equipo que el router conoce (DHCP o Wi-Fi). */
data class EquipoRed(
    val mac: String,
    val ip: String,
    val nombre: String,
    val activo: Boolean,
    /** "WiFi", "Ethernet"… como lo diga el router. */
    val interfaz: String,
    val tipo: String,
) {
    fun json(): JSONObject = JSONObject().put("mac", mac).put("ip", ip).put("nombre", nombre).put("activo", activo)
        .put("interfaz", interfaz).put("tipo", tipo)
}

class ErrorRouter(val codigo: String, mensaje: String) : Exception(mensaje) {
    companion object {
        const val CREDENCIALES = "credenciales"
        const val SIN_RESPUESTA = "sin_respuesta"
        const val CERTIFICADO = "certificado"
        const val OCUPADO = "ocupado"
        const val RESPUESTA = "respuesta"
    }
}

/**
 * Cliente XMO de una sola conversación (entrar, leer, salir). [enviar] recibe el cuerpo del formulario y devuelve
 * la respuesta: así se prueba sin red.
 */
class Xmo(
    private val usuario: String,
    contrasena: String,
    private val enviar: suspend (String) -> String,
    private val azar: () -> Int = { SecureRandom().nextInt(500_000) },
) {
    private val claveHash = sha512(contrasena)
    private var sesion = 0L
    private var nonceServidor = ""
    private var idPedido = -1

    suspend fun entrar() {
        val parametros = JSONObject()
            .put("user", usuario)
            .put("persistent", true)
            .put("session-options", JSONObject()
                .put("nss", JSONArray().put(JSONObject().put("name", "gtw").put("uri", "http://sagemcom.com/gateway-data")))
                .put("language", "ident")
                .put("context-flags", JSONObject().put("get-content-name", true).put("local-time", true))
                .put("capability-depth", 2)
                .put("capability-flags", JSONObject().put("name", true).put("default-value", false).put("restriction", true).put("description", false))
                .put("time-format", "ISO_8601")
                .put("write-only-string", "_XMO_WRITE_ONLY_")
                .put("undefined-write-only-string", "_XMO_UNDEFINED_WRITE_ONLY_"))
        val p = parametrosDe(pedir(JSONObject().put("id", 0).put("method", "logIn").put("parameters", parametros), prioridad = true))
        val id = p?.opt("id")
        val nonce = p?.opt("nonce")
        if (id == null || nonce == null || id == JSONObject.NULL) throw ErrorRouter(ErrorRouter.CREDENCIALES, "el router no aceptó el usuario")
        sesion = id.toString().toLongOrNull() ?: throw ErrorRouter(ErrorRouter.RESPUESTA, "sesión inválida")
        nonceServidor = nonce.toString()
    }

    /** El valor de un nodo del modelo de datos (por ejemplo `Device/Hosts/Hosts`). */
    suspend fun leer(xpath: String, opciones: JSONObject = JSONObject()): Any? =
        parametrosDe(pedir(JSONObject().put("id", 0).put("method", "getValue").put("xpath", xpath).put("options", opciones)))?.opt("value")

    /** Cierra la sesión (el router admite pocas a la vez). No falla nunca. */
    suspend fun salir() {
        runCatching { pedir(JSONObject().put("id", 0).put("method", "logOut")) }
        sesion = 0; nonceServidor = ""; idPedido = -1
    }

    /** El cuerpo `req=…` de un pedido; público para las pruebas. */
    fun cuerpo(accion: JSONObject, prioridad: Boolean = false, cnonce: Int = azar()): String {
        idPedido++
        val credencial = sha512("$usuario:$nonceServidor:$claveHash")
        val clave = sha512("$credencial:$idPedido:$cnonce:JSON:/cgi/json-req")
        val pedido = JSONObject().put("request", JSONObject()
            .put("id", idPedido)
            .put("session-id", sesion)
            .put("priority", prioridad)
            .put("actions", JSONArray().put(accion))
            .put("cnonce", cnonce)
            .put("auth-key", clave))
        return "req=" + URLEncoder.encode(pedido.toString(), "UTF-8")
    }

    private suspend fun pedir(accion: JSONObject, prioridad: Boolean = false): JSONObject {
        val texto = enviar(cuerpo(accion, prioridad))
        val r = runCatching { JSONObject(texto) }.getOrNull()?.optJSONObject("reply")
            ?: throw ErrorRouter(ErrorRouter.RESPUESTA, "el router respondió algo que no es XMO")
        val error = r.optJSONObject("error")?.optString("description").orEmpty()
        if (error == "XMO_REQUEST_NO_ERR" || error == "Ok") return r
        val deAccion = r.optJSONArray("actions")?.optJSONObject(0)?.optJSONObject("error")?.optString("description").orEmpty()
        throw when (deAccion.ifEmpty { error }) {
            "XMO_AUTHENTICATION_ERR", "XMO_INVALID_SESSION_ERR" -> ErrorRouter(ErrorRouter.CREDENCIALES, "usuario o contraseña del router incorrectos")
            "XMO_LOGIN_RETRY_ERR" -> ErrorRouter(ErrorRouter.CREDENCIALES, "el router bloqueó los intentos un rato: esperá unos minutos")
            "XMO_MAX_SESSION_COUNT_ERR" -> ErrorRouter(ErrorRouter.OCUPADO, "el router tiene demasiadas sesiones abiertas: probá en unos minutos")
            else -> ErrorRouter(ErrorRouter.RESPUESTA, "el router respondió ${deAccion.ifEmpty { error }}")
        }
    }

    private fun parametrosDe(r: JSONObject): JSONObject? =
        r.optJSONArray("actions")?.optJSONObject(0)?.optJSONArray("callbacks")?.optJSONObject(0)?.optJSONObject("parameters")

    companion object {
        fun sha512(s: String): String =
            MessageDigest.getInstance("SHA-512").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        /**
         * Los equipos de `Device/Hosts/Hosts`. Las claves vienen en CamelCase de TR-181 (`PhysAddress`, `IPAddress`…);
         * se comparan sin mayúsculas ni separadores por si otro firmware las escribe distinto.
         */
        fun equipos(valor: Any?): List<EquipoRed> {
            val a = valor as? JSONArray ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val campos = o.keys().asSequence().associateBy { it.lowercase().filter(Char::isLetterOrDigit) }
                fun texto(vararg nombres: String) = nombres.firstNotNullOfOrNull { n ->
                    campos[n]?.let { o.opt(it) }?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }.orEmpty()
                val mac = texto("physaddress").uppercase()
                if (mac.isEmpty()) return@mapNotNull null
                EquipoRed(
                    mac = mac,
                    ip = texto("ipaddress"),
                    nombre = texto("userfriendlyname", "userhostname", "hostname", "alias").ifEmpty { mac },
                    activo = texto("active").equals("true", ignoreCase = true),
                    interfaz = texto("interfacetype"),
                    tipo = texto("detecteddevicetype", "userdevicetype"),
                )
            }.sortedWith(compareByDescending<EquipoRed> { it.activo }.thenBy { it.nombre.lowercase() })
        }
    }
}

/** Configuración del router guardada en la Central (almacenamiento protegido por dispositivo). */
data class ConfigRouter(val url: String, val usuario: String, val contrasena: String, val huella: String? = null) {
    fun json(): JSONObject = JSONObject().put("url", url).put("usuario", usuario).put("contrasena", contrasena)
        .put("huella", huella ?: JSONObject.NULL)

    /** Lo que ve la administración: la contraseña nunca sale. */
    fun publico(): JSONObject = JSONObject().put("configurado", true).put("url", url).put("usuario", usuario)
        .put("tieneContrasena", contrasena.isNotEmpty())

    companion object {
        fun desde(texto: String?): ConfigRouter? = runCatching {
            val o = JSONObject(texto ?: return null)
            ConfigRouter(o.getString("url"), o.getString("usuario"), o.optString("contrasena"),
                if (o.isNull("huella")) null else o.optString("huella").ifBlank { null })
        }.getOrNull()

        /** `192.168.0.1` → `https://192.168.0.1`. Sólo direcciones de la red de casa. */
        fun normalizarUrl(entrada: String): String? {
            val t = entrada.trim().trimEnd('/')
            val u = runCatching { URI(if ("://" in t) t else "https://$t") }.getOrNull() ?: return null
            if (u.scheme != "http" && u.scheme != "https") return null
            val host = u.host ?: return null
            if (!CamaraCentral.ipDeCasa(host)) return null
            return "${u.scheme}://$host" + if (u.port > 0) ":${u.port}" else ""
        }
    }
}

interface GuardaRouter {
    var router: String?
    /** MACs ya vistas, para avisar cuando aparece un equipo nuevo. */
    var conocidos: String?
}

/**
 * Lo que la Central sabe hacer con el router: probar y guardar la configuración, y leer los equipos (con 30 s de
 * caché, para no abrir una sesión en el router por cada pedido). [transporte] arma el envío para una configuración;
 * llama a `alVerCertificado` con la huella del certificado HTTPS.
 */
class Router(
    private val guarda: GuardaRouter,
    private val novedades: Novedades? = null,
    private val transporte: (ConfigRouter, (String) -> Unit) -> suspend (String) -> String = ::transporteHttp,
    private val reloj: () -> Long = System::currentTimeMillis,
) {
    private val candado = Mutex()
    private var cache: Pair<Long, List<EquipoRed>>? = null

    val config: ConfigRouter? get() = ConfigRouter.desde(guarda.router)

    /** Prueba entrar con [nueva] y, si anda, la guarda (con la huella del certificado que vio). */
    suspend fun configurar(nueva: ConfigRouter): Result<Unit> = candado.withLock {
        var huella: String? = null
        val r = runCatching { conversar(nueva.copy(huella = null)) { huella = it }.let { } }
        r.onSuccess {
            guarda.router = nueva.copy(huella = huella).json().toString()
            cache = null
        }
        r
    }

    fun olvidar() { guarda.router = null; guarda.conocidos = null; cache = null }

    /** Los equipos que conoce el router (activos primero). */
    suspend fun equipos(maxEdadMs: Long = 30_000): Result<List<EquipoRed>> = candado.withLock {
        val c = config ?: return@withLock Result.failure(ErrorRouter("sin_router", "no hay router configurado"))
        cache?.let { (cuando, lista) -> if (reloj() - cuando <= maxEdadMs) return@withLock Result.success(lista) }
        runCatching { conversar(c) {} }.onSuccess { cache = reloj() to it }
    }

    /** Anota en las novedades los equipos que el router nunca había mostrado (la primera vez sólo aprende). */
    fun revisarNuevos(lista: List<EquipoRed>) {
        val antes = runCatching { JSONArray(guarda.conocidos ?: return@runCatching null) }.getOrNull()
            ?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val ahora = lista.map { it.mac }.toSet()
        if (antes != null) {
            lista.filter { it.mac !in antes && it.activo }.forEach {
                novedades?.anotar(
                    "equipo_nuevo", "Apareció un equipo nuevo en el Wi-Fi",
                    "${it.nombre}${if (it.ip.isNotEmpty()) " (${it.ip})" else ""}. Si no lo conocés, revisá quién tiene la clave del Wi-Fi.",
                    nivel = Novedad.AVISO, soloAdmin = true, clave = "red:${it.mac}", silencioMs = 24 * 3_600_000,
                )
            }
        }
        guarda.conocidos = JSONArray(((antes ?: emptySet()) + ahora).toList()).toString()
    }

    private suspend fun conversar(c: ConfigRouter, alVerCertificado: (String) -> Unit): List<EquipoRed> {
        val xmo = Xmo(c.usuario, c.contrasena, transporte(c, alVerCertificado))
        try {
            xmo.entrar()
            return Xmo.equipos(xmo.leer("Device/Hosts/Hosts", JSONObject().put("capability-flags", JSONObject().put("interface", true))))
        } finally {
            xmo.salir()
        }
    }

    companion object {
        /**
         * Envío real por HTTP(S). El router usa un certificado propio (autofirmado): la primera vez se acepta y se
         * guarda su huella SHA-256; después sólo se acepta ese mismo certificado.
         */
        fun transporteHttp(c: ConfigRouter, alVerCertificado: (String) -> Unit): suspend (String) -> String = { cuerpo ->
            withContext(Dispatchers.IO) {
                val con = runCatching { URL("${c.url}/cgi/json-req").openConnection() }
                    .getOrElse { throw ErrorRouter(ErrorRouter.SIN_RESPUESTA, "dirección del router inválida") }
                if (con is HttpsURLConnection) {
                    val fijador = Fijador(c.huella, alVerCertificado)
                    con.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(fijador), null) }.socketFactory
                    // El certificado autofirmado no trae la IP como nombre: lo que protege es la huella fijada.
                    con.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                }
                val http = con as java.net.HttpURLConnection
                try {
                    http.connectTimeout = 5000
                    http.readTimeout = 15_000
                    http.requestMethod = "POST"
                    http.doOutput = true
                    http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    val b = cuerpo.toByteArray(Charsets.UTF_8)
                    http.setFixedLengthStreamingMode(b.size)
                    http.outputStream.use { it.write(b) }
                    val codigo = http.responseCode
                    val texto = (if (codigo < 400) http.inputStream else http.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (codigo != 200) throw ErrorRouter(ErrorRouter.RESPUESTA, "el router respondió HTTP $codigo")
                    texto
                } catch (e: javax.net.ssl.SSLException) {
                    throw ErrorRouter(ErrorRouter.CERTIFICADO, "el certificado del router cambió: volvé a guardar la configuración si lo cambiaste vos")
                } catch (e: ErrorRouter) {
                    throw e
                } catch (e: Exception) {
                    throw ErrorRouter(ErrorRouter.SIN_RESPUESTA, "el router no responde (${e.javaClass.simpleName})")
                } finally {
                    http.disconnect()
                }
            }
        }
    }
}

/** Acepta el certificado si su huella es la guardada (o, sin huella todavía, cualquiera, y avisa cuál vio). */
class Fijador(private val esperada: String?, private val alVer: (String) -> Unit) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val cert = chain?.firstOrNull() ?: throw CertificateException("sin certificado")
        val huella = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
        if (esperada != null && !MessageDigest.isEqual(huella.toByteArray(), esperada.toByteArray())) {
            throw CertificateException("certificado distinto del guardado")
        }
        alVer(huella)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("no se usa")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * Rutas del router (sólo administración):
 *  - `GET    /api/v1/admin/router`  configuración (sin la contraseña) o `{configurado:false}`.
 *  - `PUT    /api/v1/admin/router`  `{url, usuario, contrasena?}`: prueba entrar y, si anda, guarda.
 *  - `DELETE /api/v1/admin/router`  olvida el router.
 *  - `GET    /api/v1/admin/red`     equipos que conoce el router: `{actualizado, equipos:[{mac, ip, nombre, activo, interfaz, tipo}]}`.
 */
class ApiRouter(private val router: Router) {
    suspend fun atender(p: Peticion, seg: List<String>): Respuesta? {
        if (seg.size != 1 || (seg[0] != "router" && seg[0] != "red")) return null
        if (seg[0] == "red") {
            if (p.metodo != "GET") return Respuesta.error(405, "metodo")
            return router.equipos().fold(
                { Respuesta(200, JSONObject().put("equipos", JSONArray(it.map { e -> e.json() }))) },
                { error(it) },
            )
        }
        return when (p.metodo) {
            "GET" -> Respuesta(200, router.config?.publico() ?: JSONObject().put("configurado", false))
            "DELETE" -> { router.olvidar(); Respuesta(200, JSONObject().put("configurado", false)) }
            "PUT" -> {
                val o = p.json() ?: return Respuesta.error(400, "datos_invalidos")
                val url = ConfigRouter.normalizarUrl(o.optString("url", "192.168.0.1"))
                    ?: return Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", "la dirección del router tiene que ser de la red de casa"))
                val usuario = o.optString("usuario").trim()
                if (usuario.isEmpty()) return Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", "falta el usuario del router"))
                // Contraseña vacía o ausente = conservar la guardada (si es el mismo router y usuario).
                val anterior = router.config
                val contrasena = o.optString("contrasena").ifEmpty {
                    anterior?.takeIf { it.url == url && it.usuario == usuario }?.contrasena.orEmpty()
                }
                if (contrasena.isEmpty()) return Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", "falta la contraseña del router"))
                router.configurar(ConfigRouter(url, usuario, contrasena)).fold(
                    { Respuesta(200, router.config!!.publico()) },
                    { error(it) },
                )
            }
            else -> Respuesta.error(405, "metodo")
        }
    }

    private fun error(e: Throwable): Respuesta {
        val r = e as? ErrorRouter ?: ErrorRouter(ErrorRouter.RESPUESTA, e.message ?: "error")
        val codigo = when (r.codigo) {
            ErrorRouter.CREDENCIALES -> 400
            "sin_router" -> 409
            else -> 502
        }
        return Respuesta(codigo, JSONObject().put("error", r.codigo).put("detalle", r.message ?: ""))
    }
}
