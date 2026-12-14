package com.jfedele.central

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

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
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val vence = reloj() + if (recordar) 30L * DIA else 12L * HORA
        guardarSesiones(sesiones().put(sha256(token), vence))
        return Sesion(token, vence)
    }

    @Synchronized
    fun valida(token: String): Boolean {
        val vence = sesiones().optLong(sha256(token), 0L)
        return vence > reloj()
    }

    @Synchronized
    fun salir(token: String) = guardarSesiones(sesiones().apply { remove(sha256(token)) })

    private fun sesiones(): JSONObject = runCatching { JSONObject(g.sesiones ?: "{}") }.getOrDefault(JSONObject())

    private fun guardarSesiones(o: JSONObject) {
        val ahora = reloj()
        o.keys().asSequence().toList().forEach { if (o.optLong(it) <= ahora) o.remove(it) }
        g.sesiones = o.toString()
    }

    private fun hash(contrasena: String): String {
        val sal = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val h = pbkdf2(contrasena, sal, iteraciones)
        val b64 = Base64.getEncoder()
        return "pbkdf2$${iteraciones}$${b64.encodeToString(sal)}$${b64.encodeToString(h)}"
    }

    private fun verificar(contrasena: String, guardado: String): Boolean {
        val p = guardado.split('$')
        if (p.size != 4 || p[0] != "pbkdf2") return false
        val iter = p[1].toIntOrNull() ?: return false
        val b64 = Base64.getDecoder()
        val esperado = runCatching { b64.decode(p[3]) }.getOrNull() ?: return false
        val sal = runCatching { b64.decode(p[2]) }.getOrNull() ?: return false
        return MessageDigest.isEqual(pbkdf2(contrasena, sal, iter), esperado)
    }

    private fun pbkdf2(contrasena: String, sal: ByteArray, iter: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(contrasena.toCharArray(), sal, iter, 256)).encoded

    companion object {
        private const val HORA = 3_600_000L
        private const val DIA = 24 * HORA
        private val USUARIO = Regex("^[A-Za-z0-9._-]{3,32}$")

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

data class Sesion(val token: String, val vence: Long)
