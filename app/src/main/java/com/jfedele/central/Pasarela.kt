package com.jfedele.central

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Pasarela de video: lleva el RTSP de una cámara de la casa hasta un celular vinculado que está afuera (por Tailscale).
 *
 * Protocolo (una conexión por stream):
 *  1. El celular abre TCP al puerto de la pasarela y manda una línea: `CAMARA/1 <id> <clave>\r\n`.
 *  2. La Central revisa que venga de casa o de Tailscale, la clave (la completa de un dispositivo de la casa: desde la
 *     1.7 ninguna clave fija del QR, ver [Credenciales]), que la cámara esté dada de alta y que esa clave tenga permiso para verla. Abre TCP a la cámara (puerto RTSP) con un Socket común — sin atarlo al Wi-Fi, que con Tailscale
 *     activo Android no permite.
 *  3. Responde `OK\r\n` (o `ERROR <motivo>\r\n` y corta) y desde ahí copia bytes en los dos sentidos, sin mirarlos.
 *
 * La Central no conoce la contraseña de la cámara: el RTSP (con su autenticación) pasa por adentro sin tocarse.
 * Con 10 intentos fallidos en un minuto desde una dirección, la bloquea hasta que pase el minuto.
 */
class Pasarela(
    private val puerto: Int,
    private val autenticar: (String) -> Rol?,
    private val camaras: () -> List<CamaraCentral>,
    private val alConectar: (InetAddress, Rol, CamaraCentral) -> Unit = { _, _, _ -> },
    private val permitida: (InetAddress) -> Boolean = Red::permitida,
    private val reloj: () -> Long = System::currentTimeMillis,
    private val maxConexiones: Int = 6,
    /** Si esa clave puede ver esa cámara (clave, id de la cámara): la de avisos no, y cada persona sólo las suyas. */
    private val puedeVer: (String, String) -> Boolean = { _, _ -> true },
) {
    private var socket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private val fallos = HashMap<String, ArrayDeque<Long>>()
    private val activas = AtomicInteger(0)
    private val abiertos = java.util.Collections.synchronizedSet(HashSet<Socket>())

    val puertoReal: Int? get() = socket?.localPort
    val conexiones: Int get() = activas.get()

    fun iniciar() {
        if (socket != null) return
        val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(puerto)) }
        socket = s
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            while (isActive) {
                val c = try { s.accept() } catch (_: IOException) { break }
                launch { runCatching { atender(c) }; runCatching { c.close() } }
            }
        }
    }

    fun detener() {
        scope?.cancel()
        scope = null
        runCatching { socket?.close() }
        socket = null
        // Cierra los streams en curso: si no, los hilos de copia quedan bloqueados leyendo.
        synchronized(abiertos) { abiertos.toList() }.forEach { runCatching { it.close() } }
    }

    private fun atender(c: Socket) {
        val ip = c.inetAddress
        c.soTimeout = 5000
        val salida = c.getOutputStream()
        if (!permitida(ip)) return responder(salida, "ERROR fuera_de_la_red")
        if (bloqueada(ip)) return responder(salida, "ERROR demasiados_intentos")
        val linea = leerLinea(c.getInputStream()) ?: return
        val partes = linea.split(' ')
        if (partes.size != 3 || partes[0] != "CAMARA/1") {
            anotarFallo(ip)
            return responder(salida, "ERROR pedido_invalido")
        }
        val rol = partes[2].takeIf { it.isNotEmpty() }?.let(autenticar)
        if (rol == null) {
            anotarFallo(ip)
            return responder(salida, "ERROR clave")
        }
        val camara = camaras().firstOrNull { it.id == partes[1] } ?: return responder(salida, "ERROR camara_desconocida")
        if (!puedeVer(partes[2], camara.id)) return responder(salida, "ERROR sin_permiso")
        if (activas.incrementAndGet() > maxConexiones) {
            activas.decrementAndGet()
            return responder(salida, "ERROR ocupada")
        }
        try {
            val cam = Socket()
            try {
                cam.connect(InetSocketAddress(camara.host, camara.puertoRtsp), 3000)
            } catch (e: IOException) {
                runCatching { cam.close() }
                return responder(salida, "ERROR sin_respuesta")
            }
            cam.use {
                responder(salida, "OK")
                alConectar(ip, rol, camara)
                c.soTimeout = 0
                c.tcpNoDelay = true
                cam.tcpNoDelay = true
                c.keepAlive = true
                cam.keepAlive = true
                abiertos += c; abiertos += cam
                try {
                    puente(c, cam)
                } finally {
                    abiertos -= c; abiertos -= cam
                }
            }
        } finally {
            activas.decrementAndGet()
        }
    }

    /** Copia en los dos sentidos hasta que una punta corte; entonces cierra las dos. */
    private fun puente(a: Socket, b: Socket) {
        val haciaCamara = Thread({ copiar(a.getInputStream(), b.getOutputStream()); cerrar(a, b) }, "pasarela-subida")
        haciaCamara.isDaemon = true
        haciaCamara.start()
        copiar(b.getInputStream(), a.getOutputStream())
        cerrar(a, b)
        haciaCamara.join(2000)
    }

    private fun copiar(de: InputStream, a: OutputStream) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = de.read(buf)
                if (n < 0) break
                a.write(buf, 0, n)
                a.flush()
            }
        } catch (_: IOException) {
        }
    }

    private fun cerrar(a: Socket, b: Socket) {
        runCatching { a.close() }
        runCatching { b.close() }
    }

    /** Lee una línea ASCII terminada en \n (máx. 512 bytes) sin leer de más: lo que sigue es RTSP. */
    private fun leerLinea(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 512) {
            val b = try { input.read() } catch (_: IOException) { return null }
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    private fun responder(o: OutputStream, texto: String) {
        runCatching { o.write("$texto\r\n".toByteArray(Charsets.US_ASCII)); o.flush() }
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
}
