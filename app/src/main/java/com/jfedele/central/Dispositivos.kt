package com.jfedele.central

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Un miembro de la casa: un celular (o app) que se vinculó solo por Tailscale. De la clave se guarda sólo el SHA-256.
 * [nombre] lo elige el miembro o un administrador; [modelo] es el que mandó el celular al vincularse.
 */
data class Dispositivo(
    val id: String,
    val nombre: String,
    val app: String,
    val hash: String,
    val creado: Long,
    val ultimo: Long,
    val modelo: String = nombre,
    /** Administrador de la casa: puede nombrar a otros, renombrarlos y sacarlos del grupo, y administrar la Central. */
    val admin: Boolean = false,
    /** Dónde se lo vio por última vez: [CASA], [AFUERA] o null si todavía no se sabe. */
    val lugar: String? = null,
) {
    fun json(): JSONObject = publico().put("hash", hash)

    /** Lo que ven los demás miembros y el panel: sin el hash. */
    fun publico(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("app", app)
        .put("creado", creado).put("ultimo", ultimo).put("modelo", modelo).put("admin", admin)
        .put("lugar", lugar ?: JSONObject.NULL)

    companion object {
        const val CASA = "casa"
        const val AFUERA = "afuera"

        fun desde(o: JSONObject) = Dispositivo(
            o.getString("id"), o.optString("nombre"), o.optString("app"), o.getString("hash"),
            o.optLong("creado"), o.optLong("ultimo"),
            modelo = o.optString("modelo").ifBlank { o.optString("nombre") },
            admin = o.optBoolean("admin"),
            lugar = o.optString("lugar").takeIf { it == CASA || it == AFUERA },
        )
    }
}

interface GuardaDispositivos {
    var dispositivos: String?
}

/**
 * El grupo de la casa. Cada app que llega por Tailscale con su header recibe una clave propia, que un administrador
 * puede revocar. La clave del QR de siempre sigue valiendo (rol CELULAR), pero quien entra con ella no es miembro.
 *
 * Siempre hay al menos un administrador mientras haya miembros: el primero que se vincula lo es, y no se puede quitar
 * ni sacar del grupo al último. Si una versión vieja dejó miembros sin ninguno, el más antiguo pasa a serlo.
 */
class Dispositivos(
    private val g: GuardaDispositivos,
    private val reloj: () -> Long = System::currentTimeMillis,
    /** Dónde anotar llegadas, salidas y miembros nuevos (null en las pruebas que no las miran). */
    private val novedades: Novedades? = null,
) {

    @Synchronized
    fun lista(): List<Dispositivo> {
        val l = runCatching {
            val a = JSONArray(g.dispositivos ?: "[]")
            (0 until a.length()).map { Dispositivo.desde(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        if (l.isEmpty() || l.any { it.admin }) return l
        val primero = l.minBy { it.creado }.id
        return l.map { if (it.id == primero) it.copy(admin = true) else it }
    }

    private fun guardar(l: List<Dispositivo>) { g.dispositivos = JSONArray(l.map { it.json() }).toString() }

    /** Devuelve el miembro nuevo y su clave (la única vez que se ve en claro). */
    @Synchronized
    fun vincular(nombre: String, app: String): Pair<Dispositivo, String> {
        val clave = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val ahora = reloj()
        val l = lista()
        val modelo = nombre.trim().take(60).ifBlank { "Celular" }
        val d = Dispositivo(
            UUID.randomUUID().toString(), modelo, app, Cuenta.sha256(clave), ahora, ahora,
            modelo = modelo, admin = l.none { it.admin },
        )
        guardar(l + d)
        novedades?.anotar("miembro_nuevo", "$modelo se unió a la casa", if (d.admin) "Es el primero: administra la casa." else "Ya puede usar Umbral.", miembro = d.id)
        return d to clave
    }

    /** El miembro de esta clave, o null. Anota el último acceso (como mucho una vez por minuto, para no escribir de más). */
    @Synchronized
    fun validar(clave: String): Dispositivo? {
        val h = Cuenta.sha256(clave)
        val l = lista()
        val d = l.firstOrNull { java.security.MessageDigest.isEqual(it.hash.toByteArray(), h.toByteArray()) } ?: return null
        val ahora = reloj()
        if (ahora - d.ultimo > 60_000) {
            val nuevo = d.copy(ultimo = ahora)
            guardar(l.map { if (it.id == d.id) nuevo else it })
            return nuevo
        }
        return d
    }

    /** Anota dónde está el miembro ([lugar] null = no se sabe: sólo cuenta el acceso). Devuelve cómo quedó. */
    @Synchronized
    fun presente(id: String, lugar: String?): Dispositivo? {
        val l = lista()
        val d = l.firstOrNull { it.id == id } ?: return null
        val ahora = reloj()
        val nuevoLugar = lugar ?: d.lugar
        if (nuevoLugar == d.lugar && ahora - d.ultimo <= 60_000) return d
        val nuevo = d.copy(lugar = nuevoLugar, ultimo = ahora)
        guardar(l.map { if (it.id == id) nuevo else it })
        // Llegó o se fue: sólo si antes se sabía dónde estaba (el primer dato no es una llegada).
        if (d.lugar != null && nuevoLugar != d.lugar) {
            val llego = nuevoLugar == Dispositivo.CASA
            novedades?.anotar(
                if (llego) "llego" else "salio",
                if (llego) "${d.nombre} llegó a casa" else "${d.nombre} salió de casa",
                if (llego) "Su celular se conectó al Wi-Fi de casa." else "Su celular ya no está en el Wi-Fi de casa.",
                miembro = d.id, clave = "lugar:${d.id}", silencioMs = 10 * 60_000,
            )
        }
        return nuevo
    }

    /** Cambia el nombre y/o si es administrador. Falla con [ULTIMO_ADMIN] si dejaría la casa sin administradores. */
    @Synchronized
    fun cambiar(id: String, nombre: String? = null, admin: Boolean? = null): Result<Dispositivo> {
        val l = lista()
        val d = l.firstOrNull { it.id == id } ?: return Result.failure(NoSuchElementException(DESCONOCIDO))
        if (admin == false && d.admin && l.count { it.admin } == 1) return Result.failure(IllegalStateException(ULTIMO_ADMIN))
        val n = nombre?.trim()?.take(40)
        if (nombre != null && n.isNullOrEmpty()) return Result.failure(IllegalArgumentException("el nombre no puede quedar vacío"))
        val nuevo = d.copy(nombre = n ?: d.nombre, admin = admin ?: d.admin)
        guardar(l.map { if (it.id == id) nuevo else it })
        return Result.success(nuevo)
    }

    /** Saca al miembro del grupo: su clave deja de valer. No se puede sacar al último administrador si quedan otros. */
    @Synchronized
    fun revocar(id: String): Result<Unit> {
        val l = lista()
        val d = l.firstOrNull { it.id == id } ?: return Result.failure(NoSuchElementException(DESCONOCIDO))
        if (d.admin && l.size > 1 && l.count { it.admin } == 1) return Result.failure(IllegalStateException(ULTIMO_ADMIN))
        guardar(l.filterNot { it.id == id })
        return Result.success(Unit)
    }

    companion object {
        const val ULTIMO_ADMIN = "ultimo_admin"
        const val DESCONOCIDO = "dispositivo_desconocido"
    }
}
