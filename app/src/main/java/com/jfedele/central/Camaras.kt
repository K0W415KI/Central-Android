package com.jfedele.central

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Una cámara de la casa a la que la Central deja llegar desde afuera. Sólo direcciones de la red de casa: la Central
 * nunca reenvía hacia internet ni hacia equipos que no se hayan dado de alta acá.
 */
data class CamaraCentral(
    val id: String,
    val nombre: String,
    val host: String,
    val puertoRtsp: Int = 554,
    val puertoOnvif: Int = 80,
    /** Usuario y contraseña de la cámara (RTSP/ONVIF). Sólo se entregan a dispositivos vinculados. */
    val usuario: String = "",
    val contrasena: String = "",
    /** Marca, para saber las rutas RTSP: [THINGINO] (`/ch0`, `/ch1`) o [DAHUA] (también Imou: `/cam/realmonitor`). */
    val tipo: String = THINGINO,
) {
    /** Ruta RTSP del stream principal (alta) o del secundario (liviano), con la query si la tiene. */
    fun rutaRtsp(alta: Boolean): String = if (tipo == DAHUA) "/cam/realmonitor?channel=1&subtype=${if (alta) 0 else 1}"
        else if (alta) "/ch0" else "/ch1"

    /** Para guardar y para los dispositivos vinculados: con credenciales. */
    fun json(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("host", host)
        .put("puertoRtsp", puertoRtsp).put("puertoOnvif", puertoOnvif)
        .put("usuario", usuario).put("contrasena", contrasena).put("tipo", tipo)

    /** Para la administración (panel, WOL): la contraseña nunca sale, sólo si hay una. */
    fun jsonAdmin(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("host", host)
        .put("puertoRtsp", puertoRtsp).put("puertoOnvif", puertoOnvif)
        .put("usuario", usuario).put("tieneContrasena", contrasena.isNotEmpty()).put("tipo", tipo)

    companion object {
        private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
        /** Rutas de `/api/v1/admin/camaras/…` que no pueden ser el id de una cámara. */
        val RESERVADOS = setOf("encontradas", "buscar")
        const val THINGINO = "thingino"
        const val DAHUA = "dahua"
        val TIPOS = setOf(THINGINO, DAHUA)
        private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

        /** Sólo IPv4 privadas (10/8, 172.16/12, 192.168/16): nada que salga de casa. */
        fun ipDeCasa(ip: String): Boolean {
            val m = IPV4.matchEntire(ip.trim()) ?: return false
            val (a, b, c, d) = m.destructured.toList().map { it.toInt() }
            if (listOf(a, b, c, d).any { it > 255 }) return false
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }

        /** Alta o cambio desde la administración: contraseña vacía o ausente = conservar la de [previa]. */
        fun leer(o: JSONObject, previa: CamaraCentral? = null): Result<CamaraCentral> = runCatching {
            val id = o.optString("id").trim()
            require(ID.matches(id)) { "el id no es válido" }
            require(id !in RESERVADOS) { "«$id» está reservado: elegí otro id" }
            val nombre = o.optString("nombre").trim()
            require(nombre.isNotEmpty() && nombre.length <= 60) { "el nombre es obligatorio (hasta 60 letras)" }
            val host = o.optString("host").trim()
            require(ipDeCasa(host)) { "la IP tiene que ser de la red de casa (ej. 192.168.0.70)" }
            val rtsp = o.optInt("puertoRtsp", 554)
            val onvif = o.optInt("puertoOnvif", 80)
            require(rtsp in 1..65535 && onvif in 1..65535) { "los puertos van de 1 a 65535" }
            val tipo = if (o.has("tipo") && !o.isNull("tipo")) o.optString("tipo").trim().lowercase() else previa?.tipo ?: THINGINO
            require(tipo in TIPOS) { "el tipo tiene que ser thingino o dahua" }
            val usuario = (if (o.has("usuario")) o.optString("usuario").trim() else previa?.usuario.orEmpty())
                .ifEmpty { if (tipo == DAHUA) "admin" else "" }
            require(usuario.length <= 64) { "el usuario es demasiado largo" }
            val contrasena = o.optString("contrasena").takeIf { it.isNotEmpty() } ?: previa?.contrasena.orEmpty()
            require(contrasena.length <= 128) { "la contraseña es demasiado larga" }
            CamaraCentral(id, nombre, host, rtsp, onvif, usuario, contrasena, tipo)
        }

        fun listaDesdeJson(texto: String?): List<CamaraCentral> {
            val a = runCatching { JSONArray(texto ?: return emptyList()) }.getOrNull() ?: return emptyList()
            return (0 until a.length()).mapNotNull { leer(a.getJSONObject(it)).getOrNull() }
        }

        fun listaAJson(l: List<CamaraCentral>): String = JSONArray(l.map { it.json() }).toString()
    }
}

/** Dónde se guardan las cámaras: aparte de los equipos, en el almacenamiento protegido por dispositivo. */
interface GuardaCamaras {
    var camaras: List<CamaraCentral>
}

class AlmacenCamaras(context: Context) : GuardaCamaras, GuardaEncontradas {
    private val prefs = context.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("camaras", Context.MODE_PRIVATE)

    override var camaras: List<CamaraCentral>
        get() = CamaraCentral.listaDesdeJson(prefs.getString("camaras", null))
        set(v) { prefs.edit().putString("camaras", CamaraCentral.listaAJson(v)).apply() }

    override var encontradas: List<CamaraEncontrada>
        get() = CamaraEncontrada.listaDesdeJson(prefs.getString("encontradas", null))
        set(v) { prefs.edit().putString("encontradas", CamaraEncontrada.listaAJson(v)).apply() }

    override var ultimaBusqueda: Long
        get() = prefs.getLong("ultimaBusqueda", 0L)
        set(v) { prefs.edit().putLong("ultimaBusqueda", v).apply() }
}

/** Resultado de probar usuario y contraseña contra la cámara (GetDeviceInformation). */
enum class Verificacion { VALIDA, CREDENCIALES, SIN_RESPUESTA }

/** Respuesta cruda de la cámara al reenviar un pedido ONVIF. */
class RespuestaOnvif(val codigo: Int, val cuerpo: String)

/**
 * Rutas de cámaras de la API v1 (las atiende [Api] antes que las suyas):
 *  Con cualquier clave (cada persona, sólo las cámaras que le permiten sus permisos):
 *  - `GET  /api/v1/camaras`                          cámaras dadas de alta y puerto de la pasarela de video.
 *  - `POST /api/v1/camaras/{id}/onvif/{servicio}`    reenvía el sobre SOAP (PTZ) a la cámara y devuelve su respuesta.
 *  Sólo con la clave de administración:
 *  - `GET    /api/v1/admin/camaras`                  lista completa.
 *  - `POST   /api/v1/admin/camaras`                  alta o cambio por id: `{id, nombre, host, puertoRtsp?, puertoOnvif?, usuario?, contrasena?, tipo?}`.
 *  - `DELETE /api/v1/admin/camaras/{id}`             baja.
 *  - `GET    /api/v1/admin/camaras/encontradas`      búsqueda en la red: `{buscando, ultimaBusqueda, camaras}`.
 *  - `POST   /api/v1/admin/camaras/buscar`           arranca una búsqueda (202).
 *  - `POST   /api/v1/admin/camaras/encontradas/{id}/ignorar`  la saca de la lista de encontradas.
 * En el alta (o si cambian host, puerto ONVIF, usuario o contraseña) se prueban las credenciales con un
 * GetDeviceInformation: si la cámara las rechaza, 400 `{"error":"credenciales"}`; si no contesta, se guarda igual
 * (puede estar apagada) y la respuesta dice `verificada: false`.
 * Desde la 1.3.0 la Central guarda usuario y contraseña de cada cámara (alta única en el panel) y se los entrega sólo a
 * dispositivos vinculados (`GET /api/v1/camaras` con rol DISPOSITIVO). En la administración la contraseña nunca sale
 * (`tieneContrasena`), y vacía al editar significa «conservar la que estaba».
 */
class ApiCamaras(
    private val guarda: GuardaCamaras,
    private val puertoPasarela: () -> Int,
    /** Búsqueda de cámaras en la red (null: sin búsqueda). */
    private val buscador: Buscador? = null,
    private val verificar: suspend (CamaraCentral) -> Verificacion = ::verificarCredenciales,
    private val onvif: suspend (CamaraCentral, String, String) -> RespuestaOnvif = ::reenviarOnvif,
) {
    /** Null si la ruta no es de cámaras. */
    suspend fun atender(p: Peticion, seg: List<String>): Respuesta? {
        // seg = ["api","v1",...]
        val resto = seg.drop(2)
        if (resto.firstOrNull() == "camaras") return publica(p, resto.drop(1))
        if (resto.size >= 2 && resto[0] == "admin" && resto[1] == "camaras") {
            if (!p.administra) return Respuesta.error(403, "solo_administracion")
            return admin(p, resto.drop(2))
        }
        return null
    }

    private suspend fun publica(p: Peticion, seg: List<String>): Respuesta = when {
        seg.isEmpty() ->
            if (p.metodo != "GET") Respuesta.error(405, "metodo")
            else Respuesta(
                200,
                JSONObject().put("pasarela", puertoPasarela()).put("camaras", JSONArray(guarda.camaras.filter { p.permisos.camara(it.id) }.map {
                    // Sólo un dispositivo vinculado recibe la cámara completa (dirección y credenciales) para ir directo
                    // en casa; la clave vieja del QR sigue viendo sólo la lista.
                    if (p.rol == Rol.DISPOSITIVO) it.json() else JSONObject().put("id", it.id).put("nombre", it.nombre)
                })),
            )
        seg.size == 3 && seg[1] == "onvif" -> {
            val c = guarda.camaras.firstOrNull { it.id == seg[0] }
            when {
                p.metodo != "POST" -> Respuesta.error(405, "metodo")
                c == null -> Respuesta.error(404, "camara_desconocida")
                !p.permisos.camara(c.id) -> Respuesta(403, JSONObject().put("error", "sin_permiso").put("detalle", "no tenés permiso para esta cámara"))
                seg[2] !in SERVICIOS -> Respuesta.error(404, "servicio_desconocido")
                else -> runCatching { onvif(c, seg[2], p.cuerpo) }.fold(
                    { Respuesta(it.codigo, it.cuerpo.toByteArray(Charsets.UTF_8), SOAP) },
                    { Respuesta(502, JSONObject().put("error", "camara_sin_respuesta").put("detalle", it.message ?: "")) },
                )
            }
        }
        else -> Respuesta.error(404, "no_existe")
    }

    private fun encontradas(p: Peticion, seg: List<String>, b: Buscador): Respuesta? = when {
        seg == listOf("buscar") ->
            if (p.metodo != "POST") Respuesta.error(405, "metodo")
            else { b.iniciar(); Respuesta(202, JSONObject().put("buscando", true)) }
        seg == listOf("encontradas") ->
            if (p.metodo != "GET") Respuesta.error(405, "metodo") else Respuesta(200, b.estado())
        seg.size == 3 && seg[0] == "encontradas" && seg[2] == "ignorar" ->
            if (p.metodo != "POST") Respuesta.error(405, "metodo")
            else if (!b.ignorar(seg[1])) Respuesta.error(404, "camara_desconocida")
            else Respuesta(200, JSONObject().put("ignorada", true))
        else -> null
    }

    private suspend fun admin(p: Peticion, seg: List<String>): Respuesta = buscador?.let { encontradas(p, seg, it) } ?: when {
        seg.isEmpty() -> when (p.metodo) {
            "GET" -> Respuesta(200, JSONObject().put("camaras", JSONArray(guarda.camaras.map { it.jsonAdmin() })))
            "POST" -> {
                val o = p.json()
                val c = o?.let { j -> CamaraCentral.leer(j, guarda.camaras.firstOrNull { it.id == j.optString("id").trim() }) }
                when {
                    c == null -> Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", "el cuerpo no es JSON"))
                    c.isFailure -> Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", c.exceptionOrNull()?.message ?: ""))
                    else -> {
                        val nueva = c.getOrThrow()
                        val previa = guarda.camaras.firstOrNull { it.id == nueva.id }
                        val probar = nueva.usuario.isNotEmpty() && (previa == null || previa.host != nueva.host ||
                            previa.puertoOnvif != nueva.puertoOnvif || previa.usuario != nueva.usuario || previa.contrasena != nueva.contrasena)
                        val v = if (probar) runCatching { verificar(nueva) }.getOrDefault(Verificacion.SIN_RESPUESTA) else null
                        if (v == Verificacion.CREDENCIALES) {
                            Respuesta(400, JSONObject().put("error", "credenciales").put("detalle", "la cámara rechazó el usuario o la contraseña"))
                        } else {
                            guarda.camaras = if (previa != null) guarda.camaras.map { if (it.id == nueva.id) nueva else it } else guarda.camaras + nueva
                            Respuesta(if (previa != null) 200 else 201, nueva.jsonAdmin().apply { v?.let { put("verificada", it == Verificacion.VALIDA) } })
                        }
                    }
                }
            }
            else -> Respuesta.error(405, "metodo")
        }
        seg.size == 1 ->
            if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
            else if (guarda.camaras.none { it.id == seg[0] }) Respuesta.error(404, "camara_desconocida")
            else {
                guarda.camaras = guarda.camaras.filterNot { it.id == seg[0] }
                Respuesta(200, JSONObject().put("quitada", true))
            }
        else -> Respuesta.error(404, "no_existe")
    }

    companion object {
        /** Sólo los servicios que usa la app Cámaras (hora, perfiles y PTZ). */
        val SERVICIOS = setOf("device_service", "media_service", "ptz_service")
        const val SOAP = "application/soap+xml; charset=utf-8"

        private const val DEVICE = "http://www.onvif.org/ver10/device/wsdl"
        private const val WSSE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
        private const val WSU = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
        private const val DIGEST = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest"
        private const val B64 = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary"

        fun sobre(seguridad: String?, cuerpo: String): String =
            """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope">""" +
                (seguridad?.let { "<s:Header>$it</s:Header>" } ?: "") + "<s:Body>$cuerpo</s:Body></s:Envelope>"

        /** UsernameToken con PasswordDigest = Base64(SHA-1(nonce + creado + contraseña)), como pide ONVIF. */
        fun seguridad(usuario: String, contrasena: String, nonce: ByteArray, creadoMs: Long): String {
            val creado = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(creadoMs))
            val sha = java.security.MessageDigest.getInstance("SHA-1")
            sha.update(nonce); sha.update(creado.toByteArray(Charsets.UTF_8)); sha.update(contrasena.toByteArray(Charsets.UTF_8))
            val b64 = java.util.Base64.getEncoder()
            return """<Security s:mustUnderstand="1" xmlns="$WSSE"><UsernameToken>""" +
                "<Username>${escapar(usuario)}</Username>" +
                """<Password Type="$DIGEST">${b64.encodeToString(sha.digest())}</Password>""" +
                """<Nonce EncodingType="$B64">${b64.encodeToString(nonce)}</Nonce>""" +
                """<Created xmlns="$WSU">$creado</Created></UsernameToken></Security>"""
        }

        private fun escapar(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")

        /** Hora UTC de un GetSystemDateAndTimeResponse, en milisegundos (null si no la trae). */
        fun leerHoraUtc(xml: String): Long? {
            val utc = Regex("""<(?:[\w.-]+:)?UTCDateTime>(.*?)</(?:[\w.-]+:)?UTCDateTime>""", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.get(1) ?: return null
            fun campo(n: String) = Regex("""<(?:[\w.-]+:)?$n>\s*(\d+)\s*<""").find(utc)?.groupValues?.get(1)?.toIntOrNull()
            return runCatching {
                java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                    clear()
                    set(campo("Year")!!, campo("Month")!! - 1, campo("Day")!!, campo("Hour")!!, campo("Minute")!!, campo("Second")!!)
                }.timeInMillis
            }.getOrNull()
        }

        fun esErrorDeAutenticacion(codigo: Int, xml: String): Boolean = codigo == 401 ||
            xml.contains("NotAuthorized") || xml.contains("FailedAuthentication") || xml.contains("InvalidSecurity")

        /**
         * Prueba usuario y contraseña: hora de la cámara (sin credenciales, para firmar con su reloj) y después un
         * GetDeviceInformation firmado, que en Thingino exige autenticación.
         */
        suspend fun verificarCredenciales(c: CamaraCentral): Verificacion {
            val hora = runCatching { reenviarOnvif(c, "device_service", sobre(null, "<GetSystemDateAndTime xmlns=\"$DEVICE\"/>")) }
                .getOrNull()
            if (hora == null || hora.codigo !in 200..299 || !hora.cuerpo.contains("GetSystemDateAndTimeResponse")) {
                // Sin ONVIF (las Dahua/Imou suelen venir con ONVIF apagado): se prueba con el RTSP liviano.
                return verificarPorRtsp(c)
            }
            val desfase = leerHoraUtc(hora.cuerpo)?.let { it - System.currentTimeMillis() } ?: 0L
            val nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            val firmado = sobre(seguridad(c.usuario, c.contrasena, nonce, System.currentTimeMillis() + desfase),
                "<GetDeviceInformation xmlns=\"$DEVICE\"/>")
            val r = runCatching { reenviarOnvif(c, "device_service", firmado) }.getOrElse { return Verificacion.SIN_RESPUESTA }
            return when {
                esErrorDeAutenticacion(r.codigo, r.cuerpo) -> Verificacion.CREDENCIALES
                r.codigo in 200..299 && r.cuerpo.contains("GetDeviceInformationResponse") -> Verificacion.VALIDA
                else -> Verificacion.SIN_RESPUESTA
            }
        }

        /** DESCRIBE con Digest al stream liviano: 2xx = valen, 401 = no valen. Una sola prueba. */
        suspend fun verificarPorRtsp(
            c: CamaraCentral,
            describir: suspend (CamaraCentral) -> Rtsp.Respuesta = { Rtsp.describir(it.host, it.puertoRtsp, it.rutaRtsp(false), it.usuario, it.contrasena) },
        ): Verificacion {
            val r = runCatching { describir(c) }.getOrElse { return Verificacion.SIN_RESPUESTA }
            return when (r.codigo) {
                in 200..299 -> Verificacion.VALIDA
                401, 403 -> Verificacion.CREDENCIALES
                else -> Verificacion.SIN_RESPUESTA
            }
        }

        /** Reenvío real, por la red de casa (sin atarse al Wi-Fi: con Tailscale activo Android no lo permite). */
        suspend fun reenviarOnvif(c: CamaraCentral, servicio: String, sobre: String): RespuestaOnvif = withContext(Dispatchers.IO) {
            val con = URL("http://${c.host}:${c.puertoOnvif}/onvif/$servicio").openConnection() as HttpURLConnection
            try {
                con.connectTimeout = 3000
                con.readTimeout = 6000
                con.requestMethod = "POST"
                con.doOutput = true
                con.setRequestProperty("Content-Type", SOAP)
                con.outputStream.use { it.write(sobre.toByteArray(Charsets.UTF_8)) }
                val codigo = con.responseCode
                val texto = (if (codigo in 200..299) con.inputStream else con.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (texto.length > 256 * 1024) throw IOException("respuesta demasiado grande")
                RespuestaOnvif(codigo, texto)
            } finally {
                con.disconnect()
            }
        }
    }
}
