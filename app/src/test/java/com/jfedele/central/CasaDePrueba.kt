package com.jfedele.central

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

/**
 * Una Central de verdad para pruebas de punta a punta: [Servidor] + [Api] + [Grupo] + [Pasarela] + [ApiCamaras],
 * escuchando en localhost, con los datos en memoria (como `ApiTest`) y la autenticación armada igual que en
 * `CentralService` ([Credenciales]: clave de administración del QR, claves de dispositivos y sesiones del panel que se
 * cortan al quitar el rol; la clave fija de celulares del QR no vale desde la 1.7).
 *
 * Hay dos puertos de la API sobre los mismos datos: [puertoCasa] trata cada pedido como si llegara por el Wi-Fi de casa
 * (192.168.0.77) y [puertoTailscale] como si llegara por Tailscale (100.101.1.2). Así se prueban `/vincular` y la
 * presencia sin tocar el código de la Central: sólo se reemplaza la IP de la [Peticion] antes de dársela a la [Api].
 */
class CasaDePrueba(
    grupoJson: String? = null,
    dispositivosViejos: String? = null,
    val reloj: Reloj = Reloj(),
    iteraciones: Int = 1_000,
    equipos: List<Equipo> = EQUIPOS,
    camaras: List<CamaraCentral>? = null,
    puertos: IntArray = intArrayOf(0, 0, 0),
    /** Archivos del panel web (para manejarlo con un navegador), o null. */
    private val panel: java.io.File? = null,
    /** Direcciones y puerto que la Central dice tener (en `/unirse`, `/vincular` y el enlace de las invitaciones). */
    private val direcciones: List<String> = listOf("192.168.0.10", "100.64.0.10"),
    private val puertoAnunciado: Int? = null,
    /** Cada credencial que llega y con qué rol se la reconoció (null: no sirvió). */
    private val alAutenticar: (String, Rol?) -> Unit = { _, _ -> },
    /** `Host` aceptados (el de la Central; para un emulador, que llega como `10.0.2.2`, hay que sumarlo). */
    private val hostPermitido: (String) -> Boolean = { Red.hostPermitido(it) },
) {
    class Reloj(@Volatile var ahora: Long = 1_700_000_000_000L) { fun avanzar(ms: Long) { ahora += ms } }

    val claveQr = "clave-del-qr-0123456789abcdefghij"
    val claveAdmin = "clave-admin-del-qr-0123456789abcdef"

    /** «Cámara» de prueba: contesta `ECO <línea>` a cada línea. */
    private val camara = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).also { s ->
        thread(isDaemon = true) {
            while (true) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        c.use {
                            val r = BufferedReader(InputStreamReader(it.getInputStream()))
                            while (true) {
                                val l = r.readLine() ?: break
                                it.getOutputStream().write("ECO $l\n".toByteArray()); it.getOutputStream().flush()
                            }
                        }
                    }
                }
            }
        }
    }

    val encendidos = mutableListOf<String>()
    val onvif = mutableListOf<String>()

    val guardaGrupo = object : GuardaGrupo {
        override var grupo: String? = grupoJson
        override var dispositivos: String? = dispositivosViejos
        override var grupoIlegible: String? = null
    }
    val guardaCuenta = object : GuardaCuenta {
        override var usuario: String? = null
        override var contrasena: String? = null
        override var sesiones: String? = null
    }
    val guardaCamaras = object : GuardaCamaras {
        override var camaras: List<CamaraCentral> = camaras ?: listOf(
            CamaraCentral("frente", "Frente", "127.0.0.1", puertoRtsp = camara.localPort, usuario = "admin", contrasena = "clave-camara-frente"),
            CamaraCentral("patio", "Patio", "127.0.0.1", puertoRtsp = camara.localPort, usuario = "admin", contrasena = "clave-camara-patio"),
        )
    }

    val datos: Datos = object : Datos {
        override var equipos: List<Equipo> = equipos
        // Lo mismo que lee el panel web de la Central real (así se lo puede manejar con un navegador).
        override fun info() = JSONObject().put("nombre", "Central de prueba").put("android", "14").put("version", "prueba")
            .put("puerto", puertoAnunciado ?: 47812).put("direcciones", JSONArray(direcciones)).put("activaDesde", reloj.ahora)
            .put("accesos", JSONArray())
        override fun enlaceCelulares() = "wolcentral://vincular?v=1&n=Central&h=100.64.0.10&p=47812&k=$claveQr"
        override fun cambiarClaveCelulares() = enlaceCelulares()
        override fun qrPng(texto: String) = byteArrayOf(1, 2, 3)
        override val cuenta = Cuenta(guardaCuenta, reloj = { reloj.ahora }, iteraciones = iteraciones)
        override fun actualizacion() = JSONObject().put("actual", "1.7.0").put("automatica", true).put("disponible", JSONObject.NULL)
        override suspend fun buscarActualizacion() = actualizacion()
        override fun instalarActualizacion() {}
        override fun actualizarSola(si: Boolean) {}
        override val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null }, reloj = { reloj.ahora })
        override val grupo = Grupo(guardaGrupo, reloj = { reloj.ahora }, novedades = novedades, iteraciones = iteraciones)
        override fun datosCentral() = JSONObject().put("nombre", "Casa de Mamá & Papá")
            .put("hosts", JSONArray(direcciones)).put("puerto", puertoAnunciado ?: 47812).put("pasarela", pasarela.puertoReal ?: 0)
    }

    private val acciones = object : Acciones {
        override suspend fun encender(e: Equipo) { synchronized(encendidos) { encendidos += e.id } }
        override suspend fun responde(e: Equipo) = true
        override suspend fun monitor(link: MonitorLink) = ResultadoMonitor.Ok(JSONObject().put("equipo", "PC").put("cpu", 12), "192.168.0.50")
    }

    val api = Api(
        datos, acciones, "1.7.0",
        camaras = ApiCamaras(guardaCamaras, { pasarela.puertoReal ?: 0 }, null,
            verificar = { Verificacion.VALIDA }, onvif = { c, s, _ -> synchronized(onvif) { onvif += "${c.id}/$s" }; RespuestaOnvif(200, "<ok/>") }),
    )

    // ---- igual que CentralService.iniciarServidor: la misma composición de credenciales (ver Credenciales).
    // [claveQr] es la clave fija de celulares del QR: desde la 1.7 la Central no la acepta (sirve para probarlo).
    private val credenciales = Credenciales({ claveAdmin }, datos.grupo, datos.cuenta)
    private val autenticar: (String) -> Rol? = { c -> credenciales.api(c).also { alAutenticar(c, it) } }

    /** El reloj del servidor (bloqueo por IP) va aparte: se lo puede adelantar sin tocar el de los datos. */
    val relojServidor = Reloj()

    private fun Peticion.desde(ip: InetAddress) = Peticion(metodo, ruta, ip, rol, cuerpo, credencial, cabeceras, acceso)

    private fun servidor(puerto: Int, ip: InetAddress) = Servidor(
        puerto, autenticar, { p -> api.atender(p.desde(ip)) },
        publico = { p -> (if (p.metodo == "GET") archivoPanel(p.ruta) else null) ?: api.publico(p.desde(ip)) },
        reloj = { relojServidor.ahora },
        hostPermitido = hostPermitido,
    ).also { it.iniciar() }

    private fun archivoPanel(ruta: String): Respuesta? {
        val dir = panel ?: return null
        val (archivo, tipo) = when (ruta) {
            "/", "/index.html" -> "index.html" to "text/html; charset=utf-8"
            "/panel.css" -> "panel.css" to "text/css; charset=utf-8"
            "/panel.js" -> "panel.js" to "text/javascript; charset=utf-8"
            else -> return null
        }
        return Respuesta(200, java.io.File(dir, archivo).readBytes(), tipo)
    }

    val pasarela = Pasarela(puertos[2], credenciales::pasarela, { guardaCamaras.camaras }, puedeVer = credenciales::puedeVer).also { it.iniciar() }
    private val casa = servidor(puertos[0], InetAddress.getByName("192.168.0.77"))
    private val tailscale = servidor(puertos[1], InetAddress.getByName("100.101.1.2"))
    val puertoCasa: Int get() = casa.puertoReal!!
    val puertoTailscale: Int get() = tailscale.puertoReal!!

    fun cerrar() {
        casa.detener(); tailscale.detener(); pasarela.detener(); runCatching { camara.close() }
    }

    // ---------------------------------------------------------------- cliente HTTP

    class R(val codigo: Int, val texto: String) {
        val json: JSONObject get() = runCatching { JSONObject(texto) }.getOrDefault(JSONObject())
        val error: String get() = json.optString("error")
        override fun toString() = "$codigo $texto"
    }

    /** Todas las respuestas que vio esta casa (para buscar hashes o claves que no deberían salir). */
    val vistas = java.util.Collections.synchronizedList(mutableListOf<String>())

    fun pedir(
        metodo: String, ruta: String, clave: String? = null, cuerpo: String? = null,
        porTailscale: Boolean = true, app: String? = null, cabeceras: Map<String, String> = emptyMap(),
    ): R {
        val puerto = if (porTailscale) puertoTailscale else puertoCasa
        val c = URL("http://127.0.0.1:$puerto$ruta").openConnection() as HttpURLConnection
        c.requestMethod = metodo
        c.connectTimeout = 5000; c.readTimeout = 20_000
        clave?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        app?.let { c.setRequestProperty("X-Central-App", it) }
        cabeceras.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (cuerpo != null) {
            val b = cuerpo.toByteArray()
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(b) }
        } else if (metodo == "POST" || metodo == "PUT") {
            c.doOutput = true; c.outputStream.close()
        }
        val codigo = c.responseCode
        val texto = (if (codigo < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        c.disconnect()
        vistas += texto
        return R(codigo, texto)
    }

    /** Un pedido armado a mano (para cabeceras que HttpURLConnection no deja mandar, como `Origin` o `Host`). */
    fun crudo(metodo: String, ruta: String, cuerpo: String?, cabeceras: Map<String, String>, porTailscale: Boolean = true, host: String? = null): String {
        val puerto = if (porTailscale) puertoTailscale else puertoCasa
        Socket("127.0.0.1", puerto).use { s ->
            s.soTimeout = 10_000
            val b = cuerpo?.toByteArray() ?: ByteArray(0)
            val cab = buildString {
                append("$metodo $ruta HTTP/1.1\r\nHost: ${host ?: "127.0.0.1:$puerto"}\r\nContent-Length: ${b.size}\r\n")
                cabeceras.forEach { (k, v) -> append("$k: $v\r\n") }
                append("\r\n")
            }
            s.getOutputStream().write(cab.toByteArray() + b); s.getOutputStream().flush()
            return s.getInputStream().readBytes().toString(Charsets.UTF_8).also { vistas += it }
        }
    }

    /** Lo que manda la app para unirse, entrar, vincular o recuperar (sin clave, con `X-Central-App: wol`). */
    fun deApp(ruta: String, cuerpo: JSONObject, porTailscale: Boolean = true): R =
        pedir("POST", ruta, cuerpo = cuerpo.toString(), porTailscale = porTailscale, app = "wol")

    /** Primer celular de la casa vacía (por Tailscale): administra. Devuelve (clave, claveAvisos, idPersona). */
    fun primerAdmin(usuario: String = "juan", contrasena: String = "una-clave-larga-1"): Triple<String, String, String> {
        val r = deApp("/api/v1/vincular", JSONObject().put("dispositivo", "Pixel 7").put("usuario", usuario).put("contrasena", contrasena))
        check(r.codigo == 201) { "vincular: $r" }
        relojServidor.avanzar(61_000)
        return Triple(r.json.getString("clave"), r.json.getString("claveAvisos"), r.json.getJSONObject("persona").getString("id"))
    }

    /** Invita (con la clave de un administrador) y devuelve el código. */
    fun invitar(claveAdmin: String, nombre: String, admin: Boolean = false, permisos: JSONObject? = null, horas: Int = 48): String {
        val o = JSONObject().put("nombre", nombre).put("admin", admin).put("venceHoras", horas)
        permisos?.let { o.put("permisos", it) }
        val r = pedir("POST", "/api/v1/grupo/invitaciones", claveAdmin, o.toString())
        check(r.codigo == 201) { "invitar: $r" }
        return r.json.getString("codigo")
    }

    /** Se une con el código. Devuelve la respuesta (201 con las claves). */
    fun unirse(codigo: String, usuario: String, contrasena: String = "otra-clave-larga-2", modelo: String = "Galaxy A14"): R =
        deApp("/api/v1/unirse", JSONObject().put("codigo", codigo).put("usuario", usuario).put("contrasena", contrasena).put("dispositivo", modelo))
            .also { relojServidor.avanzar(61_000) }

    /** Una línea de la pasarela de video: lo que contesta la Central (`OK` o `ERROR …`) y, si es OK, el eco de la cámara. */
    fun video(camara: String, clave: String): String {
        Socket("127.0.0.1", pasarela.puertoReal!!).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write("CAMARA/1 $camara $clave\r\n".toByteArray()); s.getOutputStream().flush()
            val r = BufferedReader(InputStreamReader(s.getInputStream()))
            val primera = r.readLine() ?: return "(cerrada)"
            if (primera != "OK") return primera
            s.getOutputStream().write("DESCRIBE rtsp://x\n".toByteArray()); s.getOutputStream().flush()
            return "OK " + (r.readLine() ?: "")
        }
    }

    companion object {
        val EQUIPOS = listOf(
            Equipo(id = "pc", nombre = "PC escritorio", mac = "02:1A:2B:3C:4D:5E", ip = "192.168.0.50",
                monitor = MonitorLink(listOf("192.168.0.50"), 47811, "clave-del-monitor-123456")),
            Equipo(id = "nb", nombre = "Notebook", mac = "A4:BB:6D:12:90:EE", ip = "192.168.0.20"),
        )
    }
}
