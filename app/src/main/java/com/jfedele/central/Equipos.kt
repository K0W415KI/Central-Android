package com.jfedele.central

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.UUID

/**
 * Conexión con «Monitor del sistema» en una PC (la misma que guarda WOL-Android).
 * @param hosts Direcciones del equipo, en el orden en que se prueban.
 * @param key   Clave que se manda como `Authorization: Bearer`.
 */
data class MonitorLink(val hosts: List<String>, val port: Int, val key: String) {
    fun toJson(): JSONObject = JSONObject().put("hosts", JSONArray(hosts)).put("port", port).put("key", key)

    companion object {
        const val DEFAULT_PORT = 47811

        fun fromJson(o: JSONObject?): MonitorLink? {
            if (o == null) return null
            val arr = o.optJSONArray("hosts") ?: return null
            val hosts = (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
            val key = o.optString("key", "")
            if (hosts.isEmpty() || key.isBlank()) return null
            return MonitorLink(hosts, o.optInt("port", DEFAULT_PORT), key)
        }
    }
}

/**
 * Una PC que la Central puede encender.
 * @param ip      IP en la red de casa, para ver si está prendida por TCP cuando no tiene Monitor (opcional).
 * @param puerto  Puerto TCP que la PC tiene abierto cuando está prendida (3389 RDP, 445 SMB, 22 SSH…).
 * @param monitor Vínculo con el Monitor del sistema de esa PC (opcional).
 */
data class Equipo(
    val id: String = UUID.randomUUID().toString(),
    val nombre: String,
    val mac: String,
    val ip: String = "",
    val puerto: Int = 3389,
    val monitor: MonitorLink? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("nombre", nombre).put("mac", mac).put("ip", ip).put("puerto", puerto)
        .apply { monitor?.let { put("monitor", it.toJson()) } }

    companion object {
        fun fromJson(o: JSONObject) = Equipo(
            id = o.getString("id"),
            nombre = o.getString("nombre"),
            mac = o.getString("mac"),
            ip = o.optString("ip", ""),
            puerto = o.optInt("puerto", 3389),
            monitor = MonitorLink.fromJson(o.optJSONObject("monitor")),
        )

        fun listaDesdeJson(raw: String?): List<Equipo> {
            if (raw.isNullOrBlank()) return emptyList()
            val arr = JSONArray(raw)
            return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }

        fun listaAJson(lista: List<Equipo>): String = JSONArray().apply { lista.forEach { put(it.toJson()) } }.toString()
    }
}

/** Lo que trae el QR del Monitor: `wolmon://vincular?v=1&n=<equipo>&h=<ip,ip>&p=<puerto>&k=<clave>&m=<MAC>`. */
data class VinculoMonitor(val nombre: String, val mac: String?, val link: MonitorLink) {
    /** El equipo a guardar: la IP de casa (no la de Tailscale) sirve también para el chequeo por TCP. */
    fun comoEquipo(): Equipo? {
        val mac = mac ?: return null
        val lan = link.hosts.firstOrNull { !Red.esTailscale(it) } ?: ""
        return Equipo(nombre = nombre, mac = mac, ip = lan, monitor = link)
    }

    companion object {
        fun parse(raw: String): VinculoMonitor? {
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("wolmon", true) || !uri.host.equals("vincular", true)) return null
            val q = query(uri.rawQuery ?: return null)
            if ((q["v"]?.toIntOrNull() ?: return null) != 1) return null
            val hosts = q["h"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: MonitorLink.DEFAULT_PORT
            val key = q["k"].orEmpty()
            if (hosts.isEmpty() || key.length < 16) return null
            val mac = q["m"]?.takeIf { Red.macValida(it) }?.let { Red.normalizarMac(it) }
            val nombre = q["n"].orEmpty().ifBlank { hosts.first() }
            return VinculoMonitor(nombre, mac, MonitorLink(hosts, port, key))
        }

        fun query(raw: String): Map<String, String> = raw.split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null
            else URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
        }.toMap()
    }
}

/**
 * Equipos y ajustes de la Central, en SharedPreferences del celular viejo (nunca salen de casa).
 * Van en el almacenamiento protegido por dispositivo: así la Central puede arrancar después de un reinicio aunque
 * nadie haya puesto el PIN todavía (el celular queda en casa, enchufado y sin nadie que lo desbloquee).
 */
class Almacen(context: Context) : GuardaCuenta, GuardaGrupo, GuardaNovedades, GuardaRouter {
    private val prefs = abrir(context.applicationContext)

    /** Personas, dispositivos y códigos (desde la 1.7). */
    override var grupo: String?
        get() = prefs.getString("grupo", null)
        set(v) { prefs.edit().putString("grupo", v).commit() }

    /** Copia del grupo cuando no se pudo leer (ver Grupo.ilegible): se guarda aparte para no perderlo. */
    override var grupoIlegible: String?
        get() = prefs.getString("grupoIlegible", null)
        set(v) { prefs.edit().putString("grupoIlegible", v).commit() }

    /** Miembros de las versiones anteriores: se migran a [grupo] la primera vez y quedan como estaban. */
    override var dispositivos: String?
        get() = prefs.getString("dispositivos", null)
        set(v) { prefs.edit().putString("dispositivos", v).commit() }

    override var novedades: String?
        get() = prefs.getString("novedades", null)
        set(v) { prefs.edit().putString("novedades", v).apply() }

    /** Router de casa (usuario, contraseña y huella del certificado): sólo en la Central, nunca sale. */
    override var router: String?
        get() = prefs.getString("router", null)
        set(v) { prefs.edit().putString("router", v).commit() }
    override var conocidos: String?
        get() = prefs.getString("routerConocidos", null)
        set(v) { prefs.edit().putString("routerConocidos", v).apply() }

    // Usuario del panel (la contraseña, sólo como hash PBKDF2; ver Cuenta).
    override var usuario: String?
        get() = prefs.getString("panelUsuario", null)
        set(v) { prefs.edit().putString("panelUsuario", v).apply() }
    override var contrasena: String?
        get() = prefs.getString("panelContrasena", null)
        set(v) { prefs.edit().putString("panelContrasena", v).apply() }
    override var sesiones: String?
        get() = prefs.getString("panelSesiones", null)
        set(v) { prefs.edit().putString("panelSesiones", v).commit() }

    var equipos: List<Equipo>
        get() = Equipo.listaDesdeJson(prefs.getString("equipos", null))
        set(v) {
            prefs.edit().putString("equipos", Equipo.listaAJson(v)).apply()
            cambios.value++
        }

    /** Si el usuario la dejó encendida: se vuelve a levantar al reiniciar el celular. */
    var activa: Boolean
        get() = prefs.getBoolean("activa", false)
        set(v) { prefs.edit().putBoolean("activa", v).apply() }

    val puerto: Int get() = prefs.getInt("puerto", PUERTO)

    // ---- Actualizaciones (ver Actualizador) ----

    /** Si se actualiza sola una vez por día. Se puede apagar desde WOL o el panel. */
    var actualizarSola: Boolean
        get() = prefs.getBoolean("actSola", true)
        set(v) { prefs.edit().putBoolean("actSola", v).apply() }
    var actEstado: String?
        get() = prefs.getString("actEstado", null)
        set(v) { prefs.edit().putString("actEstado", v).commit() }
    /** Versión más nueva que la instalada encontrada en la última revisión (null si está al día). */
    var actDisponible: String?
        get() = prefs.getString("actDisponible", null)
        set(v) { prefs.edit().putString("actDisponible", v).apply() }
    var actRevision: Long
        get() = prefs.getLong("actRevision", 0L)
        set(v) { prefs.edit().putLong("actRevision", v).apply() }
    /** Versión que se está instalando: al relanzarse se confirma que quedó. */
    var actPendiente: String?
        get() = prefs.getString("actPendiente", null)
        set(v) { prefs.edit().putString("actPendiente", v).putLong("actPendienteDesde", if (v != null) System.currentTimeMillis() else 0L).commit() }

    /** Hay una instalación entregada a Android hace menos de 10 minutos (por ejemplo, retenida por Play Protect). */
    val instalacionEnCurso: Boolean
        get() = actPendiente != null && System.currentTimeMillis() - prefs.getLong("actPendienteDesde", 0L) < 10 * 60_000L

    /** Clave para los celulares vinculados. Se crea la primera vez. */
    val clave: String
        get() = prefs.getString("clave", null) ?: cambiarClave()

    fun cambiarClave(): String = nuevaClave().also { prefs.edit().putString("clave", it).apply(); cambios.value++ }

    /** Clave del panel web de administración. Distinta de la de los celulares: con ella se cambia todo. */
    val claveAdmin: String
        get() = prefs.getString("claveAdmin", null) ?: cambiarClaveAdmin()

    fun cambiarClaveAdmin(): String = nuevaClave().also { prefs.edit().putString("claveAdmin", it).apply(); cambios.value++ }

    companion object {
        const val PUERTO = 47812

        /** Mueve una sola vez los datos de la 1.0 (guardados en el almacenamiento común) al protegido por dispositivo. */
        private fun abrir(app: Context): android.content.SharedPreferences {
            val dp = app.createDeviceProtectedStorageContext()
            val um = app.getSystemService(android.os.UserManager::class.java)
            if (um?.isUserUnlocked == true) {
                val viejo = app.getSharedPreferences("central", Context.MODE_PRIVATE)
                if (viejo.all.isNotEmpty() && dp.getSharedPreferences("central", Context.MODE_PRIVATE).all.isEmpty()) {
                    dp.moveSharedPreferencesFrom(app, "central")
                }
            }
            return dp.getSharedPreferences("central", Context.MODE_PRIVATE)
        }

        /** Sube cada vez que cambian los equipos o las claves (desde la pantalla o desde el panel web). */
        val cambios = kotlinx.coroutines.flow.MutableStateFlow(0)

        fun nuevaClave(): String {
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        }
    }
}
