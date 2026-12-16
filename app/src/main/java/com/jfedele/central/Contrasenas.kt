package com.jfedele.central

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Contraseñas, claves y códigos. Las contraseñas se guardan como PBKDF2-HMAC-SHA256 con sal propia
 * (`pbkdf2$iteraciones$sal$hash`); las claves y los códigos, al azar, y de ellos sólo se guarda el SHA-256.
 */
object Contrasenas {
    const val ITERACIONES = 120_000

    /** Las que no se aceptan aunque tengan 10 caracteres o más. */
    private val COMUNES = setOf(
        "1234567890", "0123456789", "12345678910", "123456789012", "1234567890123",
        "qwertyuiop", "qwertyuiop1", "asdfghjkl1", "contrasena", "contraseña", "contrasena1", "contraseña1",
        "password12", "password123", "password1234", "passw0rd12", "iloveyou12", "abcdefghij", "abc1234567",
        "1q2w3e4r5t", "q1w2e3r4t5", "bocajuniors", "riverplate", "superman12", "teamo12345", "argentina1",
        "argentina10", "umbral1234", "umbralcasa",
    )

    fun hash(contrasena: String, iteraciones: Int = ITERACIONES): String {
        val sal = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val b64 = Base64.getEncoder()
        return "pbkdf2$${iteraciones}$${b64.encodeToString(sal)}$${b64.encodeToString(pbkdf2(contrasena, sal, iteraciones))}"
    }

    fun verificar(contrasena: String, guardado: String): Boolean {
        val p = guardado.split('$')
        if (p.size != 4 || p[0] != "pbkdf2") return false
        val iter = p[1].toIntOrNull() ?: return false
        val b64 = Base64.getDecoder()
        val esperado = runCatching { b64.decode(p[3]) }.getOrNull() ?: return false
        val sal = runCatching { b64.decode(p[2]) }.getOrNull() ?: return false
        return MessageDigest.isEqual(pbkdf2(contrasena, sal, iter), esperado)
    }

    /** Null si sirve; si no, por qué. */
    fun problema(contrasena: String): String? = when {
        contrasena.length < 10 -> "la contraseña tiene que tener al menos 10 caracteres"
        contrasena.length > 200 -> "la contraseña es demasiado larga"
        contrasena.lowercase() in COMUNES || contrasena.toSet().size == 1 -> "esa contraseña es muy común: elegí otra"
        else -> null
    }

    /** 32 bytes al azar en Base64 URL (claves de dispositivos, invitaciones, códigos de recuperación). */
    fun nueva(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

    fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Compara dos hashes en tiempo constante. */
    fun iguales(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun pbkdf2(contrasena: String, sal: ByteArray, iter: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(contrasena.toCharArray(), sal, iter, 256)).encoded
}
