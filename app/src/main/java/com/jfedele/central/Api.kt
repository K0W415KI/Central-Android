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
    /** Usuario y contraseña del panel. */
    val cuenta: Cuenta
    /** Estado de las actualizaciones: actual, disponible, automática, última revisión, estado, en curso. */
    fun actualizacion(): JSONObject
    /** Consulta GitHub ahora y devuelve el estado. */
    suspend fun buscarActualizacion(): JSONObject
    /** Arranca la descarga e instalación en segundo plano (la Central se reinicia sola al terminar). */
    fun instalarActualizacion()
    fun actualizarSola(si: Boolean)
    /** Celulares y apps vinculados solos por Tailscale. */
    val dispositivos: Dispositivos
    /** Cómo llegar a la Central: `{nombre, hosts, puerto, pasarela}` (para el vínculo automático). */
    fun datosCentral(): JSONObject
    /** Lo que pasó en la casa, para los avisos de los celulares. */
    val novedades: Novedades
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
 *  - `GET    /api/v1/admin/usuario`          usuario del panel.
 *  - `POST   /api/v1/admin/usuario`          crea o cambia usuario y contraseña (desde una sesión pide `actual`).
 *  - `DELETE /api/v1/admin/sesion`           cierra la sesión del panel con la que se hizo el pedido.
 *  - `GET    /api/v1/admin/actualizacion`    versión actual y disponible, si se actualiza sola, estado.
 *  - `PUT    /api/v1/admin/actualizacion`    `{automatica: true|false}`.
 *  - `POST   /api/v1/admin/actualizacion/buscar`    consulta GitHub ahora.
 *  - `POST   /api/v1/admin/actualizacion/instalar`  baja, verifica la firma e instala (202; se reinicia sola).
 *  - `GET    /api/v1/admin/dispositivos`     celulares y apps vinculados solos (sin sus claves).
 *  - `DELETE /api/v1/admin/dispositivos/{id}` revoca uno: su clave deja de valer.
 * Grupo de la casa (miembros = dispositivos vinculados; también la administración):
 *  - `GET    /api/v1/grupo`                  `{yo, administro, miembros: [{id, nombre, modelo, admin, lugar, ultimo}]}`.
 *  - `PUT    /api/v1/grupo/yo`               `{nombre}`: el miembro cambia su propio nombre.
 *  - `PUT    /api/v1/grupo/{id}`             `{nombre?, admin?}` (sólo administradores).
 *  - `DELETE /api/v1/grupo/{id}`             lo saca de la casa (sólo administradores).
 * Los miembros administradores pueden todo lo de `/api/v1/admin`. La app informa dónde está con `X-Central-Lugar`.
 *  - `GET    /api/v1/novedades[/{id}]`       avisos (PC encendida, incidente crítico, Central desenchufada, llegadas…).
 * Sin credencial (ver [publico]):
 *  - `GET    /api/v1/sesion`                 si ya hay usuario creado.
 *  - `POST   /api/v1/sesion`                 `{usuario, contrasena, recordar}` → `{token, vence}`.
 *  - `POST   /api/v1/vincular`               vínculo automático sin QR (ver [vincular]).
 */
class Api(
    private val datos: Datos,
    private val acciones: Acciones,
    private val version: String,
    /** Rutas de cámaras (`/api/v1/camaras…` y `/api/v1/admin/camaras…`); ver [ApiCamaras]. */
    private val camaras: ApiCamaras? = null,
    /** Rutas del router de casa, sólo lectura (`/api/v1/admin/router`, `/api/v1/admin/red`); ver [ApiRouter]. */
    private val router: ApiRouter? = null,
) {
    suspend fun atender(pedido: Peticion): Respuesta {
        val p = if (pedido.rol == Rol.DISPOSITIVO) pedido.conMiembro(presencia(pedido)) else pedido
        val seg = p.ruta.trim('/').split('/')
        if (seg.size < 3 || seg[0] != "api" || seg[1] != "v1") return Respuesta.error(404, "no_existe")
        camaras?.atender(p, seg)?.let { return it }
        if (seg[2] == "admin") {
            if (!p.administra) return Respuesta.error(403, "solo_administracion")
            router?.atender(p, seg.drop(3))?.let { return it }
            return admin(p, seg.drop(3))
        }
        if (seg[2] == "grupo") return grupo(p, seg.drop(3))
        if (seg[2] == "novedades") return novedades(p, seg.drop(3))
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

    /**
     * Quién es y dónde está el miembro que hizo el pedido. El lugar lo dice la app con `X-Central-Lugar: casa|afuera`
     * (ella sabe si está en el Wi-Fi de casa). Sin la cabecera, un pedido por la red local cuenta como «en casa»; uno
     * por Tailscale no dice nada, porque un celular con Tailscale prendido también lo usa estando en casa.
     */
    private fun presencia(p: Peticion): Dispositivo? {
        val d = p.credencial?.let { datos.dispositivos.validar(it) } ?: return null
        val dicho = p.cabeceras["x-central-lugar"]?.trim()?.lowercase()
        val lugar = when {
            dicho == Dispositivo.CASA || dicho == Dispositivo.AFUERA -> dicho
            !Red.esTailscale(p.ip.hostAddress ?: "") -> Dispositivo.CASA
            else -> null
        }
        return datos.dispositivos.presente(d.id, lugar) ?: d
    }

    /**
     * El grupo de la casa. Cualquier miembro (o la administración) ve la lista; cada miembro cambia su propio nombre;
     * un administrador renombra, nombra o quita administradores y saca miembros.
     */
    private fun grupo(p: Peticion, seg: List<String>): Respuesta {
        val yo = p.miembro
        if (yo == null && !p.administra) return Respuesta.error(403, "solo_miembros")
        return when {
            seg.isEmpty() -> soloGet(p) {
                Respuesta(
                    200,
                    JSONObject().put("yo", yo?.id ?: JSONObject.NULL).put("administro", p.administra)
                        .put("miembros", JSONArray(datos.dispositivos.lista().map { it.publico() })),
                )
            }
            seg == listOf("yo") -> {
                if (p.metodo != "PUT") return Respuesta.error(405, "metodo")
                if (yo == null) return Respuesta.error(403, "solo_miembros")
                val o = p.json() ?: return invalido("el cuerpo no es JSON")
                if (!o.has("nombre")) return invalido("falta «nombre»")
                resultado(datos.dispositivos.cambiar(yo.id, nombre = o.optString("nombre")))
            }
            seg.size == 1 -> {
                if (!p.administra) return Respuesta.error(403, "solo_administracion")
                when (p.metodo) {
                    "PUT" -> {
                        val o = p.json() ?: return invalido("el cuerpo no es JSON")
                        val nombre = if (o.has("nombre")) o.optString("nombre") else null
                        val admin = if (o.has("admin")) o.optBoolean("admin") else null
                        resultado(datos.dispositivos.cambiar(seg[0], nombre, admin))
                    }
                    "DELETE" -> sacar(seg[0])
                    else -> Respuesta.error(405, "metodo")
                }
            }
            else -> Respuesta.error(404, "no_existe")
        }
    }

    /**
     * Novedades para los avisos: `GET /api/v1/novedades` (las últimas 20) o `GET /api/v1/novedades/{id}` (las
     * posteriores a esa). Sólo miembros y administración; las marcadas `soloAdmin`, sólo administradores.
     */
    private fun novedades(p: Peticion, seg: List<String>): Respuesta {
        if (p.miembro == null && !p.administra) return Respuesta.error(403, "solo_miembros")
        if (p.metodo != "GET") return Respuesta.error(405, "metodo")
        val n = datos.novedades
        val lista = when {
            seg.isEmpty() -> n.desde(0, p.administra).takeLast(20)
            seg.size == 1 -> n.desde(seg[0].toLongOrNull() ?: return invalido("id inválido"), p.administra)
            else -> return Respuesta.error(404, "no_existe")
        }
        return Respuesta(200, JSONObject().put("ultimo", n.ultimo()).put("novedades", JSONArray(lista.map { it.json() })))
    }

    private fun resultado(r: Result<Dispositivo>): Respuesta = r.fold(
        { Respuesta(200, it.publico()) },
        { fallo(it) },
    )

    private fun sacar(id: String): Respuesta = datos.dispositivos.revocar(id).fold(
        { Respuesta(200, JSONObject().put("revocado", true)) },
        { fallo(it) },
    )

    private fun fallo(e: Throwable): Respuesta = when (e.message) {
        Dispositivos.DESCONOCIDO -> Respuesta.error(404, Dispositivos.DESCONOCIDO)
        Dispositivos.ULTIMO_ADMIN -> Respuesta(
            409,
            JSONObject().put("error", Dispositivos.ULTIMO_ADMIN)
                .put("detalle", "la casa necesita al menos un administrador: nombrá a otro antes"),
        )
        else -> invalido(e.message ?: "pedido inválido")
    }

    private suspend fun admin(p: Peticion, seg: List<String>): Respuesta = when {
        seg == listOf("actualizacion") -> when (p.metodo) {
            "GET" -> Respuesta(200, datos.actualizacion())
            "PUT" -> {
                val o = p.json()
                if (o == null || !o.has("automatica")) invalido("falta «automatica»")
                else { datos.actualizarSola(o.optBoolean("automatica")); Respuesta(200, datos.actualizacion()) }
            }
            else -> Respuesta.error(405, "metodo")
        }
        seg == listOf("actualizacion", "buscar") ->
            if (p.metodo != "POST") Respuesta.error(405, "metodo") else Respuesta(200, datos.buscarActualizacion())
        seg == listOf("actualizacion", "instalar") ->
            if (p.metodo != "POST") Respuesta.error(405, "metodo")
            else { datos.instalarActualizacion(); Respuesta(202, datos.actualizacion()) }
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
        seg == listOf("usuario") -> when (p.metodo) {
            "GET" -> Respuesta(200, JSONObject().put("usuario", datos.cuenta.usuario ?: JSONObject.NULL).put("rol", p.rol.name))
            "POST" -> cambiarUsuario(p)
            else -> Respuesta.error(405, "metodo")
        }
        seg == listOf("dispositivos") -> soloGet(p) {
            Respuesta(200, JSONObject().put("dispositivos", JSONArray(datos.dispositivos.lista().map { it.publico() })))
        }
        seg.size == 2 && seg[0] == "dispositivos" ->
            if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
            else sacar(seg[1])
        seg == listOf("sesion") ->
            if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
            else {
                if (p.rol == Rol.PANEL) p.credencial?.let { datos.cuenta.salir(it) }
                Respuesta(200, JSONObject().put("cerrada", true))
            }
        else -> Respuesta.error(404, "no_existe")
    }

    /**
     * Lo que se atiende sin credencial: saber si ya hay usuario y entrar. Un 401 cuenta como intento fallido para el
     * bloqueo del servidor. Null si la ruta no es de estas.
     */
    fun publico(p: Peticion): Respuesta? {
        if (p.ruta.trimEnd('/') == "/api/v1/vincular") return vincular(p)
        if (p.ruta.trimEnd('/') != "/api/v1/sesion") return null
        val c = datos.cuenta
        return when (p.metodo) {
            "GET" -> Respuesta(200, JSONObject().put("hayUsuario", c.hayUsuario))
            "POST" -> {
                if (!c.hayUsuario) return Respuesta.error(409, "sin_usuario")
                val o = p.json() ?: return invalido("el cuerpo no es JSON")
                val s = c.entrar(o.optString("usuario"), o.optString("contrasena"), o.optBoolean("recordar"))
                    ?: return Respuesta(401, JSONObject().put("error", "credenciales").put("detalle", "usuario o contraseña incorrectos"))
                Respuesta(200, JSONObject().put("token", s.token).put("vence", s.vence).put("usuario", c.usuario))
            }
            else -> Respuesta.error(405, "metodo")
        }
    }

    /**
     * Vínculo automático: una app de la casa (WOL, Cámaras) se vincula sola, sin QR. Sólo si:
     *  - llega por Tailscale (la cuenta de Tailscale es la que dice que el equipo es del usuario);
     *  - trae `X-Central-App` (un navegador no puede mandarlo sin un preflight que la Central no acepta);
     *  - no trae `Origin` (no viene de una página web).
     * Cada vínculo cuenta para el bloqueo de 10 intentos por minuto.
     */
    private fun vincular(p: Peticion): Respuesta {
        if (p.metodo != "POST") return Respuesta.error(405, "metodo")
        val app = p.cabeceras["x-central-app"]?.trim()?.lowercase()
        if (app == null || app !in APPS) return Respuesta.error(400, "app_desconocida")
        if (p.cabeceras.containsKey("origin")) return Respuesta.error(403, "origen_no_permitido")
        if (!Red.esTailscale(p.ip.hostAddress ?: "")) {
            return Respuesta(403, JSONObject().put("error", "solo_tailscale").put("detalle", "el vínculo automático es sólo por Tailscale"))
        }
        val nombre = p.json()?.optString("dispositivo").orEmpty()
        val (d, clave) = datos.dispositivos.vincular(nombre, app)
        return Respuesta(
            201,
            JSONObject().put("clave", clave).put("dispositivo", JSONObject().put("id", d.id).put("nombre", d.nombre).put("admin", d.admin))
                .put("central", datos.datosCentral()),
            contarIntento = true,
        )
    }

    private fun cambiarUsuario(p: Peticion): Respuesta {
        val o = p.json() ?: return invalido("el cuerpo no es JSON")
        val c = datos.cuenta
        // Desde una sesión del panel hace falta la contraseña actual; con el QR de la Central (celular en la mano), no.
        if (p.rol == Rol.PANEL && c.hayUsuario && !c.contrasenaCorrecta(o.optString("actual"))) {
            return Respuesta(403, JSONObject().put("error", "contrasena_actual").put("detalle", "la contraseña actual no es correcta"))
        }
        c.crear(o.optString("usuario"), o.optString("contrasena")).getOrElse { return invalido(it.message ?: "") }
        return Respuesta(200, JSONObject().put("usuario", c.usuario))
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
        require(Red.macValida(mac)) { "la MAC no es válida (ej. 02:1A:2B:3C:4D:5E)" }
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
        /** Apps que se pueden vincular solas. */
        val APPS = setOf("wol", "camaras")
    }
}
