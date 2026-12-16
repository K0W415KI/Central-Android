package com.jfedele.central

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

/**
 * Con qué entró el pedido: la clave de administración del QR (prueba de que se tiene el celular de la Central en la
 * mano), una sesión del panel abierta con usuario y contraseña o la clave propia de un dispositivo.
 * [CELULAR] era la clave fija de los celulares del QR: desde la 1.7 no se acepta (ver [Credenciales]) y queda sólo
 * como el rol de un pedido que todavía no se autenticó.
 */
enum class Rol { CELULAR, ADMIN, PANEL,
    /** Clave propia de un dispositivo de una persona de la casa (completa o de avisos; ver [Grupo]). */
    DISPOSITIVO;
    val administra: Boolean get() = this == ADMIN || this == PANEL
}

class Peticion(
    val metodo: String,
    val ruta: String,
    val ip: InetAddress,
    val rol: Rol = Rol.CELULAR,
    val cuerpo: String = "",
    /** El valor de `Authorization: Bearer …` (clave o token de sesión), si vino. */
    val credencial: String? = null,
    /** Cabeceras en minúscula. */
    val cabeceras: Map<String, String> = emptyMap(),
    /** La persona y el dispositivo que hicieron el pedido (rol DISPOSITIVO), si se los resolvió (ver [Api.atender]). */
    val acceso: Acceso? = null,
) {
    /** El cuerpo como JSON, o null si no lo es. */
    fun json(): JSONObject? = runCatching { JSONObject(cuerpo) }.getOrNull()

    /** La persona que hizo el pedido, si es de alguien. */
    val persona: Persona? get() = acceso?.persona

    /** Puede administrar la casa: clave de administración, sesión del panel o persona administradora con su clave completa. */
    val administra: Boolean get() = rol.administra || (rol == Rol.DISPOSITIVO && acceso?.administra == true)

    /**
     * Lo que puede ver y usar: lo de la persona con la clave de un dispositivo; todo con una sesión del panel (es de un
     * administrador, o la cuenta única de antes de la 1.7). Nada con la clave de administración del QR ni sin
     * autenticar: no son de ninguna persona (ver [Credenciales]).
     */
    val permisos: Permisos get() = when (rol) {
        Rol.DISPOSITIVO -> acceso?.persona?.efectivos ?: SIN_PERMISOS
        Rol.PANEL -> Permisos.TODOS
        Rol.ADMIN, Rol.CELULAR -> SIN_PERMISOS
    }

    fun conAcceso(a: Acceso?) = Peticion(metodo, ruta, ip, rol, cuerpo, credencial, cabeceras, a)

    companion object {
        private val SIN_PERMISOS = Permisos(emptySet(), false, emptySet(), false)
    }
}

class Respuesta(
    val codigo: Int,
    val datos: ByteArray,
    val tipo: String,
    val cabeceras: Map<String, String> = emptyMap(),
    /** Cuenta para el bloqueo por intentos aunque haya salido bien (por ejemplo, un vínculo nuevo). */
    val contarIntento: Boolean = false,
) {
    constructor(codigo: Int, cuerpo: JSONObject, contarIntento: Boolean = false) :
        this(codigo, cuerpo.toString().toByteArray(Charsets.UTF_8), JSON, emptyMap(), contarIntento)

    /** El cuerpo leído como JSON (respuestas de la API). */
    val cuerpo: JSONObject get() = JSONObject(String(datos, Charsets.UTF_8))

    companion object {
        const val JSON = "application/json; charset=utf-8"
        fun error(codigo: Int, motivo: String) = Respuesta(codigo, JSONObject().put("error", motivo))
    }
}

/**
 * Servidor HTTP mínimo de la Central: una petición por conexión.
 * Atiende la red de casa y Tailscale (nunca internet). [publico] atiende sin credencial lo que no trae datos
 * (páginas del panel) y el inicio de sesión; si devuelve 401 cuenta como intento fallido. Todo lo demás exige
 * `Authorization: Bearer <clave o token>`. Con 10 intentos fallidos en un minuto desde una dirección, la bloquea
 * con 429 hasta que pase el minuto.
 */
class Servidor(
    private val puerto: Int,
    private val autenticar: (String) -> Rol?,
    private val atender: suspend (Peticion) -> Respuesta,
    private val alAcceder: (Peticion) -> Unit = {},
    private val publico: (Peticion) -> Respuesta? = { null },
    private val reloj: () -> Long = System::currentTimeMillis,
    private val permitida: (InetAddress) -> Boolean = Red::permitida,
    /** Host al que se le habló: sólo direcciones propias o nombres de Tailscale (frena el DNS rebinding). */
    private val hostPermitido: (String) -> Boolean = Red::hostPermitido,
) {
    private var socket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private val fallos = HashMap<String, ArrayDeque<Long>>()

    /** Puerto en el que quedó escuchando (útil con puerto 0 en las pruebas). */
    val puertoReal: Int? get() = socket?.localPort

    fun iniciar() {
        if (socket != null) return
        val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(puerto)) }
        socket = s
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            while (isActive) {
                val c = try { s.accept() } catch (_: IOException) { break }
                launch { runCatching { manejar(c) } }
            }
        }
    }

    fun detener() {
        scope?.cancel()
        scope = null
        runCatching { socket?.close() }
        socket = null
    }

    private suspend fun manejar(c: Socket) = c.use { s ->
        s.soTimeout = 5000
        val ip = s.inetAddress
        val entrada = s.getInputStream()
        val cabecera = leerCabecera(entrada) ?: return@use
        val lineas = cabecera.split("\r\n")
        val partes = lineas.first().split(' ')
        if (partes.size < 3) return@use escribir(s, Respuesta.error(400, "pedido_invalido"))
        val metodo = partes[0].uppercase()
        val ruta = partes[1].substringBefore('?')
        val headers = lineas.drop(1).mapNotNull {
            val i = it.indexOf(':')
            if (i <= 0) null else it.substring(0, i).trim().lowercase() to it.substring(i + 1).trim()
        }.toMap()
        if (!permitida(ip)) return@use escribir(s, Respuesta.error(403, "fuera_de_la_red"))
        // Contra páginas web: el Host tiene que ser la Central (no un dominio ajeno que resuelva a ella) y, si el
        // navegador manda Origin, tiene que ser la propia Central (el panel); cualquier otro sitio queda afuera.
        val host = headers["host"].orEmpty()
        if (!hostPermitido(host)) return@use escribir(s, Respuesta.error(403, "host_no_permitido"))
        val origen = headers["origin"]
        if (origen != null && !origen.equals("http://$host", ignoreCase = true)) return@use escribir(s, Respuesta.error(403, "origen_no_permitido"))
        val largo = headers["content-length"]?.toIntOrNull() ?: 0
        if (largo > MAX_CUERPO) return@use escribir(s, Respuesta.error(413, "demasiado_grande"))
        val cuerpo = leerCuerpo(entrada, largo) ?: return@use
        val credencial = headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
        val base = Peticion(metodo, ruta, ip, Rol.CELULAR, cuerpo, credencial, headers)
        if (metodo == "GET") publico(base)?.let { return@use escribir(s, it) }
        if (bloqueada(ip)) return@use escribir(s, Respuesta.error(429, "demasiados_intentos"))
        publico(base)?.let {
            if (it.codigo == 401 || it.contarIntento) anotarFallo(ip)
            return@use escribir(s, it)
        }
        val rol = credencial?.takeIf { it.isNotEmpty() }?.let(autenticar)
        val r = if (rol == null) {
            anotarFallo(ip)
            Respuesta.error(401, "clave")
        } else {
            val p = Peticion(metodo, ruta, ip, rol, cuerpo, credencial, headers)
            runCatching { atender(p) }.getOrElse { Respuesta.error(500, "error_interno") }.also { alAcceder(p) }
        }
        escribir(s, r)
    }

    /** Lee hasta la línea en blanco (máx. 8 KB). */
    private fun leerCabecera(input: InputStream): String? {
        val buf = StringBuilder()
        while (buf.length < 8192) {
            val b = input.read()
            if (b < 0) return null
            buf.append(b.toChar())
            if (buf.endsWith("\r\n\r\n")) return buf.substring(0, buf.length - 4)
        }
        return null
    }

    private fun leerCuerpo(input: InputStream, largo: Int): String? {
        if (largo <= 0) return ""
        val b = ByteArray(largo)
        var leidos = 0
        while (leidos < largo) {
            val n = input.read(b, leidos, largo - leidos)
            if (n < 0) return null
            leidos += n
        }
        return String(b, Charsets.UTF_8)
    }

    @Synchronized private fun bloqueada(ip: InetAddress): Boolean {
        val q = fallos[ip.hostAddress] ?: return false
        val ahora = reloj()
        while (q.isNotEmpty() && ahora - q.first() > 60_000) q.removeFirst()
        return q.size >= 10
    }

    @Synchronized private fun anotarFallo(ip: InetAddress) {
        fallos.getOrPut(ip.hostAddress ?: "?") { ArrayDeque() }.addLast(reloj())
    }

    private fun escribir(s: Socket, r: Respuesta) {
        val head = buildString {
            append("HTTP/1.1 ${r.codigo} ${motivo(r.codigo)}\r\n")
            append("Content-Type: ${r.tipo}\r\n")
            append("Content-Length: ${r.datos.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            if (r.codigo == 401) append("WWW-Authenticate: Bearer\r\n")
            r.cabeceras.forEach { (k, v) -> append("$k: $v\r\n") }
            append("Connection: close\r\n\r\n")
        }
        s.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(r.datos); flush() }
    }

    private fun motivo(c: Int) = when (c) {
        200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"
        429 -> "Too Many Requests"; else -> "Error"
    }

    companion object {
        private const val MAX_CUERPO = 16 * 1024

        /** Autenticación por claves fijas (se comparan todas, en tiempo constante). */
        fun porClaves(claves: () -> Map<Rol, String>): (String) -> Rol? = { dada ->
            var encontrado: Rol? = null
            claves().forEach { (rol, clave) ->
                if (clave.isNotEmpty() && MessageDigest.isEqual(dada.toByteArray(), clave.toByteArray()) && encontrado == null) encontrado = rol
            }
            encontrado
        }
    }
}
