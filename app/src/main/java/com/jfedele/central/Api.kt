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
    /** El grupo de la casa: personas, sus dispositivos, invitaciones y códigos de recuperación. */
    val grupo: Grupo
    /** Cómo llegar a la Central: `{nombre, hosts, puerto, pasarela}` (para el vínculo automático). */
    fun datosCentral(): JSONObject
    /** Lo que pasó en la casa, para los avisos de los celulares. */
    val novedades: Novedades
}

/**
 * API v1 de la Central. Con la clave de un dispositivo de la casa, según los permisos de su persona (o con una sesión
 * del panel; la clave de administración del QR no tiene permisos de persona y la de celulares del QR ya no vale, ver
 * [Credenciales]):
 *  - `GET  /api/v1/central`                  nombre, versión y cantidad de equipos.
 *  - `GET  /api/v1/equipos`                  lista con `encendida` (true/false, o null si no hay cómo saberlo).
 *  - `GET  /api/v1/equipos/{id}`             lo mismo para uno, más `estado` del Monitor (o `problema`).
 *  - `POST /api/v1/equipos/{id}/encender`    manda el magic packet por el Wi-Fi de casa.
 * Sólo para administrar (clave de administración del QR, sesión del panel o persona administradora):
 *  - `GET    /api/v1/admin/central`          estado del celular: direcciones, batería, accesos, y
 *                                            `administradoresSinUso` (sin dispositivos o sin uso hace más de
 *                                            `diasSinUso` días; ver [Grupo.administradoresSinUso]).
 *  - `GET    /api/v1/admin/equipos`          equipos con su configuración (sin la clave del Monitor).
 *  - `POST   /api/v1/admin/equipos`          alta: `{nombre, mac, ip?, puerto?}` o `{enlace: "wolmon://…"}`.
 *  - `PUT    /api/v1/admin/equipos/{id}`     cambios: `{nombre, mac, ip?, puerto?}`.
 *  - `DELETE /api/v1/admin/equipos/{id}`     baja.
 *  - `GET    /api/v1/admin/vinculo`          enlace `wolcentral://` de antes (`/api/v1/admin/vinculo.png`: su QR). Desde la
 *                                            1.7 su clave no se acepta: queda por compatibilidad, sin uso en el panel.
 *  - `POST   /api/v1/admin/vinculo/clave`    clave nueva para ese enlace.
 *  - `GET    /api/v1/admin/usuario`          usuario del panel.
 *  - `POST   /api/v1/admin/usuario`          crea o cambia usuario y contraseña (desde una sesión pide `actual`).
 *  - `DELETE /api/v1/admin/sesion`           cierra la sesión del panel con la que se hizo el pedido.
 *  - `GET    /api/v1/admin/actualizacion`    versión actual y disponible, si se actualiza sola, estado.
 *  - `PUT    /api/v1/admin/actualizacion`    `{automatica: true|false}`.
 *  - `POST   /api/v1/admin/actualizacion/buscar`    consulta GitHub ahora.
 *  - `POST   /api/v1/admin/actualizacion/instalar`  baja, verifica la firma e instala (202; se reinicia sola).
 *  - `GET    /api/v1/admin/dispositivos`     dispositivos de todas las personas (sin sus claves), con `admin`,
 *                                            `tieneUsuario` y `unico` (es el único de su persona) para avisar antes.
 *  - `DELETE /api/v1/admin/dispositivos/{id}` saca uno: sus claves dejan de valer. Contesta con [revocado].
 * Grupo de la casa (personas con sus dispositivos; también la administración). Ver [grupo]:
 *  - `GET    /api/v1/grupo`                  `{yo, administro, permisos, tieneUsuario, miembros: [...]}`.
 *  - `PUT    /api/v1/grupo/yo`               `{nombre}`: cada persona cambia su propio nombre.
 *  - `DELETE /api/v1/grupo/yo`               se va de la casa.
 *  - `POST   /api/v1/grupo/yo/usuario`       `{usuario, contrasena}`: crea su usuario (personas de versiones anteriores).
 *  - `PUT    /api/v1/grupo/yo/contrasena`    `{actual, nueva}`.
 *  - `GET    /api/v1/grupo/yo/dispositivos`  sus dispositivos; `DELETE …/{id}` saca uno.
 *  - `POST   /api/v1/grupo/yo/avisos`        clave de avisos para este dispositivo (los de versiones anteriores).
 *  - `GET|POST /api/v1/grupo/invitaciones`   invitaciones pendientes / nueva `{nombre, admin, permisos, venceHoras?}`.
 *  - `DELETE /api/v1/grupo/invitaciones/{id}` la revoca.
 *  - `PUT    /api/v1/grupo/{id}`             `{nombre?, admin?, permisos?}` (sólo administradores).
 *  - `DELETE /api/v1/grupo/{id}`             la saca de la casa (sólo administradores).
 *  - `POST   /api/v1/grupo/{id}/recuperacion` código de recuperación de contraseña (sólo administradores).
 *  - `DELETE /api/v1/grupo/{id}/dispositivos/{id}` saca un dispositivo de esa persona (sólo administradores).
 * Las personas administradoras pueden todo lo de `/api/v1/admin`. La app informa dónde está con `X-Central-Lugar`.
 *  - `GET    /api/v1/novedades[/{id}]`       avisos (PC encendida, incidente crítico, Central desenchufada, llegadas…).
 * Cada persona ve y usa sólo lo que le permiten sus [Permisos]: equipos, Monitor, cámaras y presencia de los demás.
 * Con la clave de avisos de un dispositivo sólo se puede pedir `GET /api/v1/novedades`.
 * Sin credencial (ver [publico]):
 *  - `GET    /api/v1/sesion`                 si ya hay usuario creado.
 *  - `POST   /api/v1/sesion`                 `{usuario, contrasena, recordar}` → `{token, vence}`.
 *  - `POST   /api/v1/vincular`               vínculo automático, sólo con la casa vacía (ver [vincular]).
 *  - `POST   /api/v1/unirse`                 `{codigo, usuario, contrasena, dispositivo}`: entra con una invitación.
 *  - `POST   /api/v1/entrar`                 `{usuario, contrasena, dispositivo}`: suma un dispositivo.
 *  - `POST   /api/v1/recuperar`              `{codigo, contrasena}`: contraseña nueva con un código de recuperación.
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
        val p = if (pedido.rol == Rol.DISPOSITIVO) pedido.conAcceso(presencia(pedido)) else pedido
        if (p.rol == Rol.DISPOSITIVO && p.acceso == null) return Respuesta.error(401, "clave")
        val seg = p.ruta.trim('/').split('/')
        if (seg.size < 3 || seg[0] != "api" || seg[1] != "v1") return Respuesta.error(404, "no_existe")
        // La clave de avisos (la que usa el celular en segundo plano) sólo lee novedades.
        if (p.acceso?.completa == false && seg[2] != "novedades") {
            return Respuesta(403, JSONObject().put("error", "clave_de_avisos").put("detalle", "esta clave sólo sirve para los avisos"))
        }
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
                Respuesta(200, JSONObject().put("nombre", "Central").put("version", version).put("equipos", visibles(p).size))
            }
            seg.size == 3 && seg[2] == "equipos" -> soloGet(p) {
                val lista = coroutineScope { visibles(p).map { async { detalle(it, conEstado = false) } }.awaitAll() }
                Respuesta(200, JSONObject().put("equipos", JSONArray(lista)))
            }
            seg.size == 4 && seg[2] == "equipos" -> soloGet(p) {
                val e = buscar(seg[3]) ?: return@soloGet Respuesta.error(404, "equipo_desconocido")
                if (!p.permisos.equipo(e.id)) return@soloGet sinPermiso()
                Respuesta(200, detalle(e, conEstado = p.permisos.monitor))
            }
            seg.size == 5 && seg[2] == "equipos" && seg[4] == "encender" -> {
                if (p.metodo != "POST") return Respuesta.error(405, "metodo")
                val e = buscar(seg[3]) ?: return Respuesta.error(404, "equipo_desconocido")
                if (!p.permisos.equipo(e.id)) return sinPermiso()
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
    private fun presencia(p: Peticion): Acceso? {
        val a = p.credencial?.let { datos.grupo.validar(it) } ?: return null
        val dicho = p.cabeceras["x-central-lugar"]?.trim()?.lowercase()
        val lugar = when {
            dicho == Dispositivo.CASA || dicho == Dispositivo.AFUERA -> dicho
            !Red.esTailscale(p.ip.hostAddress ?: "") -> Dispositivo.CASA
            else -> null
        }
        return datos.grupo.presente(a.dispositivo.id, lugar)?.let { a.copy(dispositivo = it) } ?: a
    }

    /** Los equipos que puede ver quien pregunta. */
    private fun visibles(p: Peticion): List<Equipo> = datos.equipos.filter { p.permisos.equipo(it.id) }

    /**
     * El grupo de la casa. Cualquier persona (o la administración) ve la lista; cada una maneja lo suyo (`yo`);
     * un administrador invita, cambia nombres, roles y permisos, saca personas o dispositivos y genera códigos de
     * recuperación. Sin el permiso de presencia, la lista no dice dónde está cada uno.
     */
    private fun grupo(p: Peticion, seg: List<String>): Respuesta {
        val yo = p.persona
        if (yo == null && !p.administra) return Respuesta.error(403, "solo_miembros")
        val g = datos.grupo
        return when {
            seg.isEmpty() -> soloGet(p) { Respuesta(200, listaGrupo(p)) }
            seg.firstOrNull() == "yo" -> {
                if (yo == null) return Respuesta.error(403, "solo_miembros")
                lomio(p, yo, seg.drop(1))
            }
            seg.firstOrNull() == "invitaciones" -> {
                if (!p.administra) return Respuesta.error(403, "solo_administracion")
                invitaciones(p, seg.drop(1))
            }
            !p.administra -> Respuesta.error(403, "solo_administracion")
            seg.size == 1 -> when (p.metodo) {
                "PUT" -> {
                    val o = p.json() ?: return invalido("el cuerpo no es JSON")
                    val nombre = if (o.has("nombre")) o.optString("nombre") else null
                    val admin = if (o.has("admin")) o.optBoolean("admin") else null
                    val permisos = if (o.has("permisos")) Permisos.desde(o.optJSONObject("permisos") ?: return invalido("«permisos» no es un objeto")) else null
                    g.cambiar(seg[0], nombre, admin, permisos, origen(p)).fold({ Respuesta(200, publica(it, p, g.dispositivos())) }, ::fallo)
                }
                "DELETE" -> g.sacar(seg[0]).fold({ Respuesta(200, JSONObject().put("revocado", true)) }, ::fallo)
                else -> Respuesta.error(405, "metodo")
            }
            seg.size == 2 && seg[1] == "recuperacion" ->
                if (p.metodo != "POST") Respuesta.error(405, "metodo")
                else g.codigoRecuperacion(seg[0], yo?.id).fold(
                    { (c, codigo) -> Respuesta(201, JSONObject().put("codigo", codigo).put("vence", c.vence).put("persona", c.persona)) },
                    ::fallo,
                )
            seg.size == 3 && seg[1] == "dispositivos" ->
                if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
                else g.sacarDispositivo(seg[2], dePersona = seg[0]).fold(::revocado, ::fallo)
            else -> Respuesta.error(404, "no_existe")
        }
    }

    /** `/api/v1/grupo/yo…`: lo que cada persona maneja de sí misma. */
    private fun lomio(p: Peticion, yo: Persona, seg: List<String>): Respuesta {
        val g = datos.grupo
        return when {
            seg.isEmpty() -> when (p.metodo) {
                "PUT" -> {
                    val o = p.json() ?: return invalido("el cuerpo no es JSON")
                    if (!o.has("nombre")) return invalido("falta «nombre»")
                    g.cambiar(yo.id, nombre = o.optString("nombre")).fold({ Respuesta(200, publica(it, p, g.dispositivos())) }, ::fallo)
                }
                "DELETE" -> g.sacar(yo.id).fold({ Respuesta(200, JSONObject().put("revocado", true)) }, ::fallo)
                else -> Respuesta.error(405, "metodo")
            }
            seg == listOf("usuario") -> {
                if (p.metodo != "POST") return Respuesta.error(405, "metodo")
                val o = p.json() ?: return invalido("el cuerpo no es JSON")
                g.crearUsuario(yo.id, o.optString("usuario"), o.optString("contrasena"))
                    .fold({ Respuesta(200, JSONObject().put("usuario", it.usuario)) }, ::fallo)
            }
            seg == listOf("contrasena") -> {
                if (p.metodo != "PUT") return Respuesta.error(405, "metodo")
                val o = p.json() ?: return invalido("el cuerpo no es JSON")
                g.cambiarContrasena(yo.id, o.optString("actual"), o.optString("nueva"))
                    .fold({ datos.cuenta.cerrarDe(yo.id); Respuesta(200, JSONObject().put("cambiada", true)) }, ::fallo)
            }
            seg == listOf("dispositivos") -> soloGet(p) {
                val actual = p.acceso?.dispositivo?.id
                Respuesta(200, JSONObject().put("dispositivos", JSONArray(g.dispositivosDe(yo.id).map {
                    it.publico().put("este", it.id == actual)
                })))
            }
            seg.size == 2 && seg[0] == "dispositivos" ->
                if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
                else g.sacarDispositivo(seg[1], dePersona = yo.id).fold(::revocado, ::fallo)
            seg == listOf("avisos") -> {
                if (p.metodo != "POST") return Respuesta.error(405, "metodo")
                val d = p.acceso?.dispositivo ?: return Respuesta.error(403, "solo_miembros")
                g.nuevaClaveAvisos(d.id).fold({ Respuesta(200, JSONObject().put("claveAvisos", it)) }, ::fallo)
            }
            else -> Respuesta.error(404, "no_existe")
        }
    }

    /** `/api/v1/grupo/invitaciones…` (sólo administradores). */
    private fun invitaciones(p: Peticion, seg: List<String>): Respuesta {
        val g = datos.grupo
        return when {
            seg.isEmpty() -> when (p.metodo) {
                "GET" -> Respuesta(200, JSONObject().put("invitaciones", JSONArray(g.invitaciones().map { it.publico() })))
                "POST" -> {
                    val o = p.json() ?: return invalido("el cuerpo no es JSON")
                    val horas = o.optLong("venceHoras", Grupo.VIGENCIA_INVITACION / 3_600_000L)
                    g.invitar(
                        o.optString("nombre"), o.optBoolean("admin"), Permisos.desde(o.optJSONObject("permisos")),
                        horas * 3_600_000L, p.persona?.id,
                    ).fold({ (c, codigo) ->
                        Respuesta(201, c.publico().put("codigo", codigo).put("enlace", enlaceInvitacion(codigo)))
                    }, ::fallo)
                }
                else -> Respuesta.error(405, "metodo")
            }
            seg.size == 1 ->
                if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
                else g.revocarInvitacion(seg[0]).fold({ Respuesta(200, JSONObject().put("revocada", true)) }, ::fallo)
            else -> Respuesta.error(404, "no_existe")
        }
    }

    /** `umbral://unirse?v=1&n=<casa>&h=<hosts, Tailscale primero>&p=<puerto>&c=<código>`. */
    private fun enlaceInvitacion(codigo: String): String {
        val c = datos.datosCentral()
        val hosts = c.optJSONArray("hosts") ?: JSONArray()
        val lista = (0 until hosts.length()).map { hosts.getString(it) }.sortedBy { if (Red.esTailscale(it)) 0 else 1 }
        fun cod(t: String) = java.net.URLEncoder.encode(t, "UTF-8")
        return "umbral://unirse?v=1&n=${cod(c.optString("nombre", "Central"))}&h=${cod(lista.joinToString(","))}" +
            "&p=${c.optInt("puerto")}&c=${cod(codigo)}"
    }

    /** El grupo como lo ve quien pregunta. */
    private fun listaGrupo(p: Peticion): JSONObject {
        val g = datos.grupo
        val dispositivos = g.dispositivos()
        val yo = p.persona
        return JSONObject()
            .put("yo", yo?.id ?: JSONObject.NULL)
            .put("administro", p.administra)
            .put("tieneUsuario", yo?.usuario != null)
            .put("usuario", yo?.usuario ?: JSONObject.NULL)
            .put("permisos", p.permisos.json())
            .put("miembros", JSONArray(g.personas().map { publica(it, p, dispositivos) }))
    }

    /**
     * Una persona como la ve quien pregunta: dónde está sólo con permiso de presencia (cada uno se ve a sí mismo);
     * usuario, permisos y dispositivos, sólo los administradores.
     */
    private fun publica(m: Persona, p: Peticion, dispositivos: List<Dispositivo>): JSONObject {
        val g = datos.grupo
        val suyos = dispositivos.filter { it.persona == m.id }
        val ve = p.permisos.presencia || m.id == p.persona?.id
        val o = JSONObject().put("id", m.id).put("nombre", m.nombre).put("admin", m.admin)
            .put("modelo", suyos.maxByOrNull { it.ultimo }?.modelo ?: "")
            .put("lugar", (if (ve) g.lugar(m.id, dispositivos) else null) ?: JSONObject.NULL)
            .put("ultimo", if (ve) g.ultimo(m.id, dispositivos) else JSONObject.NULL)
        if (p.administra) {
            o.put("usuario", m.usuario ?: JSONObject.NULL).put("permisos", m.permisos.json())
                .put("dispositivos", JSONArray(suyos.map { it.publico() }))
        }
        return o
    }

    /**
     * Novedades para los avisos: `GET /api/v1/novedades` (las últimas 20) o `GET /api/v1/novedades/{id}` (las
     * posteriores a esa). Cada persona ve las que le permiten sus permisos y las dirigidas a ella; las marcadas
     * `soloAdmin`, sólo los administradores. Trae `yo` para que el trabajo en segundo plano no tenga que pedir el grupo.
     */
    private fun novedades(p: Peticion, seg: List<String>): Respuesta {
        if (p.persona == null && !p.administra) return Respuesta.error(403, "solo_miembros")
        if (p.metodo != "GET") return Respuesta.error(405, "metodo")
        val n = datos.novedades
        val quien = p.persona
        val lista = when {
            seg.isEmpty() -> n.desde(0, quien).takeLast(20)
            seg.size == 1 -> n.desde(seg[0].toLongOrNull() ?: return invalido("id inválido"), quien)
            else -> return Respuesta.error(404, "no_existe")
        }
        return Respuesta(
            200,
            JSONObject().put("ultimo", n.ultimo()).put("yo", quien?.id ?: JSONObject.NULL)
                .put("novedades", JSONArray(lista.map { it.json() })),
        )
    }

    /**
     * Respuesta al sacar un dispositivo: `{revocado, persona: {id, nombre, admin} | null, sinDispositivos,
     * personaSacada}`. Con `sinDispositivos` (y sin `personaSacada`) la persona sigue en la casa sin ningún dispositivo.
     */
    private fun revocado(r: Revocado): Respuesta = Respuesta(
        200,
        JSONObject().put("revocado", true)
            .put("persona", r.persona?.let { JSONObject().put("id", it.id).put("nombre", it.nombre).put("admin", it.admin) } ?: JSONObject.NULL)
            .put("sinDispositivos", r.sinDispositivos).put("personaSacada", r.personaSacada),
    )

    /** Desde dónde se cambió el rol de alguien, para la novedad. */
    private fun origen(p: Peticion): String = when (p.rol) {
        Rol.PANEL -> "Desde el panel web."
        Rol.ADMIN -> "Con el código de administración de la Central."
        else -> p.persona?.let { "Desde Umbral, por ${it.nombre}." } ?: ""
    }

    private fun grupoIlegible() = Respuesta(503, JSONObject().put("error", Grupo.GRUPO_ILEGIBLE).put("detalle", Grupo.DETALLE_GRUPO_ILEGIBLE))

    private fun sinPermiso() = Respuesta(403, JSONObject().put("error", "sin_permiso").put("detalle", "no tenés permiso para esto"))

    private fun fallo(e: Throwable): Respuesta {
        val f = e as? FalloGrupo ?: return invalido(e.message ?: "pedido inválido")
        val codigo = when (f.codigo) {
            Grupo.DESCONOCIDO -> 404
            Grupo.ULTIMO_ADMIN, Grupo.USUARIO_OCUPADO, Grupo.YA_TIENE_USUARIO, Grupo.DEMASIADAS_INVITACIONES -> 409
            Grupo.CREDENCIALES, Grupo.CODIGO_INVALIDO -> 401
            Grupo.CODIGO_USADO, Grupo.CODIGO_VENCIDO -> 410
            Grupo.CONTRASENA_ACTUAL, Grupo.NECESITA_INVITACION, Grupo.SOLO_ADMINISTRACION -> 403
            Grupo.SIN_USUARIO -> 409
            Grupo.GRUPO_ILEGIBLE -> 503
            else -> 400
        }
        val o = JSONObject().put("error", f.codigo).put("detalle", f.message ?: "")
        f.hasta?.let { o.put("hasta", it) }
        return Respuesta(codigo, o, contarIntento = codigo == 410)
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
        seg == listOf("central") -> soloGet(p) {
            val g = datos.grupo
            Respuesta(200, datos.info().put("grupoIlegible", !g.legible())
                .put("administradoresSinUso", JSONArray(g.administradoresSinUso().map { it.json() }))
                .put("diasSinUso", Grupo.DIAS_SIN_USO))
        }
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
            "GET" -> {
                val persona = (if (p.rol == Rol.PANEL) p.credencial?.let { datos.cuenta.personaDe(it) } else null)?.let { datos.grupo.persona(it) }
                Respuesta(200, JSONObject().put("usuario", persona?.usuario ?: datos.cuenta.usuario ?: JSONObject.NULL)
                    .put("nombre", persona?.nombre ?: JSONObject.NULL).put("persona", persona?.id ?: JSONObject.NULL).put("rol", p.rol.name)
                    .put("personas", datos.grupo.hayAdministradorConUsuario()))
            }
            "POST" -> cambiarUsuario(p)
            else -> Respuesta.error(405, "metodo")
        }
        seg == listOf("dispositivos") -> soloGet(p) {
            val personas = datos.grupo.personas().associateBy { it.id }
            val todos = datos.grupo.dispositivos()
            val cuantos = todos.groupingBy { it.persona }.eachCount()
            Respuesta(200, JSONObject().put("dispositivos", JSONArray(todos.map {
                val dueno = personas[it.persona]
                it.publico().put("persona", it.persona).put("nombre", dueno?.nombre ?: "")
                    .put("admin", dueno?.admin == true).put("tieneUsuario", dueno?.usuario != null)
                    .put("unico", cuantos[it.persona] == 1)
            })))
        }
        seg.size == 2 && seg[0] == "dispositivos" ->
            if (p.metodo != "DELETE") Respuesta.error(405, "metodo")
            else datos.grupo.sacarDispositivo(seg[1]).fold(::revocado, ::fallo)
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
        when (p.ruta.trimEnd('/')) {
            "/api/v1/vincular" -> return vincular(p)
            "/api/v1/unirse" -> return deApp(p) { o, app ->
                datos.grupo.unirse(o.optString("codigo"), o.optString("usuario"), o.optString("contrasena"), o.optString("dispositivo"), app)
                    .fold({ alta(it) }, ::fallo)
            }
            "/api/v1/entrar" -> return deApp(p) { o, app ->
                datos.grupo.entrar(o.optString("usuario"), o.optString("contrasena"), o.optString("dispositivo"), app)
                    .fold({ alta(it) }, ::fallo)
            }
            "/api/v1/recuperar" -> return deApp(p) { o, _ ->
                datos.grupo.recuperar(o.optString("codigo"), o.optString("contrasena"))
                    .fold({ datos.cuenta.cerrarDe(it.id); Respuesta(200, JSONObject().put("usuario", it.usuario)) }, ::fallo)
            }
        }
        if (p.ruta.trimEnd('/') != "/api/v1/sesion") return null
        val c = datos.cuenta
        val g = datos.grupo
        return when (p.metodo) {
            "GET" -> Respuesta(200, JSONObject().put("hayUsuario", c.hayUsuario || g.hayAdministradorConUsuario()))
            "POST" -> {
                val o = p.json() ?: return invalido("el cuerpo no es JSON")
                // Con el grupo ilegible no se sabe quién administra: ni las personas ni la cuenta única de antes.
                if (!g.legible()) return grupoIlegible()
                val usuario = o.optString("usuario")
                val contrasena = o.optString("contrasena")
                val recordar = o.optBoolean("recordar")
                // Desde que alguna persona administradora tiene usuario, se entra con esos usuarios (los de Umbral).
                if (g.hayAdministradorConUsuario()) {
                    return g.verificarAdministrador(usuario, contrasena).fold({ persona ->
                        sesionPanel(c.entrarComo(persona.id, recordar), persona.usuario)
                    }, ::fallo)
                }
                if (!c.hayUsuario) return Respuesta.error(409, "sin_usuario")
                val s = c.entrar(usuario, contrasena, recordar)
                    ?: return Respuesta(401, JSONObject().put("error", "credenciales").put("detalle", "usuario o contraseña incorrectos"))
                // La cuenta única de antes de la 1.7 pasa a la persona administradora más antigua, con el mismo usuario y
                // contraseña; desde ahí cada administrador entra con el suyo.
                val hash = c.hashGuardado()
                val heredera = hash?.let { g.adoptarCuentaPanel(usuario, it) }
                if (heredera != null) {
                    c.olvidar()
                    return sesionPanel(c.entrarComo(heredera.id, recordar), heredera.usuario)
                }
                sesionPanel(s, c.usuario)
            }
            else -> Respuesta.error(405, "metodo")
        }
    }

    private fun sesionPanel(s: Sesion, usuario: String?) =
        Respuesta(200, JSONObject().put("token", s.token).put("vence", s.vence).put("usuario", usuario ?: JSONObject.NULL))

    /**
     * Lo que piden las apps sin clave (vincular, unirse, entrar, recuperar) sólo se atiende si:
     *  - trae `X-Central-App` de una app conocida (un navegador no puede mandarlo sin un preflight que la Central no acepta);
     *  - no trae `Origin` (no viene de una página web).
     * La red ya la controla el servidor: sólo la de casa y Tailscale.
     */
    private inline fun deApp(p: Peticion, f: (JSONObject, String) -> Respuesta): Respuesta {
        if (p.metodo != "POST") return Respuesta.error(405, "metodo")
        val app = p.cabeceras["x-central-app"]?.trim()?.lowercase()
        if (app == null || app !in APPS) return Respuesta.error(400, "app_desconocida")
        if (p.cabeceras.containsKey("origin")) return Respuesta.error(403, "origen_no_permitido")
        val o = p.json() ?: return invalido("el cuerpo no es JSON")
        return f(o, app)
    }

    /** Un dispositivo nuevo: sus dos claves y cómo llegar a la Central. Cuenta para el bloqueo por intentos. */
    private fun alta(a: Alta) = Respuesta(
        201,
        JSONObject().put("clave", a.clave).put("claveAvisos", a.claveAvisos)
            .put("persona", JSONObject().put("id", a.persona.id).put("nombre", a.persona.nombre).put("admin", a.persona.admin)
                .put("usuario", a.persona.usuario ?: JSONObject.NULL))
            // «dispositivo» con el id de la persona: así lo leen las apps anteriores a las personas.
            .put("dispositivo", JSONObject().put("id", a.persona.id).put("nombre", a.persona.nombre).put("admin", a.persona.admin))
            .put("idDispositivo", a.dispositivo.id)
            .put("central", datos.datosCentral()),
        contarIntento = true,
    )

    /**
     * Vínculo automático: el primer celular de una casa vacía se une solo y la administra. Sólo por Tailscale (ver
     * [deApp]). Con la casa ya armada responde 403 `necesita_invitacion`: se entra con una invitación ([Grupo.unirse]).
     */
    private fun vincular(p: Peticion): Respuesta = deApp(p.copiaSinCuerpoVacio()) { o, app ->
        if (!Red.esTailscale(p.ip.hostAddress ?: "")) {
            return@deApp Respuesta(403, JSONObject().put("error", "solo_tailscale").put("detalle", "el vínculo automático es sólo por Tailscale"))
        }
        val usuario = if (o.has("usuario")) o.optString("usuario") else null
        val contrasena = if (o.has("contrasena")) o.optString("contrasena") else null
        datos.grupo.vincular(o.optString("dispositivo"), app, usuario, contrasena).fold({ alta(it) }, ::fallo)
    }

    /** `/vincular` de las apps viejas puede venir sin cuerpo: cuenta como `{}`. */
    private fun Peticion.copiaSinCuerpoVacio(): Peticion =
        if (cuerpo.isBlank()) Peticion(metodo, ruta, ip, rol, "{}", credencial, cabeceras, acceso) else this

    /**
     * Usuario del panel. Con la sesión de una persona administradora, cambia su contraseña (la de Umbral; pide la actual
     * y cierra sus sesiones del panel). Con el QR de la Central, si ya hay administradores con usuario, restablece la
     * contraseña de uno de ellos sin pedir la actual (recuperación). Si no, la cuenta única de antes.
     */
    private fun cambiarUsuario(p: Peticion): Respuesta {
        val o = p.json() ?: return invalido("el cuerpo no es JSON")
        if (!datos.grupo.legible()) return grupoIlegible()
        val c = datos.cuenta
        val g = datos.grupo
        val persona = if (p.rol == Rol.PANEL) p.credencial?.let { c.personaDe(it) } else null
        if (persona != null) {
            return g.cambiarContrasena(persona, o.optString("actual"), o.optString("contrasena")).fold({
                c.cerrarDe(persona)
                Respuesta(200, JSONObject().put("usuario", it.usuario))
            }, ::fallo)
        }
        if (g.hayAdministradorConUsuario()) {
            if (p.rol != Rol.ADMIN) return Respuesta.error(403, "solo_con_la_central")
            return g.restablecerAdministrador(o.optString("usuario"), o.optString("contrasena")).fold({
                c.cerrarDe(it.id)
                Respuesta(200, JSONObject().put("usuario", it.usuario))
            }, ::fallo)
        }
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
