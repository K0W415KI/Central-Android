package com.jfedele.central

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Dónde se guardan el usuario del panel, el hash de su contraseña y las sesiones abiertas. */
interface GuardaCuenta {
    var usuario: String?
    var contrasena: String?
    var sesiones: String?
}

/**
 * Usuario y contraseña del panel web.
 * - La contraseña se guarda como PBKDF2-HMAC-SHA256 con sal propia (`pbkdf2$iteraciones$sal$hash`).
 * - Al entrar se entrega un token al azar; se guarda sólo su SHA-256 con el vencimiento
 *   (12 h, o 30 días con «Recordar en este equipo»).
 * - Cambiar la contraseña cierra todas las sesiones.
 */
class Cuenta(
    private val g: GuardaCuenta,
    private val reloj: () -> Long = System::currentTimeMillis,
    private val iteraciones: Int = 120_000,
) {
    val hayUsuario: Boolean get() = g.usuario != null && g.contrasena != null
    val usuario: String? get() = g.usuario

    @Synchronized
    fun crear(usuario: String, contrasena: String): Result<Unit> = runCatching {
        val u = usuario.trim()
        require(USUARIO.matches(u)) { "el usuario va de 3 a 32 letras, números, punto, guion o guion bajo" }
        require(contrasena.length >= 10) { "la contraseña tiene que tener al menos 10 caracteres" }
        require(contrasena.length <= 200) { "la contraseña es demasiado larga" }
        g.usuario = u
        g.contrasena = hash(contrasena)
        g.sesiones = null
    }

    /** Verifica la contraseña actual (para cambiarla desde el panel). */
    @Synchronized
    fun contrasenaCorrecta(contrasena: String): Boolean = g.contrasena?.let { verificar(contrasena, it) } ?: false

    /** Devuelve un token de sesión, o null si el usuario o la contraseña no coinciden. */
    @Synchronized
    fun entrar(usuario: String, contrasena: String, recordar: Boolean): Sesion? {
        val guardado = g.contrasena
        // Se calcula el hash siempre, aunque el usuario no exista, para no delatarlo por el tiempo de respuesta.
        val claveOk = if (guardado != null) verificar(contrasena, guardado) else { hash(contrasena); false }
        val usuarioOk = MessageDigest.isEqual(usuario.trim().toByteArray(), (g.usuario ?: "").toByteArray())
        if (!claveOk || !usuarioOk) return null
        return nuevaSesion(null, recordar)
    }

    /** Sesión del panel de una persona administradora (la contraseña ya la verificó el [Grupo]). */
    @Synchronized
    fun entrarComo(persona: String, recordar: Boolean): Sesion = nuevaSesion(persona, recordar)

    private fun nuevaSesion(persona: String?, recordar: Boolean): Sesion {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val vence = reloj() + if (recordar) 30L * DIA else 12L * HORA
        val valor: Any = if (persona == null) vence else JSONObject().put("vence", vence).put("persona", persona)
        guardarSesiones(sesiones().put(sha256(token), valor))
        return Sesion(token, vence)
    }

    @Synchronized
    fun valida(token: String): Boolean = vence(sesiones(), sha256(token)) > reloj()

    /** De qué persona es la sesión (null: la cuenta única de antes, o un token que no existe). */
    @Synchronized
    fun personaDe(token: String): String? =
        (sesiones().opt(sha256(token)) as? JSONObject)?.optString("persona")?.ifBlank { null }

    /** Cierra todas las sesiones del panel de una persona (cambió la contraseña o dejó de administrar). */
    @Synchronized
    fun cerrarDe(persona: String) {
        val o = sesiones()
        o.keys().asSequence().toList().forEach { if ((o.opt(it) as? JSONObject)?.optString("persona") == persona) o.remove(it) }
        guardarSesiones(o)
    }

    /** El hash de la contraseña de la cuenta única, para pasarla a una persona administradora. */
    @Synchronized
    fun hashGuardado(): String? = g.contrasena

    /** Borra la cuenta única (ya pasó a una persona) y sus sesiones; las de las personas siguen. */
    @Synchronized
    fun olvidar() {
        g.usuario = null
        g.contrasena = null
        val o = sesiones()
        o.keys().asSequence().toList().forEach { if (o.opt(it) !is JSONObject) o.remove(it) }
        guardarSesiones(o)
    }

    @Synchronized
    fun salir(token: String) = guardarSesiones(sesiones().apply { remove(sha256(token)) })

    private fun sesiones(): JSONObject = runCatching { JSONObject(g.sesiones ?: "{}") }.getOrDefault(JSONObject())

    private fun guardarSesiones(o: JSONObject) {
        val ahora = reloj()
        o.keys().asSequence().toList().forEach { if (vence(o, it) <= ahora) o.remove(it) }
        g.sesiones = o.toString()
    }

    /** Las sesiones de antes guardan sólo el vencimiento; las de una persona, `{vence, persona}`. */
    private fun vence(o: JSONObject, clave: String): Long = when (val v = o.opt(clave)) {
        is JSONObject -> v.optLong("vence")
        null -> 0L
        else -> o.optLong(clave, 0L)
    }

    private fun hash(contrasena: String): String = Contrasenas.hash(contrasena, iteraciones)

    private fun verificar(contrasena: String, guardado: String): Boolean = Contrasenas.verificar(contrasena, guardado)

    companion object {
        private const val HORA = 3_600_000L
        private const val DIA = 24 * HORA
        private val USUARIO = Regex("^[A-Za-z0-9._-]{3,32}$")

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

data class Sesion(val token: String, val vence: Long)
