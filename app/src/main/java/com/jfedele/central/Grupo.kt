package com.jfedele.central

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Qué puede ver y usar una persona. [equipos] y [camaras] en null quieren decir «todos» (incluidos los que se agreguen
 * después); un conjunto vacío, «ninguno». Un administrador tiene siempre todos ([TODOS]).
 */
data class Permisos(
    val equipos: Set<String>? = null,
    val monitor: Boolean = true,
    val camaras: Set<String>? = null,
    val presencia: Boolean = true,
) {
    fun equipo(id: String) = equipos == null || id in equipos
    fun camara(id: String) = camaras == null || id in camaras

    fun json(): JSONObject = JSONObject()
        .put("equipos", equipos?.let { JSONArray(it.sorted()) } ?: "todos")
        .put("monitor", monitor)
        .put("camaras", camaras?.let { JSONArray(it.sorted()) } ?: "todas")
        .put("presencia", presencia)

    companion object {
        val TODOS = Permisos()

        /** `{equipos: "todos" | [ids], monitor, camaras: "todas" | [ids], presencia}`; lo que falta, como en [TODOS]. */
        fun desde(o: JSONObject?): Permisos {
            if (o == null) return TODOS
            fun ids(campo: String): Set<String>? = when (val v = o.opt(campo)) {
                is JSONArray -> (0 until v.length()).map { v.optString(it) }.filter { it.isNotBlank() }.toSet()
                else -> null
            }
            return Permisos(ids("equipos"), o.optBoolean("monitor", true), ids("camaras"), o.optBoolean("presencia", true))
        }
    }
}

/**
 * Un miembro de la casa. [usuario] y [hash] (PBKDF2 de la contraseña) son null en las personas que vienen de una
 * versión anterior hasta que crean su usuario. [fallos], [bloqueoHasta] y [bloqueoMs]: bloqueo por intentos fallidos.
 */
data class Persona(
    val id: String,
    val nombre: String,
    val usuario: String? = null,
    val hash: String? = null,
    val admin: Boolean = false,
    val permisos: Permisos = Permisos.TODOS,
    val creada: Long = 0,
    val fallos: Int = 0,
    val bloqueoHasta: Long = 0,
    val bloqueoMs: Long = 0,
) {
    /** Lo que vale de verdad: un administrador tiene todos los permisos. */
    val efectivos: Permisos get() = if (admin) Permisos.TODOS else permisos

    fun json(): JSONObject = JSONObject().put("id", id).put("nombre", nombre)
        .put("usuario", usuario ?: JSONObject.NULL).put("hash", hash ?: JSONObject.NULL).put("admin", admin)
        .put("permisos", permisos.json()).put("creada", creada)
        .put("fallos", fallos).put("bloqueoHasta", bloqueoHasta).put("bloqueoMs", bloqueoMs)

    companion object {
        fun desde(o: JSONObject) = Persona(
            o.getString("id"), o.optString("nombre"),
            usuario = if (o.isNull("usuario")) null else o.optString("usuario").ifBlank { null },
            hash = if (o.isNull("hash")) null else o.optString("hash").ifBlank { null },
            admin = o.optBoolean("admin"), permisos = Permisos.desde(o.optJSONObject("permisos")),
            creada = o.optLong("creada"), fallos = o.optInt("fallos"),
            bloqueoHasta = o.optLong("bloqueoHasta"), bloqueoMs = o.optLong("bloqueoMs"),
        )
    }
}

/**
 * Un celular (o tablet) de una persona. De sus dos claves se guarda sólo el SHA-256: la completa ([hash]) y la de
 * avisos ([hashAvisos]), que sólo sirve para leer novedades. [lugar]: dónde se lo vio por última vez.
 */
data class Dispositivo(
    val id: String,
    val persona: String,
    val modelo: String,
    val app: String,
    val hash: String,
    val hashAvisos: String? = null,
    val creado: Long = 0,
    val ultimo: Long = 0,
    val lugar: String? = null,
) {
    fun json(): JSONObject = publico().put("persona", persona).put("hash", hash).put("hashAvisos", hashAvisos ?: JSONObject.NULL)

    /** Sin los hashes. */
    fun publico(): JSONObject = JSONObject().put("id", id).put("modelo", modelo).put("app", app)
        .put("creado", creado).put("ultimo", ultimo).put("lugar", lugar ?: JSONObject.NULL)

    companion object {
        const val CASA = "casa"
        const val AFUERA = "afuera"

        fun desde(o: JSONObject) = Dispositivo(
            o.getString("id"), o.getString("persona"), o.optString("modelo"), o.optString("app"), o.getString("hash"),
            hashAvisos = if (o.isNull("hashAvisos")) null else o.optString("hashAvisos").ifBlank { null },
            creado = o.optLong("creado"), ultimo = o.optLong("ultimo"),
            lugar = o.optString("lugar").takeIf { it == CASA || it == AFUERA },
        )
    }
}

/**
 * Un código de un solo uso: una invitación ([INVITACION], con nombre, rol y permisos de quien se va a unir) o una
 * recuperación de contraseña ([RECUPERACION], para [persona]). Del código se guarda sólo el SHA-256.
 */
data class Codigo(
    val id: String,
    val tipo: String,
    val hash: String,
    val nombre: String = "",
    val admin: Boolean = false,
    val permisos: Permisos = Permisos.TODOS,
    val persona: String? = null,
    val creado: Long = 0,
    val vence: Long = 0,
    val creadoPor: String? = null,
    val usado: Long? = null,
    val usadoPor: String? = null,
) {
    fun json(): JSONObject = publico().put("hash", hash).put("usado", usado ?: JSONObject.NULL)

    /** Para la administración: sin el hash. */
    fun publico(): JSONObject = JSONObject().put("id", id).put("tipo", tipo).put("nombre", nombre).put("admin", admin)
        .put("permisos", permisos.json()).put("persona", persona ?: JSONObject.NULL).put("creado", creado)
        .put("vence", vence).put("creadoPor", creadoPor ?: JSONObject.NULL).put("usadoPor", usadoPor ?: JSONObject.NULL)

    companion object {
        const val INVITACION = "invitacion"
        const val RECUPERACION = "recuperacion"

        fun desde(o: JSONObject) = Codigo(
            o.getString("id"), o.getString("tipo"), o.getString("hash"), o.optString("nombre"), o.optBoolean("admin"),
            Permisos.desde(o.optJSONObject("permisos")),
            persona = if (o.isNull("persona")) null else o.optString("persona").ifBlank { null },
            creado = o.optLong("creado"), vence = o.optLong("vence"),
            creadoPor = if (o.isNull("creadoPor")) null else o.optString("creadoPor").ifBlank { null },
            usado = if (o.isNull("usado") || !o.has("usado")) null else o.optLong("usado"),
            usadoPor = if (o.isNull("usadoPor")) null else o.optString("usadoPor").ifBlank { null },
        )
    }
}

/** Quién hizo un pedido: la persona, desde qué dispositivo y si con la clave completa o con la de avisos. */
data class Acceso(val persona: Persona, val dispositivo: Dispositivo, val completa: Boolean) {
    val administra: Boolean get() = completa && persona.admin
}

/** Un dispositivo nuevo y sus dos claves (la única vez que se ven en claro). */
data class Alta(val persona: Persona, val dispositivo: Dispositivo, val clave: String, val claveAvisos: String)

/**
 * Qué pasó al sacar un dispositivo: de quién era, si esa persona se quedó sin dispositivos y si se fue de la casa
 * (las personas sin usuario se van con su último dispositivo: no podrían volver a entrar).
 */
data class Revocado(val persona: Persona?, val sinDispositivos: Boolean, val personaSacada: Boolean)

/**
 * Una persona que administra pero que nadie parece estar usando: [SIN_DISPOSITIVOS] o [SIN_USO] (ninguno de sus
 * dispositivos se usó en [Grupo.DIAS_SIN_USO] días). Suele ser un registro viejo (por ejemplo, un celular que se volvió a
 * vincular en la 1.6): sigue administrando y cuenta para «el último administrador».
 */
data class AdministradorSinUso(val persona: Persona, val motivo: String, val ultimo: Long) {
    fun json(): JSONObject = JSONObject().put("id", persona.id).put("nombre", persona.nombre)
        .put("usuario", persona.usuario ?: JSONObject.NULL).put("motivo", motivo).put("ultimo", ultimo)

    companion object {
        const val SIN_DISPOSITIVOS = "sin_dispositivos"
        const val SIN_USO = "sin_uso"
    }
}

/** Por qué no se pudo: [codigo] es el error de la API (`usuario_ocupado`, `invitacion_vencida`…). */
class FalloGrupo(val codigo: String, detalle: String, val hasta: Long? = null) : Exception(detalle)

interface GuardaGrupo {
    /** `{personas, dispositivos, codigos}` en un solo JSON, para escribirlo de una vez. */
    var grupo: String?
    /** La lista de dispositivos de las versiones anteriores a la 1.7 (una por miembro): se migra una vez. */
    var dispositivos: String?
    /** Copia de [grupo] cuando no se pudo leer, para no perderlo (ver [Grupo.ilegible]). */
    var grupoIlegible: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") v) {}
}

/**
 * El grupo de la casa: personas, sus dispositivos y los códigos (invitaciones y recuperaciones).
 *
 * - Siempre hay al menos un administrador mientras haya personas: la primera lo es, y no se puede quitar ni sacar
 *   del grupo al último si quedan otras.
 * - Con la casa vacía, el primer celular se une solo ([vincular]); después, sólo con una invitación ([unirse]).
 * - Una persona suma dispositivos con su usuario y contraseña ([entrar]).
 */
class Grupo(
    private val g: GuardaGrupo,
    private val reloj: () -> Long = System::currentTimeMillis,
    /** Dónde anotar llegadas, salidas, personas nuevas… (null en las pruebas que no las miran). */
    private val novedades: Novedades? = null,
    private val iteraciones: Int = Contrasenas.ITERACIONES,
) {
    private data class Estado(val personas: List<Persona>, val dispositivos: List<Dispositivo>, val codigos: List<Codigo>)

    /**
     * El grupo guardado no se pudo leer (por ejemplo, una escritura cortada). No es una casa vacía: no se reconoce a
     * nadie, `/vincular` contesta 503 [GRUPO_ILEGIBLE] (si no, el primero que llegara por Tailscale pasaría a
     * administrar), no se escribe nada encima del original y se guarda una copia del texto en
     * [GuardaGrupo.grupoIlegible]. El panel lo muestra (`grupoIlegible` en `/api/v1/admin/central`). Si el texto
     * vuelve a poder leerse, todo sigue como antes.
     */
    @Volatile var ilegible: Boolean = false
        private set

    // ---------------------------------------------------------------- lectura y escritura

    private fun leer(): Estado {
        val texto = g.grupo
        if (texto == null) {
            ilegible = false
            val migrado = migrar(g.dispositivos)
            if (migrado.personas.isNotEmpty()) guardar(migrado)
            return migrado
        }
        val leido = runCatching {
            val o = JSONObject(texto)
            fun <T> lista(campo: String, f: (JSONObject) -> T): List<T> {
                val a = o.optJSONArray(campo) ?: JSONArray()
                return (0 until a.length()).mapNotNull { runCatching { f(a.getJSONObject(it)) }.getOrNull() }
            }
            Estado(lista("personas", Persona::desde), lista("dispositivos", Dispositivo::desde), lista("codigos", Codigo::desde))
        }.getOrNull()
        if (leido == null) {
            if (g.grupoIlegible != texto) g.grupoIlegible = texto
            ilegible = true
            return Estado(emptyList(), emptyList(), emptyList())
        }
        ilegible = false
        return leido.conAdministrador()
    }

    private fun guardar(e: Estado) {
        // Con el grupo ilegible no se escribe nada: pisaría el original (que quizás se pueda arreglar).
        if (ilegible) throw FalloGrupo(GRUPO_ILEGIBLE, DETALLE_GRUPO_ILEGIBLE)
        g.grupo = JSONObject()
            .put("personas", JSONArray(e.personas.map { it.json() }))
            .put("dispositivos", JSONArray(e.dispositivos.map { it.json() }))
            .put("codigos", JSONArray(e.codigos.map { it.json() }))
            .toString()
    }

    /** Si una versión vieja dejó personas sin ningún administrador, la más antigua pasa a serlo. */
    private fun Estado.conAdministrador(): Estado {
        if (personas.isEmpty() || personas.any { it.admin }) return this
        val primera = personas.minBy { it.creada }.id
        return copy(personas = personas.map { if (it.id == primera) it.copy(admin = true) else it })
    }

    /**
     * Hasta la 1.6 cada miembro era un dispositivo con su clave. Cada uno pasa a ser una persona sin usuario con ese
     * único dispositivo, que conserva su clave como clave completa (la de avisos se pide después).
     */
    private fun migrar(viejo: String?): Estado {
        val a = runCatching { JSONArray(viejo ?: "[]") }.getOrDefault(JSONArray())
        val personas = mutableListOf<Persona>()
        val dispositivos = mutableListOf<Dispositivo>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val hash = o.optString("hash")
            if (id.isBlank() || hash.isBlank()) continue
            val modelo = o.optString("modelo").ifBlank { o.optString("nombre") }.ifBlank { "Celular" }
            personas += Persona(id, o.optString("nombre").ifBlank { modelo }, admin = o.optBoolean("admin"), creada = o.optLong("creado"))
            dispositivos += Dispositivo(
                UUID.randomUUID().toString(), id, modelo, o.optString("app"), hash,
                creado = o.optLong("creado"), ultimo = o.optLong("ultimo"),
                lugar = o.optString("lugar").takeIf { it == Dispositivo.CASA || it == Dispositivo.AFUERA },
            )
        }
        return Estado(personas, dispositivos, emptyList()).conAdministrador()
    }

    // ---------------------------------------------------------------- consultas

    @Synchronized fun personas(): List<Persona> = leer().personas
    @Synchronized fun dispositivos(): List<Dispositivo> = leer().dispositivos
    @Synchronized fun persona(id: String): Persona? = leer().personas.firstOrNull { it.id == id }
    @Synchronized fun dispositivosDe(persona: String): List<Dispositivo> = leer().dispositivos.filter { it.persona == persona }
    @Synchronized fun vacia(): Boolean = leer().personas.isEmpty()

    /** Si el grupo guardado se puede leer (ver [ilegible]). */
    @Synchronized fun legible(): Boolean { leer(); return !ilegible }

    /** Invitaciones sin usar y sin vencer. */
    @Synchronized
    fun invitaciones(): List<Codigo> = leer().codigos.filter { it.tipo == Codigo.INVITACION && it.usado == null && it.vence > reloj() }

    /**
     * Dónde está una persona: lo que dijo el último de sus dispositivos que lo informó (el que se usó por última vez
     * es el que tiene encima; una tablet que quedó en casa no la deja «en casa» para siempre).
     */
    fun lugar(persona: String, dispositivos: List<Dispositivo>): String? =
        dispositivos.filter { it.persona == persona && it.lugar != null }.maxByOrNull { it.ultimo }?.lugar

    fun ultimo(persona: String, dispositivos: List<Dispositivo>): Long =
        dispositivos.filter { it.persona == persona }.maxOfOrNull { it.ultimo } ?: 0L

    /**
     * Quién usa esta clave (completa o de avisos), o null. Anota el último acceso del dispositivo como mucho una vez
     * por minuto, para no escribir de más.
     */
    @Synchronized
    fun validar(clave: String): Acceso? {
        val h = Contrasenas.sha256(clave)
        val e = leer()
        var completa = true
        val d = e.dispositivos.firstOrNull { Contrasenas.iguales(it.hash, h) }
            ?: e.dispositivos.firstOrNull { it.hashAvisos != null && Contrasenas.iguales(it.hashAvisos, h) }?.also { completa = false }
            ?: return null
        val p = e.personas.firstOrNull { it.id == d.persona } ?: return null
        val ahora = reloj()
        if (ahora - d.ultimo > 60_000) {
            val nuevo = d.copy(ultimo = ahora)
            guardar(e.copy(dispositivos = e.dispositivos.map { if (it.id == d.id) nuevo else it }))
            return Acceso(p, nuevo, completa)
        }
        return Acceso(p, d, completa)
    }

    // ---------------------------------------------------------------- entrar al grupo

    /**
     * Vínculo automático (sólo con la casa vacía): el primer celular crea la primera persona, que administra.
     * Con [usuario] y [contrasena] queda con usuario; sin ellos (apps anteriores), lo crea después.
     */
    @Synchronized
    fun vincular(modelo: String, app: String, usuario: String? = null, contrasena: String? = null): Result<Alta> = runCatching {
        val e = leer()
        if (ilegible) throw FalloGrupo(GRUPO_ILEGIBLE, DETALLE_GRUPO_ILEGIBLE)
        if (e.personas.isNotEmpty()) throw FalloGrupo(NECESITA_INVITACION, "la casa ya tiene miembros: pedile una invitación a un administrador")
        val cred = if (usuario != null || contrasena != null) credenciales(e, usuario.orEmpty(), contrasena.orEmpty()) else null
        val m = limpiarModelo(modelo)
        val p = Persona(UUID.randomUUID().toString(), m, cred?.first, cred?.second, admin = true, creada = reloj())
        alta(e, p, m, app).also {
            novedades?.anotar("miembro_nuevo", "${p.nombre} se unió a la casa", "Es el primero: administra la casa.", miembro = p.id)
        }
    }

    /** Se une con una invitación: crea la persona con el rol y los permisos que eligió el administrador. */
    @Synchronized
    fun unirse(codigo: String, usuario: String, contrasena: String, modelo: String, app: String): Result<Alta> = runCatching {
        val e = leer()
        val c = codigoValido(e, codigo, Codigo.INVITACION)
        // Usuario y contraseña se revisan antes de gastar el código: si no sirven, el invitado puede corregirlos.
        val (u, h) = credenciales(e, usuario, contrasena)
        val ahora = reloj()
        val p = Persona(UUID.randomUUID().toString(), c.nombre, u, h, c.admin, c.permisos, creada = ahora)
        val conCodigo = e.copy(codigos = e.codigos.map { if (it.id == c.id) it.copy(usado = ahora, usadoPor = p.id) else it })
        alta(conCodigo, p, limpiarModelo(modelo), app).also {
            val quien = c.creadoPor?.let { id -> e.personas.firstOrNull { it.id == id }?.nombre }
            novedades?.anotar(
                "miembro_nuevo", "${p.nombre} se unió a la casa",
                if (quien != null) "Usó la invitación de $quien." else "Usó una invitación.", miembro = p.id,
            )
        }
    }

    /** Suma un dispositivo a una persona con su usuario y contraseña. */
    @Synchronized
    fun entrar(usuario: String, contrasena: String, modelo: String, app: String): Result<Alta> = runCatching {
        val e = leer()
        val p = verificar(e, usuario, contrasena)
        val m = limpiarModelo(modelo)
        alta(leer(), p, m, app).also {
            novedades?.anotar(
                "dispositivo_nuevo", "Entraste desde un dispositivo nuevo", "$m. Si no fuiste vos, cambiá tu contraseña y sacalo de tus dispositivos.",
                nivel = Novedad.AVISO, para = p.id,
            )
            if (!p.admin) novedades?.anotar(
                "dispositivo_nuevo", "${p.nombre} entró desde un dispositivo nuevo", m, soloAdmin = true, miembro = p.id,
            )
        }
    }

    /** Con un código de recuperación, define una contraseña nueva. */
    @Synchronized
    fun recuperar(codigo: String, contrasena: String): Result<Persona> = runCatching {
        val e = leer()
        val c = codigoValido(e, codigo, Codigo.RECUPERACION)
        Contrasenas.problema(contrasena)?.let { throw FalloGrupo(CONTRASENA_DEBIL, it) }
        val p = e.personas.firstOrNull { it.id == c.persona } ?: throw FalloGrupo(DESCONOCIDO, "la persona ya no está en la casa")
        if (p.usuario == null) throw FalloGrupo(SIN_USUARIO, "esa persona todavía no creó su usuario")
        val ahora = reloj()
        val nueva = p.copy(hash = Contrasenas.hash(contrasena, iteraciones), fallos = 0, bloqueoHasta = 0, bloqueoMs = 0)
        guardar(e.copy(
            personas = e.personas.map { if (it.id == p.id) nueva else it },
            codigos = e.codigos.map { if (it.id == c.id) it.copy(usado = ahora, usadoPor = p.id) else it },
        ))
        novedades?.anotar("contrasena_cambiada", "Cambiaste tu contraseña", "Con un código de recuperación.", para = p.id)
        nueva
    }

    // ---------------------------------------------------------------- panel web

    /** Si alguna persona administradora ya tiene usuario: desde ahí el panel se entra con esos usuarios. */
    @Synchronized
    fun hayAdministradorConUsuario(): Boolean = leer().personas.any { it.admin && it.usuario != null && it.hash != null }

    /** Usuario y contraseña de una persona administradora, con el mismo bloqueo por intentos que [entrar]. */
    @Synchronized
    fun verificarAdministrador(usuario: String, contrasena: String): Result<Persona> = runCatching {
        val p = verificar(leer(), usuario, contrasena)
        if (!p.admin) throw FalloGrupo(SOLO_ADMINISTRACION, "el panel es sólo para quienes administran la casa")
        p
    }

    /**
     * La cuenta única del panel (anterior a la 1.7) pasa a la persona administradora más antigua que todavía no tiene
     * usuario, con el mismo usuario y la misma contraseña. Null si no hay a quién pasarla o el usuario ya está tomado.
     */
    @Synchronized
    fun adoptarCuentaPanel(usuario: String, hash: String): Persona? {
        val e = leer()
        val u = usuario.trim().lowercase()
        if (!USUARIO.matches(u) || e.personas.any { it.usuario == u }) return null
        val p = e.personas.filter { it.admin && it.usuario == null }.minByOrNull { it.creada } ?: return null
        val nueva = p.copy(usuario = u, hash = hash)
        guardar(e.copy(personas = e.personas.map { if (it.id == p.id) nueva else it }))
        return nueva
    }

    /**
     * Contraseña nueva para una persona administradora sin pedir la actual: sólo con la clave de administración del QR
     * (tener el celular de la Central en la mano), para cuando el último administrador la olvidó.
     */
    @Synchronized
    fun restablecerAdministrador(usuario: String, contrasena: String): Result<Persona> = runCatching {
        val e = leer()
        val u = usuario.trim().lowercase()
        val p = e.personas.firstOrNull { it.usuario == u && it.admin } ?: throw FalloGrupo(DESCONOCIDO, "no hay un administrador con ese usuario")
        Contrasenas.problema(contrasena)?.let { throw FalloGrupo(CONTRASENA_DEBIL, it) }
        val nueva = p.copy(hash = Contrasenas.hash(contrasena, iteraciones), fallos = 0, bloqueoHasta = 0, bloqueoMs = 0)
        guardar(e.copy(personas = e.personas.map { if (it.id == p.id) nueva else it }))
        novedades?.anotar("contrasena_cambiada", "Cambiaron tu contraseña", "Desde la Central, con su código de administración.", para = p.id)
        nueva
    }

    // ---------------------------------------------------------------- lo de cada persona

    /** Una persona que viene de una versión anterior crea su usuario y contraseña (una sola vez). */
    @Synchronized
    fun crearUsuario(persona: String, usuario: String, contrasena: String): Result<Persona> = runCatching {
        val e = leer()
        val p = e.personas.firstOrNull { it.id == persona } ?: throw FalloGrupo(DESCONOCIDO, "no está en la casa")
        if (p.usuario != null) throw FalloGrupo(YA_TIENE_USUARIO, "ya tenés usuario: para cambiar la contraseña usá «actual» y «nueva»")
        val (u, h) = credenciales(e, usuario, contrasena)
        val nueva = p.copy(usuario = u, hash = h)
        guardar(e.copy(personas = e.personas.map { if (it.id == p.id) nueva else it }))
        nueva
    }

    @Synchronized
    fun cambiarContrasena(persona: String, actual: String, nueva: String): Result<Persona> = runCatching {
        val e = leer()
        val p = e.personas.firstOrNull { it.id == persona } ?: throw FalloGrupo(DESCONOCIDO, "no está en la casa")
        val h = p.hash ?: throw FalloGrupo(SIN_USUARIO, "primero creá tu usuario")
        if (!Contrasenas.verificar(actual, h)) throw FalloGrupo(CONTRASENA_ACTUAL, "la contraseña actual no es correcta")
        Contrasenas.problema(nueva)?.let { throw FalloGrupo(CONTRASENA_DEBIL, it) }
        val n = p.copy(hash = Contrasenas.hash(nueva, iteraciones))
        guardar(e.copy(personas = e.personas.map { if (it.id == p.id) n else it }))
        novedades?.anotar("contrasena_cambiada", "Cambiaste tu contraseña", "Si no fuiste vos, avisale a un administrador.", para = p.id)
        n
    }

    /**
     * Le da clave de avisos a un dispositivo que no la tiene (los que vienen de una versión anterior). Devuelve la
     * clave nueva; la anterior deja de valer.
     */
    @Synchronized
    fun nuevaClaveAvisos(dispositivo: String): Result<String> = runCatching {
        val e = leer()
        val d = e.dispositivos.firstOrNull { it.id == dispositivo } ?: throw FalloGrupo(DESCONOCIDO, "dispositivo desconocido")
        val clave = Contrasenas.nueva()
        guardar(e.copy(dispositivos = e.dispositivos.map { if (it.id == d.id) it.copy(hashAvisos = Contrasenas.sha256(clave)) else it }))
        clave
    }

    /** Anota dónde está el dispositivo ([lugar] null = no se sabe: sólo cuenta el acceso). Devuelve cómo quedó. */
    @Synchronized
    fun presente(dispositivo: String, lugar: String?): Dispositivo? {
        val e = leer()
        val d = e.dispositivos.firstOrNull { it.id == dispositivo } ?: return null
        val ahora = reloj()
        val nuevoLugar = lugar ?: d.lugar
        if (nuevoLugar == d.lugar && ahora - d.ultimo <= 60_000) return d
        val antes = lugar(d.persona, e.dispositivos)
        val nuevo = d.copy(lugar = nuevoLugar, ultimo = ahora)
        val dispositivos = e.dispositivos.map { if (it.id == d.id) nuevo else it }
        guardar(e.copy(dispositivos = dispositivos))
        val despues = lugar(d.persona, dispositivos)
        // Llegó o se fue: sólo si antes se sabía dónde estaba (el primer dato no es una llegada).
        val p = e.personas.firstOrNull { it.id == d.persona }
        if (p != null && antes != null && despues != null && antes != despues) {
            val llego = despues == Dispositivo.CASA
            novedades?.anotar(
                if (llego) "llego" else "salio",
                if (llego) "${p.nombre} llegó a casa" else "${p.nombre} salió de casa",
                if (llego) "Su celular se conectó al Wi-Fi de casa." else "Su celular ya no está en el Wi-Fi de casa.",
                miembro = p.id, clave = "lugar:${p.id}", silencioMs = 10 * 60_000, objeto = Novedad.LUGAR,
            )
        }
        return nuevo
    }

    // ---------------------------------------------------------------- administración

    /**
     * Cambia nombre, rol y/o permisos. Falla con [ULTIMO_ADMIN] si dejaría la casa sin administradores. Un cambio de
     * rol queda en las novedades de los administradores; [origen] dice desde dónde se hizo (por ejemplo, «Desde la
     * pantalla de la Central.»).
     */
    @Synchronized
    fun cambiar(
        id: String, nombre: String? = null, admin: Boolean? = null, permisos: Permisos? = null, origen: String? = null,
    ): Result<Persona> = runCatching {
        val e = leer()
        val p = e.personas.firstOrNull { it.id == id } ?: throw FalloGrupo(DESCONOCIDO, "no está en la casa")
        if (admin == false && p.admin && e.personas.count { it.admin } == 1) throw FalloGrupo(ULTIMO_ADMIN, DETALLE_ULTIMO_ADMIN)
        val n = nombre?.trim()?.take(40)
        if (nombre != null && n.isNullOrEmpty()) throw FalloGrupo(DATOS_INVALIDOS, "el nombre no puede quedar vacío")
        val nueva = p.copy(nombre = n ?: p.nombre, admin = admin ?: p.admin, permisos = permisos ?: p.permisos)
        guardar(e.copy(personas = e.personas.map { if (it.id == id) nueva else it }))
        if (nueva.admin != p.admin) {
            novedades?.anotar(
                "rol_cambiado",
                if (nueva.admin) "${nueva.nombre} ahora administra la casa" else "${nueva.nombre} ya no administra la casa",
                origen.orEmpty(), soloAdmin = true, miembro = id,
            )
        }
        nueva
    }

    /**
     * Administradores sin dispositivos o sin uso hace más de [DIAS_SIN_USO] días (ver [AdministradorSinUso]), del que
     * hace más tiempo que no se usa al más reciente.
     */
    @Synchronized
    fun administradoresSinUso(): List<AdministradorSinUso> {
        val e = leer()
        val ahora = reloj()
        return e.personas.filter { it.admin }.mapNotNull { p ->
            val suyos = e.dispositivos.filter { it.persona == p.id }
            val ultimo = suyos.maxOfOrNull { it.ultimo } ?: 0L
            when {
                suyos.isEmpty() -> AdministradorSinUso(p, AdministradorSinUso.SIN_DISPOSITIVOS, 0L)
                ahora - ultimo > DIAS_SIN_USO * DIA -> AdministradorSinUso(p, AdministradorSinUso.SIN_USO, ultimo)
                else -> null
            }
        }.sortedBy { it.ultimo }
    }

    /**
     * Saca a una persona de la casa (todos sus dispositivos dejan de entrar). No se puede sacar al último administrador
     * si quedan otras personas. Lo usa un administrador y también cada persona para irse.
     */
    @Synchronized
    fun sacar(id: String): Result<Unit> = runCatching {
        val e = leer()
        val p = e.personas.firstOrNull { it.id == id } ?: throw FalloGrupo(DESCONOCIDO, "no está en la casa")
        if (p.admin && e.personas.size > 1 && e.personas.count { it.admin } == 1) throw FalloGrupo(ULTIMO_ADMIN, DETALLE_ULTIMO_ADMIN)
        guardar(e.copy(
            personas = e.personas.filterNot { it.id == id },
            dispositivos = e.dispositivos.filterNot { it.persona == id },
            codigos = e.codigos.filterNot { it.tipo == Codigo.RECUPERACION && it.persona == id },
        ))
    }

    /**
     * Saca un dispositivo: su clave deja de valer. Si era el último de una persona sin usuario (que no podría volver a
     * entrar), se va la persona entera, con las mismas reglas que [sacar]. Si era el último de una persona con usuario,
     * la persona queda sin dispositivos (y, si administraba, sigue administrando): [Revocado.sinDispositivos] lo dice
     * para que quien revoca decida si también la saca.
     */
    @Synchronized
    fun sacarDispositivo(id: String, dePersona: String? = null): Result<Revocado> = runCatching {
        val e = leer()
        val d = e.dispositivos.firstOrNull { it.id == id && (dePersona == null || it.persona == dePersona) }
            ?: throw FalloGrupo(DESCONOCIDO, "dispositivo desconocido")
        val p = e.personas.firstOrNull { it.id == d.persona }
        val ultimo = e.dispositivos.count { it.persona == d.persona } == 1
        if (p != null && p.usuario == null && ultimo) {
            sacar(p.id).getOrThrow()
            Revocado(p, sinDispositivos = true, personaSacada = true)
        } else {
            guardar(e.copy(dispositivos = e.dispositivos.filterNot { it.id == id }))
            Revocado(p, sinDispositivos = ultimo, personaSacada = false)
        }
    }

    /** Invitación nueva: devuelve el código (la única vez que se ve en claro). Como mucho [MAX_INVITACIONES] pendientes. */
    @Synchronized
    fun invitar(nombre: String, admin: Boolean, permisos: Permisos, venceEnMs: Long, por: String?): Result<Pair<Codigo, String>> = runCatching {
        val e = limpiar(leer())
        val n = nombre.trim().take(40)
        if (n.isEmpty()) throw FalloGrupo(DATOS_INVALIDOS, "falta el nombre de la persona que invitás")
        if (venceEnMs !in MIN_VIGENCIA..MAX_VIGENCIA) throw FalloGrupo(DATOS_INVALIDOS, "la invitación vence entre 1 hora y 7 días")
        if (e.codigos.count { it.tipo == Codigo.INVITACION && it.usado == null } >= MAX_INVITACIONES) {
            throw FalloGrupo(DEMASIADAS_INVITACIONES, "hay $MAX_INVITACIONES invitaciones sin usar: revocá alguna")
        }
        val codigo = Contrasenas.nueva()
        val ahora = reloj()
        val c = Codigo(
            UUID.randomUUID().toString(), Codigo.INVITACION, Contrasenas.sha256(codigo), n, admin,
            if (admin) Permisos.TODOS else permisos, creado = ahora, vence = ahora + venceEnMs, creadoPor = por,
        )
        guardar(e.copy(codigos = e.codigos + c))
        c to codigo
    }

    /** Código de recuperación de contraseña para [persona] (reemplaza al anterior si había). Vence en 48 h. */
    @Synchronized
    fun codigoRecuperacion(persona: String, por: String?): Result<Pair<Codigo, String>> = runCatching {
        val e = limpiar(leer())
        val p = e.personas.firstOrNull { it.id == persona } ?: throw FalloGrupo(DESCONOCIDO, "no está en la casa")
        if (p.usuario == null) throw FalloGrupo(SIN_USUARIO, "esa persona todavía no creó su usuario")
        val codigo = Contrasenas.nueva()
        val ahora = reloj()
        val c = Codigo(
            UUID.randomUUID().toString(), Codigo.RECUPERACION, Contrasenas.sha256(codigo), p.nombre, persona = p.id,
            creado = ahora, vence = ahora + VIGENCIA_RECUPERACION, creadoPor = por,
        )
        guardar(e.copy(codigos = e.codigos.filterNot { it.tipo == Codigo.RECUPERACION && it.persona == p.id } + c))
        c to codigo
    }

    @Synchronized
    fun revocarInvitacion(id: String): Result<Unit> = runCatching {
        val e = leer()
        if (e.codigos.none { it.id == id && it.tipo == Codigo.INVITACION && it.usado == null }) {
            throw FalloGrupo(DESCONOCIDO, "invitación desconocida")
        }
        guardar(e.copy(codigos = e.codigos.filterNot { it.id == id }))
    }

    // ---------------------------------------------------------------- internos

    private fun alta(e: Estado, p: Persona, modelo: String, app: String): Alta {
        val clave = Contrasenas.nueva()
        val avisos = Contrasenas.nueva()
        val ahora = reloj()
        val d = Dispositivo(
            UUID.randomUUID().toString(), p.id, modelo, app, Contrasenas.sha256(clave), Contrasenas.sha256(avisos), ahora, ahora,
        )
        val personas = if (e.personas.any { it.id == p.id }) e.personas.map { if (it.id == p.id) p else it } else e.personas + p
        guardar(e.copy(personas = personas, dispositivos = e.dispositivos + d))
        return Alta(p, d, clave, avisos)
    }

    /** Usuario normalizado y hash de la contraseña, o el problema. */
    private fun credenciales(e: Estado, usuario: String, contrasena: String): Pair<String, String> {
        val u = usuario.trim().lowercase()
        if (!USUARIO.matches(u)) throw FalloGrupo(USUARIO_INVALIDO, "el usuario va de 3 a 32 letras minúsculas, números, punto, guion o guion bajo")
        if (e.personas.any { it.usuario == u }) throw FalloGrupo(USUARIO_OCUPADO, "ese usuario ya existe en la casa")
        Contrasenas.problema(contrasena)?.let { throw FalloGrupo(CONTRASENA_DEBIL, it) }
        return u to Contrasenas.hash(contrasena, iteraciones)
    }

    /** Hash de una contraseña que nadie tiene, para gastar con un usuario inexistente el mismo tiempo que con uno real. */
    private val hashFicticio: String by lazy { Contrasenas.hash(Contrasenas.nueva(), iteraciones) }

    /**
     * La persona de ese usuario si la contraseña es correcta. Cinco fallos seguidos la bloquean 15 minutos, y cada
     * bloqueo siguiente dura el doble (hasta 24 h); entrar bien vuelve a empezar.
     *
     * Un usuario inexistente, uno bloqueado y una contraseña mala contestan exactamente igual ([CREDENCIALES], mismo
     * mensaje) y tardan lo mismo (siempre se calcula el PBKDF2, contra el hash ficticio si no hay usuario): así no se
     * puede saber qué usuarios existen. El bloqueo vale aunque la contraseña sea la buena; a la persona se le avisa
     * con la novedad `intentos_fallidos` cuando se la bloquea.
     */
    private fun verificar(e: Estado, usuario: String, contrasena: String): Persona {
        val u = usuario.trim().lowercase()
        val p = e.personas.firstOrNull { it.usuario == u && it.hash != null }
        val ahora = reloj()
        val correcta = Contrasenas.verificar(contrasena, p?.hash ?: hashFicticio)
        if (p == null || p.bloqueoHasta > ahora) throw FalloGrupo(CREDENCIALES, "usuario o contraseña incorrectos")
        if (correcta) {
            val ok = p.copy(fallos = 0, bloqueoMs = 0, bloqueoHasta = 0)
            if (ok != p) guardar(e.copy(personas = e.personas.map { if (it.id == p.id) ok else it }))
            return ok
        }
        var fallida = p.copy(fallos = p.fallos + 1)
        if (fallida.fallos >= FALLOS_BLOQUEO) {
            val dura = if (p.bloqueoMs == 0L) BLOQUEO_INICIAL else (p.bloqueoMs * 2).coerceAtMost(BLOQUEO_MAXIMO)
            fallida = fallida.copy(fallos = 0, bloqueoMs = dura, bloqueoHasta = ahora + dura)
            novedades?.anotar(
                "intentos_fallidos", "Hubo intentos fallidos de entrar con tu usuario",
                "Lo bloqueé por ${dura / 60_000} minutos. Si no fuiste vos, cambiá tu contraseña.",
                nivel = Novedad.AVISO, para = p.id,
            )
        }
        guardar(e.copy(personas = e.personas.map { if (it.id == p.id) fallida else it }))
        throw FalloGrupo(CREDENCIALES, "usuario o contraseña incorrectos")
    }

    private fun codigoValido(e: Estado, codigo: String, tipo: String): Codigo {
        val h = Contrasenas.sha256(codigo)
        val c = e.codigos.firstOrNull { it.tipo == tipo && Contrasenas.iguales(it.hash, h) }
            ?: throw FalloGrupo(CODIGO_INVALIDO, if (tipo == Codigo.INVITACION) "la invitación no es válida" else "el código no es válido")
        if (c.usado != null) throw FalloGrupo(CODIGO_USADO, if (tipo == Codigo.INVITACION) "esa invitación ya se usó" else "ese código ya se usó")
        if (c.vence <= reloj()) throw FalloGrupo(CODIGO_VENCIDO, if (tipo == Codigo.INVITACION) "la invitación venció: pedí una nueva" else "el código venció: pedí uno nuevo")
        return c
    }

    /** Borra los códigos vencidos y los usados hace más de un día (el usado se guarda un rato para contestar «ya se usó»). */
    private fun limpiar(e: Estado): Estado {
        val ahora = reloj()
        return e.copy(codigos = e.codigos.filter { c ->
            val usado = c.usado
            if (usado != null) ahora - usado < DIA else c.vence > ahora
        })
    }

    private fun limpiarModelo(m: String) = m.trim().take(60).ifBlank { "Celular" }

    companion object {
        const val DESCONOCIDO = "persona_desconocida"
        const val ULTIMO_ADMIN = "ultimo_admin"
        const val NECESITA_INVITACION = "necesita_invitacion"
        const val USUARIO_INVALIDO = "usuario_invalido"
        const val USUARIO_OCUPADO = "usuario_ocupado"
        const val CONTRASENA_DEBIL = "contrasena_debil"
        const val CONTRASENA_ACTUAL = "contrasena_actual"
        const val CREDENCIALES = "credenciales"
        const val CODIGO_INVALIDO = "codigo_invalido"
        const val CODIGO_USADO = "codigo_usado"
        const val CODIGO_VENCIDO = "codigo_vencido"
        const val SIN_USUARIO = "sin_usuario"
        const val YA_TIENE_USUARIO = "ya_tiene_usuario"
        const val DEMASIADAS_INVITACIONES = "demasiadas_invitaciones"
        const val DATOS_INVALIDOS = "datos_invalidos"
        const val SOLO_ADMINISTRACION = "solo_administracion"
        const val GRUPO_ILEGIBLE = "grupo_ilegible"
        const val DETALLE_GRUPO_ILEGIBLE = "la Central no pudo leer las personas de la casa: no entra nadie hasta resolverlo (se guardó una copia)"
        const val DETALLE_ULTIMO_ADMIN = "la casa necesita al menos un administrador: nombrá a otro antes"

        private const val HORA = 3_600_000L
        private const val DIA = 24 * HORA
        const val MIN_VIGENCIA = HORA
        const val MAX_VIGENCIA = 7 * DIA
        const val VIGENCIA_INVITACION = 48 * HORA
        const val VIGENCIA_RECUPERACION = 48 * HORA
        const val MAX_INVITACIONES = 10
        const val FALLOS_BLOQUEO = 5
        const val BLOQUEO_INICIAL = 15 * 60_000L
        const val BLOQUEO_MAXIMO = DIA
        /** Un administrador sin usar ninguno de sus dispositivos en estos días aparece en [administradoresSinUso]. */
        const val DIAS_SIN_USO = 7

        private val USUARIO = Regex("^[a-z0-9._-]{3,32}$")
    }
}
