package com.jfedele.central

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/** Lo que la API necesita de la red de casa (separado para poder probarla sin red). */
interface Acciones {
    suspend fun encender(e: Equipo)
    suspend fun responde(e: Equipo): Boolean
    suspend fun monitor(link: MonitorLink): ResultadoMonitor
}

/** Datos guardados y estado de la Central (separado para poder probar la API sin Android). */
interface Datos {
    var equipos: List<Equipo>
    /** Versión, direcciones, batería del celular y últimos accesos. */
    fun info(): JSONObject
    /** Enlace `wolcentral://` para vincular celulares. */
    fun enlaceCelulares(): String
    /** Genera una clave nueva para los celulares y devuelve el enlace nuevo. */
    fun cambiarClaveCelulares(): String
    fun qrPng(texto: String): ByteArray
}

/**
 * API v1 de la Central. Con cualquiera de las dos claves (celular o administración):
 *  - `GET  /api/v1/central`                  nombre, versión y cantidad de equipos.
 *  - `GET  /api/v1/equipos`                  lista con `encendida` (true/false, o null si no hay cómo saberlo).
 *  - `GET  /api/v1/equipos/{id}`             lo mismo para uno, más `estado` del Monitor (o `problema`).
 *  - `POST /api/v1/equipos/{id}/encender`    manda el magic packet por el Wi-Fi de casa.
 * Sólo con la clave de administración (panel web):
 *  - `GET    /api/v1/admin/central`          estado del celular: direcciones, batería, accesos.
 *  - `GET    /api/v1/admin/equipos`          equipos con su configuración (sin la clave del Monitor).
 *  - `POST   /api/v1/admin/equipos`          alta: `{nombre, mac, ip?, puerto?}` o `{enlace: "wolmon://…"}`.
 *  - `PUT    /api/v1/admin/equipos/{id}`     cambios: `{nombre, mac, ip?, puerto?}`.
 *  - `DELETE /api/v1/admin/equipos/{id}`     baja.
 *  - `GET    /api/v1/admin/vinculo`          enlace para vincular celulares (`/api/v1/admin/vinculo.png`: su QR).
 *  - `POST   /api/v1/admin/vinculo/clave`    clave nueva para los celulares (los vinculados dejan de entrar).
 */
class Api(
    private val datos: Datos,
    private val acciones: Acciones,
    private val version: String,
) {
    suspend fun atender(p: Peticion): Respuesta {
        val seg = p.ruta.trim('/').split('/')
        if (seg.size < 3 || seg[0] != "api" || seg[1] != "v1") return Respuesta.error(404, "no_existe")
        if (seg[2] == "admin") {
            if (p.rol != Rol.ADMIN) return Respuesta.error(403, "solo_administracion")
            return admin(p, seg.drop(3))
        }
        return when {
            seg.size == 3 && seg[2] == "central" -> soloGet(p) {
                Respuesta(200, JSONObject().put("nombre", "Central").put("version", version).put("equipos", datos.equipos.size))
            }
            seg.size == 3 && seg[2] == "equipos" -> soloGet(p) {
                val lista = coroutineScope { datos.equipos.map { async { detalle(it, conEstado = false) } }.awaitAll() }
                Respuesta(200, JSONObject().put("equipos", JSONArray(lista)))
            }
            seg.size == 4 && seg[2] == "equipos" -> soloGet(p) {
                val e = buscar(seg[3]) ?: return@soloGet Respuesta.error(404, "equipo_desconocido")
                Respuesta(200, detalle(e, conEstado = true))
            }
            seg.size == 5 && seg[2] == "equipos" && seg[4] == "encender" -> {
                if (p.metodo != "POST") return Respuesta.error(405, "metodo")
                val e = buscar(seg[3]) ?: return Respuesta.error(404, "equipo_desconocido")
                runCatching { acciones.encender(e) }.fold(
                    { Respuesta(202, JSONObject().put("enviado", true)) },
                    { Respuesta(500, JSONObject().put("error", "no_se_pudo_enviar").put("detalle", it.message ?: "")) },
                )
            }
            else -> Respuesta.error(404, "no_existe")
        }
    }

    private fun admin(p: Peticion, seg: List<String>): Respuesta = when {
        seg == listOf("central") -> soloGet(p) { Respuesta(200, datos.info()) }
        seg == listOf("equipos") -> when (p.metodo) {
            "GET" -> Respuesta(200, JSONObject().put("equipos", JSONArray(datos.equipos.map { configuracion(it) })))
            "POST" -> alta(p.json())
            else -> Respuesta.error(405, "metodo")
        }
        seg.size == 2 && seg[0] == "equipos" -> {
            val e = buscar(seg[1])
            when {
                e == null -> Respuesta.error(404, "equipo_desconocido")
                p.metodo == "PUT" -> cambio(e, p.json())
                p.metodo == "DELETE" -> {
                    datos.equipos = datos.equipos.filterNot { it.id == e.id }
                    Respuesta(200, JSONObject().put("quitado", true))
                }
                else -> Respuesta.error(405, "metodo")
            }
        }
        seg == listOf("vinculo") -> soloGet(p) { Respuesta(200, JSONObject().put("enlace", datos.enlaceCelulares())) }
        seg == listOf("vinculo.png") -> soloGet(p) { Respuesta(200, datos.qrPng(datos.enlaceCelulares()), "image/png") }
        seg == listOf("vinculo", "clave") ->
            if (p.metodo != "POST") Respuesta.error(405, "metodo")
            else Respuesta(200, JSONObject().put("enlace", datos.cambiarClaveCelulares()))
        else -> Respuesta.error(404, "no_existe")
    }

    private fun alta(o: JSONObject?): Respuesta {
        if (o == null) return invalido("el cuerpo no es JSON")
        val nuevo = if (o.has("enlace")) {
            val v = VinculoMonitor.parse(o.optString("enlace")) ?: return invalido("el enlace no es del Monitor del sistema")
            v.comoEquipo() ?: return invalido("el enlace del Monitor no trae la MAC: cargala a mano")
        } else {
            leer(o, Equipo(nombre = "", mac = "")).getOrElse { return invalido(it.message ?: "") }
        }
        val previo = datos.equipos.firstOrNull { Red.normalizarMac(it.mac) == nuevo.mac }
        val guardado = if (previo != null) nuevo.copy(id = previo.id) else nuevo
        datos.equipos = if (previo != null) datos.equipos.map { if (it.id == previo.id) guardado else it } else datos.equipos + guardado
        return Respuesta(if (previo != null) 200 else 201, configuracion(guardado))
    }

    private fun cambio(e: Equipo, o: JSONObject?): Respuesta {
        if (o == null) return invalido("el cuerpo no es JSON")
        val nuevo = leer(o, e).getOrElse { return invalido(it.message ?: "") }
        if (datos.equipos.any { it.id != e.id && Red.normalizarMac(it.mac) == nuevo.mac }) return invalido("ya hay otro equipo con esa MAC")
        datos.equipos = datos.equipos.map { if (it.id == e.id) nuevo else it }
        return Respuesta(200, configuracion(nuevo))
    }

    /** Valida los campos editables. El vínculo con el Monitor se conserva (sólo se cambia escaneando su código). */
    private fun leer(o: JSONObject, base: Equipo): Result<Equipo> = runCatching {
        val nombre = o.optString("nombre").trim()
        require(nombre.isNotEmpty() && nombre.length <= 60) { "el nombre es obligatorio (hasta 60 letras)" }
        val mac = o.optString("mac").trim()
        require(Red.macValida(mac)) { "la MAC no es válida (ej. 94:DE:80:6B:62:9D)" }
        val ip = o.optString("ip").trim()
        require(ip.isEmpty() || IP.matches(ip)) { "la IP no es válida" }
        val puerto = if (o.has("puerto") && !o.isNull("puerto")) o.optInt("puerto", -1) else base.puerto
        require(puerto in 1..65535) { "el puerto va de 1 a 65535" }
        base.copy(nombre = nombre, mac = Red.normalizarMac(mac), ip = ip, puerto = puerto)
    }

    private fun invalido(detalle: String) =
        Respuesta(400, JSONObject().put("error", "datos_invalidos").put("detalle", detalle))

    /** Configuración de un equipo para el panel. La clave del Monitor no sale nunca. */
    private fun configuracion(e: Equipo) = JSONObject()
        .put("id", e.id).put("nombre", e.nombre).put("mac", e.mac).put("ip", e.ip).put("puerto", e.puerto)
        .put("monitor", e.monitor?.let { JSONObject().put("direcciones", JSONArray(it.hosts)).put("puerto", it.port) } ?: JSONObject.NULL)

    private inline fun soloGet(p: Peticion, f: () -> Respuesta): Respuesta =
        if (p.metodo == "GET") f() else Respuesta.error(405, "metodo")

    private fun buscar(id: String) = datos.equipos.firstOrNull { it.id == id }

    /**
     * Si tiene Monitor, su respuesta decide (si contesta, aunque sea con 401, la PC está prendida).
     * Si no contesta o no tiene Monitor, se prueba el puerto TCP; sin IP no hay cómo saberlo (null).
     */
    private suspend fun detalle(e: Equipo, conEstado: Boolean): JSONObject {
        val o = JSONObject().put("id", e.id).put("nombre", e.nombre).put("mac", e.mac).put("monitor", e.monitor != null)
        var encendida: Boolean? = null
        e.monitor?.let { link ->
            when (val r = acciones.monitor(link)) {
                is ResultadoMonitor.Ok -> { encendida = true; if (conEstado) o.put("estado", r.json) }
                ResultadoMonitor.Clave -> { encendida = true; if (conEstado) o.put("problema", "clave_monitor") }
                is ResultadoMonitor.SinRespuesta -> if (conEstado) o.put("problema", "sin_respuesta").put("detalle", r.motivo)
            }
        }
        if (encendida != true && e.ip.isNotBlank()) encendida = acciones.responde(e)
        else if (encendida == null && e.monitor != null) encendida = false
        o.put("encendida", encendida ?: JSONObject.NULL)
        return o
    }

    companion object {
        /** IPv4 o nombre de equipo simple; nada que pueda romper una URL. */
        private val IP = Regex("^[A-Za-z0-9.-]{1,253}$")
    }
}
