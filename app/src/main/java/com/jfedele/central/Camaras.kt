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
) {
    /** Para guardar y para los dispositivos vinculados: con credenciales. */
    fun json(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("host", host)
        .put("puertoRtsp", puertoRtsp).put("puertoOnvif", puertoOnvif)
        .put("usuario", usuario).put("contrasena", contrasena)

    /** Para la administración (panel, WOL): la contraseña nunca sale, sólo si hay una. */
    fun jsonAdmin(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("host", host)
        .put("puertoRtsp", puertoRtsp).put("puertoOnvif", puertoOnvif)
        .put("usuario", usuario).put("tieneContrasena", contrasena.isNotEmpty())

    companion object {
        private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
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
            val nombre = o.optString("nombre").trim()
            require(nombre.isNotEmpty() && nombre.length <= 60) { "el nombre es obligatorio (hasta 60 letras)" }
            val host = o.optString("host").trim()
            require(ipDeCasa(host)) { "la IP tiene que ser de la red de casa (ej. 192.168.0.70)" }
            val rtsp = o.optInt("puertoRtsp", 554)
            val onvif = o.optInt("puertoOnvif", 80)
            require(rtsp in 1..65535 && onvif in 1..65535) { "los puertos van de 1 a 65535" }
            val usuario = if (o.has("usuario")) o.optString("usuario").trim() else previa?.usuario.orEmpty()
            require(usuario.length <= 64) { "el usuario es demasiado largo" }
            val contrasena = o.optString("contrasena").takeIf { it.isNotEmpty() } ?: previa?.contrasena.orEmpty()
            require(contrasena.length <= 128) { "la contraseña es demasiado larga" }
            CamaraCentral(id, nombre, host, rtsp, onvif, usuario, contrasena)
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

class AlmacenCamaras(context: Context) : GuardaCamaras {
    private val prefs = context.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("camaras", Context.MODE_PRIVATE)

    override var camaras: List<CamaraCentral>
        get() = CamaraCentral.listaDesdeJson(prefs.getString("camaras", null))
        set(v) { prefs.edit().putString("camaras", CamaraCentral.listaAJson(v)).apply() }
}

/** Respuesta cruda de la cámara al reenviar un pedido ONVIF. */
class RespuestaOnvif(val codigo: Int, val cuerpo: String)

/**
 * Rutas de cámaras de la API v1 (las atiende [Api] antes que las suyas):
 *  Con cualquier clave:
 *  - `GET  /api/v1/camaras`                          cámaras dadas de alta y puerto de la pasarela de video.
 *  - `POST /api/v1/camaras/{id}/onvif/{servicio}`    reenvía el sobre SOAP (PTZ) a la cámara y devuelve su respuesta.
 *  Sólo con la clave de administración:
 *  - `GET    /api/v1/admin/camaras`                  lista completa.
 *  - `POST   /api/v1/admin/camaras`                  alta o cambio por id: `{id, nombre, host, puertoRtsp?, puertoOnvif?}`.
 *  - `DELETE /api/v1/admin/camaras/{id}`             baja.
 * Desde la 1.3.0 la Central guarda usuario y contraseña de cada cámara (alta única en el panel) y se los entrega sólo a
 * dispositivos vinculados (`GET /api/v1/camaras` con rol DISPOSITIVO). En la administración la contraseña nunca sale
 * (`tieneContrasena`), y vacía al editar significa «conservar la que estaba».
 */
class ApiCamaras(
    private val guarda: GuardaCamaras,
    private val puertoPasarela: () -> Int,
    private val onvif: suspend (CamaraCentral, String, String) -> RespuestaOnvif = ::reenviarOnvif,
) {
    /** Null si la ruta no es de cámaras. */
    suspend fun atender(p: Peticion, seg: List<String>): Respuesta? {
        // seg = ["api","v1",...]
        val resto = seg.drop(2)
        if (resto.firstOrNull() == "camaras") return publica(p, resto.drop(1))
        if (resto.size >= 2 && resto[0] == "admin" && resto[1] == "camaras") {
            if (!p.rol.administra) return Respuesta.error(403, "solo_administracion")
            return admin(p, resto.drop(2))
        }
        return null
    }

    private suspend fun publica(p: Peticion, seg: List<String>): Respuesta = when {
        seg.isEmpty() ->
            if (p.metodo != "GET") Respuesta.error(405, "metodo")
            else Respuesta(
                200,
                JSONObject().put("pasarela", puertoPasarela()).put("camaras", JSONArray(guarda.camaras.map {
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
                seg[2] !in SERVICIOS -> Respuesta.error(404, "servicio_desconocido")
                else -> runCatching { onvif(c, seg[2], p.cuerpo) }.fold(
                    { Respuesta(it.codigo, it.cuerpo.toByteArray(Charsets.UTF_8), SOAP) },
                    { Respuesta(502, JSONObject().put("error", "camara_sin_respuesta").put("detalle", it.message ?: "")) },
                )
            }
        }
        else -> Respuesta.error(404, "no_existe")
    }

    private fun admin(p: Peticion, seg: List<String>): Respuesta = when {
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
                        val existia = guarda.camaras.any { it.id == nueva.id }
                        guarda.camaras = if (existia) guarda.camaras.map { if (it.id == nueva.id) nueva else it } else guarda.camaras + nueva
                        Respuesta(if (existia) 200 else 201, nueva.jsonAdmin())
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
