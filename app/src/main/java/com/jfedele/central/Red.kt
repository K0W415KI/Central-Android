package com.jfedele.central

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** Red de casa: magic packet, chequeo por TCP y direcciones propias. */
object Red {
    private val MAC = Regex("^([0-9A-Fa-f]{2}[:-]?){5}[0-9A-Fa-f]{2}$")

    fun macValida(mac: String) = MAC.matches(mac.trim())

    /** "aabb-cc ddeeff" -> "AA:BB:CC:DD:EE:FF" */
    fun normalizarMac(mac: String): String = mac.filter { it.isLetterOrDigit() }.uppercase().chunked(2).joinToString(":")

    fun bytesMac(mac: String): ByteArray {
        val hex = mac.filter { it.isLetterOrDigit() }
        require(hex.length == 12) { "MAC inválida" }
        return ByteArray(6) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    /** 6 bytes 0xFF + la MAC repetida 16 veces (102 bytes). */
    fun magicPacket(mac: ByteArray): ByteArray {
        val p = ByteArray(6 + 16 * 6) { 0xFF.toByte() }
        for (i in 0 until 16) System.arraycopy(mac, 0, p, 6 + i * 6, 6)
        return p
    }

    /** 100.64.0.0/10: las direcciones que reparte Tailscale. */
    fun esTailscale(ip: String): Boolean {
        val p = ip.split('.')
        if (p.size != 4) return ip.lowercase().startsWith("fd7a:115c:a1e0:")
        val a = p[0].toIntOrNull() ?: return false
        val b = p[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    /** Desde dónde se acepta un pedido: la red de casa, Tailscale o el propio celular. Nunca internet. */
    fun permitida(ip: InetAddress): Boolean = when {
        ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress -> true
        ip is Inet4Address -> esTailscale(ip.hostAddress ?: "")
        ip is Inet6Address -> esTailscale(ip.hostAddress ?: "")
        else -> false
    }

    /**
     * El `Host` al que se le habló a la Central (sin el puerto). Se aceptan sus propias direcciones, loopback,
     * nombres de una sola etiqueta (`central`) y nombres de Tailscale (`*.ts.net`). Cualquier otro dominio se
     * rechaza: así una página que haga apuntar su propio dominio a la Central (DNS rebinding) no puede leerla.
     */
    fun hostPermitido(host: String, propias: () -> List<String> = ::todasLasDirecciones): Boolean {
        val crudo = host.trim().lowercase()
        val h = when {
            crudo.startsWith("[") -> crudo.substringAfter('[').substringBefore(']')   // [IPv6]:puerto
            crudo.count { it == ':' } == 1 -> crudo.substringBefore(':')             // nombre o IPv4 con puerto
            else -> crudo                                                            // sin puerto
        }
        if (h.isEmpty()) return false
        val esIp = h.all { it.isDigit() || it == '.' } || h.contains(':')
        if (!esIp) return !h.contains('.') || h.endsWith(".ts.net")
        if (h == "127.0.0.1" || h == "::1" || h == "localhost") return true
        return propias().any { it.equals(h, ignoreCase = true) }
    }

    /** Todas las direcciones propias (IPv4 e IPv6, sin el sufijo de zona). */
    fun todasLasDirecciones(): List<String> =
        runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
            .flatMap { it.inetAddresses.toList() }
            .mapNotNull { it.hostAddress?.substringBefore('%') }

    /**
     * La red Wi-Fi (o Ethernet) de verdad, no la VPN de Tailscale: con la VPN activa, la «red activa» es el túnel
     * y el broadcast calculado sobre su dirección no llega a ninguna PC.
     */
    @Suppress("DEPRECATION")
    fun redDeCasa(context: Context): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return cm.allNetworks.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }

    fun broadcast(context: Context, red: Network): InetAddress? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val la = cm.getLinkProperties(red)?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return null
        return calcularBroadcast(la.address.address, la.prefixLength)
    }

    fun calcularBroadcast(ip: ByteArray, prefijo: Int): InetAddress {
        val n = ip.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
        val mask = if (prefijo == 0) 0 else -1 shl (32 - prefijo)
        val bc = n or mask.inv()
        return InetAddress.getByAddress(ByteArray(4) { i -> (bc shr (24 - i * 8)).toByte() })
    }

    /** Manda el magic packet por el Wi-Fi de casa, varias veces (UDP no garantiza la entrega). */
    suspend fun encender(context: Context, mac: String) = withContext(Dispatchers.IO) {
        val red = redDeCasa(context) ?: error("el celular no está conectado al Wi-Fi de casa")
        val destinos = listOfNotNull(broadcast(context, red), InetAddress.getByName("255.255.255.255"))
        val paquete = magicPacket(bytesMac(mac))
        DatagramSocket().use { s ->
            // Atarlo al Wi-Fi asegura la salida, pero con una VPN activa Android lo prohíbe (EPERM): ahí va por la
            // ruta normal, que para la red de casa igual es el Wi-Fi (Tailscale sólo toma 100.64.0.0/10).
            runCatching { red.bindSocket(s) }
            s.broadcast = true
            repeat(3) {
                destinos.forEach { d -> s.send(DatagramPacket(paquete, paquete.size, d, 9)) }
                delay(100)
            }
        }
    }

    /** true si la PC acepta una conexión TCP en ese puerto (está prendida). */
    suspend fun responde(context: Context, ip: String, puerto: Int, timeoutMs: Int = 1500): Boolean = withContext(Dispatchers.IO) {
        if (ip.isBlank()) return@withContext false
        // Sin atarse al Wi-Fi: con Tailscale activo Android no lo permite (ver encender).
        runCatching {
            java.net.Socket().use { it.connect(InetSocketAddress(ip.trim(), puerto), timeoutMs) }
            true
        }.getOrDefault(false)
    }

    /** Direcciones IPv4 propias: primero Tailscale (sirve desde cualquier lado), después la de casa. */
    /**
     * Las direcciones con el nombre MagicDNS de la Central agregado después de su IP de Tailscale (`<ip-ts>,<nombre>,…`),
     * si [nombreDe] lo encuentra. Es lo que va en el enlace de invitación y en el vínculo de cada celular (ver
     * [NombreTailscale]).
     */
    fun conNombreTailscale(hosts: List<String>, nombreDe: (String) -> String?): List<String> {
        val ip = hosts.firstOrNull { esTailscale(it) } ?: return hosts
        val nombre = nombreDe(ip) ?: return hosts
        if (nombre in hosts) return hosts
        return hosts.toMutableList().apply { add(indexOf(ip) + 1, nombre) }
    }

    fun direcciones(): List<String> {
        val todas = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
        return todas.filter { esTailscale(it) } + todas.filter { !esTailscale(it) && InetAddress.getByName(it).isSiteLocalAddress }
    }
}
