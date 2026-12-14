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

/**
 * API v1 de la Central (todo con `Authorization: Bearer <clave>`):
 *  - `GET  /api/v1/central`                  nombre, versión y cantidad de equipos.
 *  - `GET  /api/v1/equipos`                  lista con `encendida` (true/false, o null si no hay cómo saberlo).
 *  - `GET  /api/v1/equipos/{id}`             lo mismo para uno, más `estado` del Monitor (o `problema`).
 *  - `POST /api/v1/equipos/{id}/encender`    manda el magic packet por el Wi-Fi de casa.
 */
class Api(
    private val equipos: () -> List<Equipo>,
    private val acciones: Acciones,
    private val version: String,
) {
    suspend fun atender(p: Peticion): Respuesta {
        val seg = p.ruta.trim('/').split('/')
        if (seg.size < 3 || seg[0] != "api" || seg[1] != "v1") return Respuesta.error(404, "no_existe")
        return when {
            seg.size == 3 && seg[2] == "central" -> soloGet(p) {
                Respuesta(200, JSONObject().put("nombre", "Central").put("version", version).put("equipos", equipos().size))
            }
            seg.size == 3 && seg[2] == "equipos" -> soloGet(p) {
                val lista = coroutineScope { equipos().map { async { detalle(it, conEstado = false) } }.awaitAll() }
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

    private inline fun soloGet(p: Peticion, f: () -> Respuesta): Respuesta =
        if (p.metodo == "GET") f() else Respuesta.error(405, "metodo")

    private fun buscar(id: String) = equipos().firstOrNull { it.id == id }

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
                ResultadoMonitor.SinRespuesta -> if (conEstado) o.put("problema", "sin_respuesta")
            }
        }
        if (encendida != true && e.ip.isNotBlank()) encendida = acciones.responde(e)
        else if (encendida == null && e.monitor != null) encendida = false
        o.put("encendida", encendida ?: JSONObject.NULL)
        return o
    }
}
