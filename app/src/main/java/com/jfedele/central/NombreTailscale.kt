package com.jfedele.central

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * El nombre MagicDNS de la Central (`<equipo>.<tailnet>.ts.net`), para el enlace de invitación (m5 del QA de la 2.3).
 *
 * Cuando se comparte la Central con otra cuenta de Tailscale, su IP en el tailnet del invitado es «normalmente» la
 * misma, pero puede cambiar si ahí está ocupada; a una máquina compartida se llega siempre por ese nombre (documentación
 * de Tailscale, *Share a machine with another user*). La Central no lo sabe de antemano: lo pregunta con una búsqueda
 * inversa (PTR) de su propia IP de Tailscale al DNS de Tailscale (100.100.100.100), que contesta los nombres del tailnet
 * con MagicDNS prendido. Si no contesta (Tailscale apagado o sin MagicDNS), no hay nombre y el enlace queda como antes.
 */
class NombreTailscale(
    private val servidor: InetSocketAddress = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(100, 100, 100, 100)), 53),
    private val esperaMs: Int = 1500,
    private val reloj: () -> Long = System::currentTimeMillis,
) {
    private var cache: Triple<String, String?, Long>? = null

    /** El nombre de [ip] (sin el punto final), o null. Se guarda 10 minutos (también la falta de respuesta, 1 minuto). */
    @Synchronized
    fun de(ip: String): String? {
        cache?.let { (i, n, hasta) -> if (i == ip && reloj() < hasta) return n }
        val n = runCatching { consultar(ip) }.getOrNull()
        cache = Triple(ip, n, reloj() + if (n != null) 10 * 60_000L else 60_000L)
        return n
    }

    private fun consultar(ip: String): String? {
        val partes = ip.split('.')
        if (partes.size != 4 || partes.any { it.toIntOrNull() !in 0..255 }) return null
        val id = (reloj() and 0xFFFF).toInt()
        val pedido = pedidoPtr(id, partes.reversed().joinToString(".") + ".in-addr.arpa")
        DatagramSocket().use { s ->
            s.soTimeout = esperaMs
            s.send(DatagramPacket(pedido, pedido.size, servidor))
            val buf = ByteArray(512)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            return respuestaPtr(buf.copyOf(p.length), id)?.removeSuffix(".")?.lowercase()
                ?.takeIf { it.endsWith(".ts.net") && it.length <= 253 && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
        }
    }

    companion object {
        /** Un pedido DNS estándar, recursivo, de un PTR para [nombre]. */
        fun pedidoPtr(id: Int, nombre: String): ByteArray {
            val o = ByteArrayOutputStream()
            fun u16(v: Int) { o.write(v shr 8 and 0xFF); o.write(v and 0xFF) }
            u16(id); u16(0x0100); u16(1); u16(0); u16(0); u16(0)
            nombre.split('.').filter { it.isNotEmpty() }.forEach { e -> o.write(e.length); o.write(e.toByteArray(Charsets.US_ASCII)) }
            o.write(0)
            u16(12); u16(1)                      // PTR, IN
            return o.toByteArray()
        }

        /** El primer PTR de la respuesta con ese [id], o null. Sigue los punteros de compresión de nombres. */
        fun respuestaPtr(r: ByteArray, id: Int): String? {
            if (r.size < 12) return null
            fun u16(i: Int) = (r[i].toInt() and 0xFF shl 8) or (r[i + 1].toInt() and 0xFF)
            if (u16(0) != id || r[2].toInt() and 0x80 == 0 || r[3].toInt() and 0x0F != 0) return null
            val preguntas = u16(4); val respuestas = u16(6)
            fun saltarNombre(desde: Int): Int {
                var i = desde
                while (i < r.size) {
                    val n = r[i].toInt() and 0xFF
                    if (n == 0) return i + 1
                    if (n and 0xC0 == 0xC0) return i + 2
                    i += n + 1
                }
                return r.size
            }
            fun leerNombre(desde: Int): String? {
                val sb = StringBuilder(); var i = desde; var saltos = 0
                while (i < r.size && saltos < 20) {
                    val n = r[i].toInt() and 0xFF
                    when {
                        n == 0 -> return sb.toString()
                        n and 0xC0 == 0xC0 -> { if (i + 1 >= r.size) return null; i = ((n and 0x3F) shl 8) or (r[i + 1].toInt() and 0xFF); saltos++ }
                        else -> { if (i + 1 + n > r.size) return null; sb.append(String(r, i + 1, n, Charsets.US_ASCII)).append('.'); i += n + 1 }
                    }
                }
                return null
            }
            var i = 12
            repeat(preguntas) { i = saltarNombre(i) + 4 }
            repeat(respuestas) {
                i = saltarNombre(i)
                if (i + 10 > r.size) return null
                val tipo = u16(i); val largo = u16(i + 8)
                if (tipo == 12) return leerNombre(i + 10)
                i += 10 + largo
            }
            return null
        }
    }
}
