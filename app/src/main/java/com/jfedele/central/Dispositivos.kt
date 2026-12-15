package com.jfedele.central

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Un celular (o app) que se vinculó solo por Tailscale. De la clave se guarda sólo el SHA-256. */
data class Dispositivo(
    val id: String,
    val nombre: String,
    val app: String,
    val hash: String,
    val creado: Long,
    val ultimo: Long,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("app", app)
        .put("hash", hash).put("creado", creado).put("ultimo", ultimo)

    /** Lo que ve el panel: sin el hash. */
    fun publico(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("app", app)
        .put("creado", creado).put("ultimo", ultimo)

    companion object {
        fun desde(o: JSONObject) = Dispositivo(
            o.getString("id"), o.optString("nombre"), o.optString("app"), o.getString("hash"),
            o.optLong("creado"), o.optLong("ultimo"),
        )
    }
}

interface GuardaDispositivos {
    var dispositivos: String?
}

/**
 * Vínculo automático sin QR: cada app que llega por Tailscale con su header recibe una clave propia, que el usuario
 * puede revocar desde el panel. La clave del QR de siempre sigue valiendo (rol CELULAR).
 */
class Dispositivos(private val g: GuardaDispositivos, private val reloj: () -> Long = System::currentTimeMillis) {

    @Synchronized
    fun lista(): List<Dispositivo> = runCatching {
        val a = JSONArray(g.dispositivos ?: "[]")
        (0 until a.length()).map { Dispositivo.desde(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun guardar(l: List<Dispositivo>) { g.dispositivos = JSONArray(l.map { it.json() }).toString() }

    /** Devuelve el dispositivo nuevo y su clave (la única vez que se ve en claro). */
    @Synchronized
    fun vincular(nombre: String, app: String): Pair<Dispositivo, String> {
        val clave = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val ahora = reloj()
        val d = Dispositivo(UUID.randomUUID().toString(), nombre.trim().take(60).ifBlank { "Celular" }, app, Cuenta.sha256(clave), ahora, ahora)
        guardar(lista() + d)
        return d to clave
    }

    /** El dispositivo de esta clave, o null. Anota el último acceso (como mucho una vez por minuto, para no escribir de más). */
    @Synchronized
    fun validar(clave: String): Dispositivo? {
        val h = Cuenta.sha256(clave)
        val l = lista()
        val d = l.firstOrNull { java.security.MessageDigest.isEqual(it.hash.toByteArray(), h.toByteArray()) } ?: return null
        val ahora = reloj()
        if (ahora - d.ultimo > 60_000) guardar(l.map { if (it.id == d.id) it.copy(ultimo = ahora) else it })
        return d
    }

    @Synchronized
    fun revocar(id: String): Boolean {
        val l = lista()
        if (l.none { it.id == id }) return false
        guardar(l.filterNot { it.id == id })
        return true
    }
}
