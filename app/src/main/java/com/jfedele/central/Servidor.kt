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

class Peticion(val metodo: String, val ruta: String, val ip: InetAddress)

class Respuesta(val codigo: Int, val cuerpo: JSONObject) {
    companion object {
        fun error(codigo: Int, motivo: String) = Respuesta(codigo, JSONObject().put("error", motivo))
    }
}

/**
 * Servidor HTTP mínimo de la Central: sólo JSON, una petición por conexión.
 * Atiende la red de casa y Tailscale (nunca internet), exige `Authorization: Bearer <clave>` y,
 * con 10 claves erróneas en un minuto desde una dirección, la bloquea con 429 hasta que pase el minuto.
 */
class Servidor(
    private val puerto: Int,
    private val clave: () -> String,
    private val atender: suspend (Peticion) -> Respuesta,
    private val alAcceder: (InetAddress) -> Unit = {},
    private val reloj: () -> Long = System::currentTimeMillis,
    private val permitida: (InetAddress) -> Boolean = Red::permitida,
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
        val cabecera = leerCabecera(s.getInputStream()) ?: return@use
        val lineas = cabecera.split("\r\n")
        val partes = lineas.first().split(' ')
        if (partes.size < 3) return@use escribir(s, Respuesta.error(400, "pedido_invalido"))
        val headers = lineas.drop(1).mapNotNull {
            val i = it.indexOf(':')
            if (i <= 0) null else it.substring(0, i).trim().lowercase() to it.substring(i + 1).trim()
        }.toMap()
        val r = when {
            !permitida(ip) -> Respuesta.error(403, "fuera_de_la_red")
            bloqueada(ip) -> Respuesta.error(429, "demasiados_intentos")
            !autorizada(headers["authorization"]) -> { anotarFallo(ip); Respuesta.error(401, "clave") }
            else -> {
                val p = Peticion(partes[0].uppercase(), partes[1].substringBefore('?'), ip)
                runCatching { atender(p) }.getOrElse { Respuesta.error(500, "error_interno") }
                    .also { alAcceder(ip) }
            }
        }
        escribir(s, r)
    }

    /** Lee hasta la línea en blanco (máx. 8 KB). El cuerpo se ignora: la API no lo usa. */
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

    private fun autorizada(h: String?): Boolean {
        if (h == null || !h.startsWith("Bearer ", ignoreCase = true)) return false
        val dada = h.substring(7).trim().toByteArray()
        return MessageDigest.isEqual(dada, clave().toByteArray())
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
        val cuerpo = r.cuerpo.toString().toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 ${r.codigo} ${motivo(r.codigo)}\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${cuerpo.size}\r\n")
            append("Cache-Control: no-store\r\n")
            if (r.codigo == 401) append("WWW-Authenticate: Bearer\r\n")
            append("Connection: close\r\n\r\n")
        }
        s.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(cuerpo); flush() }
    }

    private fun motivo(c: Int) = when (c) {
        200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 405 -> "Method Not Allowed"; 429 -> "Too Many Requests"; else -> "Error"
    }
}
