package com.jfedele.central

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Lo que devuelve una búsqueda, antes de guardarse. */
data class Hallazgo(
    val id: String,
    val host: String,
    /** Null si no se supo por ONVIF (sólo respondió el 554): se conserva el anterior, o 80. */
    val puertoOnvif: Int? = null,
    val fabricante: String = "",
    val modelo: String = "",
    /** [CamaraCentral.THINGINO], [CamaraCentral.DAHUA] o null si no se pudo deducir. */
    val tipo: String? = null,
)

/** Una cámara vista en la red de casa que todavía no se dio de alta. */
data class CamaraEncontrada(
    val id: String,
    val host: String,
    val puertoOnvif: Int,
    val fabricante: String,
    val modelo: String,
    val primeraVez: Long,
    val ultimaVez: Long,
    val ignorada: Boolean = false,
    val tipo: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("host", host).put("puertoOnvif", puertoOnvif)
        .put("fabricante", fabricante).put("modelo", modelo).put("primeraVez", primeraVez).put("ultimaVez", ultimaVez)
        .put("tipo", tipo ?: JSONObject.NULL)

    private fun guardado(): JSONObject = json().put("ignorada", ignorada)

    companion object {
        fun desdeJson(o: JSONObject): CamaraEncontrada? = runCatching {
            CamaraEncontrada(
                o.getString("id"), o.getString("host"), o.optInt("puertoOnvif", 80), o.optString("fabricante"),
                o.optString("modelo"), o.optLong("primeraVez"), o.optLong("ultimaVez"), o.optBoolean("ignorada"),
                o.optString("tipo").takeIf { it in CamaraCentral.TIPOS },
            )
        }.getOrNull()

        fun listaDesdeJson(texto: String?): List<CamaraEncontrada> {
            val a = runCatching { JSONArray(texto ?: return emptyList()) }.getOrNull() ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::desdeJson) }
        }

        fun listaAJson(l: List<CamaraEncontrada>): String = JSONArray(l.map { it.guardado() }).toString()
    }
}

/** Dónde quedan las encontradas (junto a las cámaras, en el almacenamiento protegido por dispositivo). */
interface GuardaEncontradas {
    var encontradas: List<CamaraEncontrada>
    var ultimaBusqueda: Long
}

/**
 * Búsqueda de cámaras en la red de casa. Corre al pedirla (desde la administración) y una vez por día
 * ([BusquedaDiaria]). Lo encontrado se guarda; las ya dadas de alta (por host) y las ignoradas no se listan.
 * Las que no vuelven a aparecer en [OLVIDO] días se olvidan.
 */
class Buscador(
    private val guarda: GuardaEncontradas,
    private val dadasDeAlta: () -> List<CamaraCentral>,
    private val buscarEnRed: suspend () -> List<Hallazgo>,
    private val ahora: () -> Long = System::currentTimeMillis,
    private val alcance: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Una cámara que no se conocía y no está dada de alta (para avisarles a los administradores). */
    private val alNueva: (CamaraEncontrada) -> Unit = {},
) {
    private val enCurso = AtomicBoolean(false)
    val buscando: Boolean get() = enCurso.get()

    /** Arranca una búsqueda en segundo plano. False si ya había una en curso. */
    fun iniciar(alTerminar: () -> Unit = {}): Boolean {
        if (!enCurso.compareAndSet(false, true)) return false
        alcance.launch {
            try { incorporar(runCatching { buscarEnRed() }.getOrDefault(emptyList())) } finally {
                enCurso.set(false)
                alTerminar()
            }
        }
        return true
    }

    /** Suma lo encontrado a lo guardado: mismo id o mismo host = la misma cámara (el id no cambia). */
    @Synchronized
    fun incorporar(hallazgos: List<Hallazgo>) {
        val t = ahora()
        val lista = guarda.encontradas.toMutableList()
        val deAlta = dadasDeAlta().map { it.host }.toSet()
        hallazgos.filter { CamaraCentral.ipDeCasa(it.host) }.distinctBy { it.host }.forEach { h ->
            val i = lista.indexOfFirst { it.id == h.id }.takeIf { it >= 0 } ?: lista.indexOfFirst { it.host == h.host }
            if (i >= 0) {
                val v = lista[i]
                val nueva = v.copy(
                    host = h.host, puertoOnvif = h.puertoOnvif ?: v.puertoOnvif, ultimaVez = t,
                    fabricante = h.fabricante.ifEmpty { v.fabricante }, modelo = h.modelo.ifEmpty { v.modelo },
                    tipo = h.tipo ?: v.tipo,
                )
                lista[i] = nueva
                // Si cambió de IP, la otra entrada con ese host quedó vieja.
                lista.removeAll { it !== nueva && it.host == h.host }
            } else {
                val nueva = CamaraEncontrada(h.id, h.host, h.puertoOnvif ?: 80, h.fabricante, h.modelo, t, t, tipo = h.tipo)
                lista += nueva
                if (h.host !in deAlta) alNueva(nueva)
            }
        }
        guarda.encontradas = lista.filter { t - it.ultimaVez <= OLVIDO }
        guarda.ultimaBusqueda = t
    }

    /** Para la administración: sin las ignoradas ni las que ya están dadas de alta. */
    fun visibles(): List<CamaraEncontrada> {
        val hosts = dadasDeAlta().map { it.host }.toSet()
        return guarda.encontradas.filter { !it.ignorada && it.host !in hosts }
    }

    /** False si no existe. */
    @Synchronized
    fun ignorar(id: String): Boolean {
        val l = guarda.encontradas
        if (l.none { it.id == id }) return false
        guarda.encontradas = l.map { if (it.id == id) it.copy(ignorada = true) else it }
        return true
    }

    fun estado(): JSONObject = JSONObject()
        .put("buscando", buscando)
        .put("ultimaBusqueda", guarda.ultimaBusqueda.takeIf { it > 0 } ?: JSONObject.NULL)
        .put("camaras", JSONArray(visibles().map { it.json() }))

    companion object {
        const val OLVIDO = 30L * 24 * 3_600_000L
    }
}

/** WS-Discovery (ONVIF): el Probe y la lectura de las respuestas. Sin Android, para probarlo con JUnit. */
object WsDiscovery {
    const val GRUPO = "239.255.255.250"
    const val PUERTO = 3702

    fun probe(mensaje: String = UUID.randomUUID().toString()): String =
        """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" """ +
            """xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" """ +
            """xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" """ +
            """xmlns:dn="http://www.onvif.org/ver10/network/wsdl">""" +
            "<e:Header><w:MessageID>urn:uuid:$mensaje</w:MessageID>" +
            """<w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>""" +
            """<w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>""" +
            "</e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>"

    private fun etiqueta(xml: String, nombre: String): String? =
        Regex("""<(?:[\w.-]+:)?$nombre\b[^>]*>(.*?)</(?:[\w.-]+:)?$nombre>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.trim()

    /**
     * Las cámaras de un ProbeMatches. Sólo direcciones de la red de casa. El id sale del EndpointReference
     * (`urn:uuid:…`); si no hay, del host.
     */
    fun leer(xml: String): List<Hallazgo> {
        if (!xml.contains("ProbeMatch")) return emptyList()
        return Regex("""<(?:[\w.-]+:)?ProbeMatch\b[^>]*>(.*?)</(?:[\w.-]+:)?ProbeMatch>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).mapNotNull { m ->
                val bloque = m.groupValues[1]
                val xaddr = etiqueta(bloque, "XAddrs").orEmpty().split(Regex("\\s+"))
                    .mapNotNull { runCatching { URI(it) }.getOrNull() }
                    .firstOrNull { it.host != null && CamaraCentral.ipDeCasa(it.host) } ?: return@mapNotNull null
                val scopes = etiqueta(bloque, "Scopes").orEmpty().split(Regex("\\s+"))
                fun scope(tipo: String) = scopes.firstOrNull { it.startsWith("onvif://www.onvif.org/$tipo/") }
                    ?.substringAfter("onvif://www.onvif.org/$tipo/")
                    ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }?.trim().orEmpty()
                val direccion = etiqueta(bloque, "Address").orEmpty()
                val fabricante = scope("mfr").ifEmpty { scope("name") }.take(60)
                Hallazgo(
                    id = idDesde(direccion, xaddr.host),
                    host = xaddr.host,
                    puertoOnvif = if (xaddr.port > 0) xaddr.port else 80,
                    fabricante = fabricante,
                    modelo = scope("hardware").take(60),
                    tipo = tipoPorFabricante("$fabricante ${scope("name")}"),
                )
            }.toList()
    }

    /** Por lo que la cámara dice de sí misma en los scopes. */
    fun tipoPorFabricante(texto: String): String? {
        val t = texto.lowercase()
        return when {
            "dahua" in t || "imou" in t -> CamaraCentral.DAHUA
            "thingino" in t -> CamaraCentral.THINGINO
            else -> null
        }
    }

    /** `urn:uuid:2419d68a-…` → `2419d68a-…`; sin uuid usable, `ip-10-0-0-5`. */
    fun idDesde(direccion: String, host: String): String {
        val crudo = direccion.substringAfterLast(':').filter { it.isLetterOrDigit() || it == '-' }.take(64)
        return if (crudo.length >= 8) crudo else idDeHost(host)
    }

    fun idDeHost(host: String) = "ip-" + host.replace('.', '-')
}

/** Búsqueda real en el Wi-Fi de casa. */
object Descubrimiento {
    @Volatile private var unico: Buscador? = null

    /** Uno por proceso: lo comparten la API y la búsqueda diaria (así `buscando` es uno solo). */
    fun buscador(context: Context): Buscador = unico ?: synchronized(this) {
        unico ?: run {
            val ctx = context.applicationContext
            val almacen = AlmacenCamaras(ctx)
            val novedades = Novedades(Almacen(ctx))
            Buscador(almacen, { almacen.camaras }, { buscar(ctx) }, alNueva = { c ->
                val que = listOf(c.fabricante, c.modelo).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Una cámara" }
                novedades.anotar(
                    "camara_encontrada", "Encontré una cámara nueva", "$que en ${c.host}. Agregala desde Administrar la Central.",
                    soloAdmin = true, clave = "camara:${c.id}", silencioMs = 24 * 3_600_000,
                )
            }).also { unico = it }
        }
    }

    /** WS-Discovery y, además, el puerto 554 de la /24 del Wi-Fi (para cámaras sin ONVIF o que no contestan el Probe). */
    suspend fun buscar(ctx: Context): List<Hallazgo> = coroutineScope {
        val wifi = wifiDeCasa(ctx) ?: return@coroutineScope emptyList()
        val onvif = async { runCatching { wsDiscovery(ctx, wifi.second) }.getOrDefault(emptyList()) }
        val rtsp = async { runCatching { barrer554(wifi.first) }.getOrDefault(emptyList()) }
        val porOnvif = onvif.await()
        val hosts = porOnvif.map { it.host }.toSet()
        // Las que sólo abrieron el 554: un DESCRIBE sin credenciales (no se prueba ninguna contraseña) dice por el realm
        // del 401 si es Dahua/Imou.
        val soloRtsp = rtsp.await().filter { it !in hosts }.map { ip ->
            async {
                val tipo = runCatching { Rtsp.tipoPorRealm(Rtsp.describir(ip, 554, "/", timeoutMs = 2000)) }.getOrNull()
                Hallazgo(WsDiscovery.idDeHost(ip), ip, tipo = tipo)
            }
        }.awaitAll()
        porOnvif + soloRtsp
    }

    /** IPv4 propia en el Wi-Fi (o Ethernet) de casa y el nombre de esa interfaz. */
    private fun wifiDeCasa(ctx: Context): Pair<Inet4Address, String?>? {
        val red = Red.redDeCasa(ctx) ?: return null
        val lp = ctx.getSystemService(ConnectivityManager::class.java)?.getLinkProperties(red) ?: return null
        val ip = lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull() ?: return null
        return ip to lp.interfaceName
    }

    /**
     * Probe a 239.255.255.250:3702 por la interfaz del Wi-Fi y 3 segundos de respuestas. No se ata el socket a la
     * red Wi-Fi (con Tailscale activo Android lo prohíbe): se elige la interfaz de salida del multicast.
     */
    private suspend fun wsDiscovery(ctx: Context, interfaz: String?): List<Hallazgo> = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        val lock = (ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("central:camaras")
            .apply { setReferenceCounted(false) }
        val hallados = mutableListOf<Hallazgo>()
        try {
            lock.acquire()
            MulticastSocket(0).use { s ->
                interfaz?.let { n -> runCatching { NetworkInterface.getByName(n)?.let { s.networkInterface = it } } }
                s.timeToLive = 1
                s.soTimeout = 500
                val datos = WsDiscovery.probe().toByteArray(Charsets.UTF_8)
                val grupo = InetSocketAddress(InetAddress.getByName(WsDiscovery.GRUPO), WsDiscovery.PUERTO)
                repeat(2) { s.send(DatagramPacket(datos, datos.size, grupo)) }
                val hasta = System.currentTimeMillis() + 3000
                val buffer = ByteArray(65_535)
                while (System.currentTimeMillis() < hasta) {
                    val p = DatagramPacket(buffer, buffer.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    hallados += WsDiscovery.leer(String(p.data, 0, p.length, Charsets.UTF_8))
                }
            }
        } finally {
            runCatching { lock.release() }
        }
        hallados.distinctBy { it.id }
    }

    /** Conexión TCP al 554 de cada dirección de la /24, de a 16 por vez y con 400 ms de espera: unos 7 segundos. */
    private suspend fun barrer554(propia: Inet4Address): List<String> = withContext(Dispatchers.IO) {
        val b = propia.address
        val base = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}."
        val yo = propia.hostAddress
        val tanda = Semaphore(16)
        (1..254).map { "$base$it" }.filter { it != yo }.map { ip ->
            async {
                tanda.withPermit {
                    ip.takeIf {
                        runCatching { Socket().use { s -> s.connect(InetSocketAddress(ip, 554), 400) }; true }.getOrDefault(false)
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }
}

/** Una vez por día, con el celular quieto y Wi-Fi: busca cámaras nuevas. */
class BusquedaDiaria : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val empezo = Descubrimiento.buscador(this).iniciar { jobFinished(params, false) }
        return empezo
    }

    override fun onStopJob(params: JobParameters?) = false

    companion object {
        private const val ID = 4783

        fun programar(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, BusquedaDiaria::class.java))
                    .setPeriodic(24 * 3_600_000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresDeviceIdle(true)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
