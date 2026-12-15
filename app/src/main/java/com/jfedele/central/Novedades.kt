package com.jfedele.central

import org.json.JSONArray
import org.json.JSONObject

/**
 * Algo que pasó en la casa y que los celulares del grupo muestran como aviso: la PC se encendió, el Monitor abrió un
 * incidente crítico, la Central se desenchufó, alguien llegó…
 * @param soloAdmin Sólo lo ven los administradores (por ejemplo, una cámara nueva para aprobar).
 * @param miembro Id del miembro del que habla, si es de uno (para no avisarle a él mismo que llegó a casa).
 */
data class Novedad(
    val id: Long,
    val ts: Long,
    val tipo: String,
    val titulo: String,
    val texto: String,
    val nivel: String = INFO,
    val soloAdmin: Boolean = false,
    val miembro: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("ts", ts).put("tipo", tipo).put("titulo", titulo)
        .put("texto", texto).put("nivel", nivel).put("soloAdmin", soloAdmin).put("miembro", miembro ?: JSONObject.NULL)

    companion object {
        const val INFO = "info"
        const val AVISO = "aviso"
        const val GRAVE = "grave"

        fun desde(o: JSONObject) = Novedad(
            o.getLong("id"), o.optLong("ts"), o.optString("tipo"), o.optString("titulo"), o.optString("texto"),
            o.optString("nivel", INFO), o.optBoolean("soloAdmin"),
            if (o.isNull("miembro")) null else o.optString("miembro").ifBlank { null },
        )
    }
}

interface GuardaNovedades {
    var novedades: String?
}

/**
 * Las últimas [MAX] novedades, numeradas en orden. Los celulares piden las posteriores a la última que vieron
 * (`GET /api/v1/novedades/{id}`). La Central sólo las junta: cada sistema sigue haciendo su trabajo.
 */
class Novedades(private val g: GuardaNovedades, private val reloj: () -> Long = System::currentTimeMillis) {
    /** Última vez que se anotó cada [clave], para no repetir el mismo aviso seguido. */
    private val ultimas = mutableMapOf<String, Long>()

    @Synchronized
    fun lista(): List<Novedad> = runCatching {
        val a = JSONArray(g.novedades ?: "[]")
        (0 until a.length()).map { Novedad.desde(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    @Synchronized
    fun ultimo(): Long = lista().lastOrNull()?.id ?: 0L

    /**
     * Anota una novedad. Si se da [clave], no la repite antes de [silencioMs] (un equipo que se prende y se apaga
     * seguido, la batería que oscila alrededor del límite…). Devuelve la anotada, o null si se silenció.
     */
    @Synchronized
    fun anotar(
        tipo: String, titulo: String, texto: String, nivel: String = Novedad.INFO,
        soloAdmin: Boolean = false, miembro: String? = null, clave: String? = null, silencioMs: Long = 0,
    ): Novedad? {
        val ahora = reloj()
        if (clave != null) {
            val antes = ultimas[clave]
            if (antes != null && ahora - antes < silencioMs) return null
            ultimas[clave] = ahora
        }
        val l = lista()
        val n = Novedad((l.lastOrNull()?.id ?: 0L) + 1, ahora, tipo, titulo, texto, nivel, soloAdmin, miembro)
        g.novedades = JSONArray((l + n).takeLast(MAX).map { it.json() }).toString()
        return n
    }

    /** Las posteriores a [id] que puede ver quien pregunta. */
    @Synchronized
    fun desde(id: Long, administra: Boolean): List<Novedad> =
        lista().filter { it.id > id && (administra || !it.soloAdmin) }

    companion object {
        const val MAX = 100
    }
}

/** Lo que el [Vigilante] sabe de una PC en una vuelta: si está prendida (null = no hay cómo saber) y sus incidentes. */
data class EstadoEquipo(val id: String, val nombre: String, val encendida: Boolean?, val incidentes: List<Incidente> = emptyList())

data class Incidente(val id: String, val titulo: String, val nivel: String)

/** Batería del celular de la Central. */
data class EstadoBateria(val nivel: Int?, val enchufada: Boolean, val temperatura: Double?)

/**
 * Compara cada vuelta con la anterior y anota en [novedades] lo que cambió. La primera vuelta sólo aprende el estado:
 * no avisa que «se encendió» una PC que ya estaba prendida cuando arrancó la Central.
 */
class Vigilante(private val novedades: Novedades) {
    private val prendidas = mutableMapOf<String, Boolean>()
    private val incidentesVistos = mutableMapOf<String, Set<String>>()
    private var enchufada: Boolean? = null
    private var caliente = false
    private var bateriaBaja = false

    fun equipos(estados: List<EstadoEquipo>) {
        for (e in estados) {
            val antes = prendidas[e.id]
            if (e.encendida != null) {
                if (antes == false && e.encendida) {
                    novedades.anotar("pc_encendida", "${e.nombre} se encendió", "Está prendida y responde.",
                        clave = "pc:${e.id}", silencioMs = 10 * 60_000)
                }
                prendidas[e.id] = e.encendida
            }
            // Incidentes críticos nuevos del Monitor (los de antes de la primera vuelta no se avisan).
            val criticos = e.incidentes.filter { it.nivel == "critico" }
            val vistos = incidentesVistos[e.id]
            if (vistos != null) {
                criticos.filter { it.id !in vistos }.forEach {
                    novedades.anotar("incidente", "${e.nombre}: ${it.titulo}", "El Monitor del sistema lo marcó como crítico.",
                        nivel = Novedad.GRAVE, clave = "inc:${e.id}:${it.id}", silencioMs = 6 * 3_600_000)
                }
            }
            if (e.encendida != false) incidentesVistos[e.id] = criticos.map { it.id }.toSet()
        }
    }

    fun bateria(b: EstadoBateria) {
        val antes = enchufada
        if (antes == true && !b.enchufada) {
            novedades.anotar("central_desenchufada", "La Central se desenchufó",
                "Está andando con la batería${b.nivel?.let { " ($it %)" } ?: ""}. Si se corta la luz, aguanta un rato.",
                nivel = Novedad.AVISO)
        } else if (antes == false && b.enchufada) {
            novedades.anotar("central_enchufada", "La Central volvió a cargar", "Está enchufada de nuevo.")
        }
        enchufada = b.enchufada
        val baja = !b.enchufada && (b.nivel ?: 100) <= 20
        if (baja && !bateriaBaja) {
            novedades.anotar("central_bateria", "A la Central le queda poca batería", "Queda ${b.nivel} %: enchufala.", nivel = Novedad.GRAVE)
        }
        bateriaBaja = baja
        val t = b.temperatura
        if (t != null && t >= CALIENTE && !caliente) {
            novedades.anotar("central_caliente", "La Central está caliente", "La batería está a ${"%.0f".format(t)} °C.",
                nivel = Novedad.AVISO, clave = "caliente", silencioMs = 3 * 3_600_000)
            caliente = true
        } else if (t != null && t < CALIENTE - 3) {
            caliente = false
        }
    }

    companion object {
        const val CALIENTE = 45.0
    }
}
