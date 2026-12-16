package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrupoTest {
    private val guarda = object : GuardaGrupo {
        override var grupo: String? = null
        override var dispositivos: String? = null
    }
    private var ahora = 1_000_000L
    private val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null }) { ahora }
    private val grupo = Grupo(guarda, { ahora }, novedades, iteraciones = 1_000)

    private val clave = "una-clave-larga"
    private val hora = 3_600_000L

    /** La primera persona (administra) y una invitada con [permisos]. */
    private fun casa(permisos: Permisos = Permisos.TODOS, admin: Boolean = false): Pair<Alta, Alta> {
        val primera = grupo.vincular("moto edge", "wol", "juan", clave).getOrThrow()
        val (_, codigo) = grupo.invitar("Mamá", admin, permisos, 48 * hora, primera.persona.id).getOrThrow()
        return primera to grupo.unirse(codigo, "mama", "otra-clave-larga", "Galaxy A14", "wol").getOrThrow()
    }

    private fun Result<*>.error() = (exceptionOrNull() as FalloGrupo).codigo

    @Test fun migraLosMiembrosDeLasVersionesAnteriores() {
        guarda.dispositivos = JSONArray(listOf(
            JSONObject().put("id", "b").put("nombre", "Ana").put("modelo", "moto g7").put("app", "camaras").put("hash", Contrasenas.sha256("clave-b"))
                .put("creado", 20).put("ultimo", 20).put("lugar", "casa"),
            JSONObject().put("id", "a").put("nombre", "moto edge").put("app", "wol").put("hash", Contrasenas.sha256("clave-a")).put("creado", 10).put("ultimo", 10),
        )).toString()
        val personas = grupo.personas()
        assertTrue(personas.first { it.id == "a" }.admin)                    // ninguno administraba: el más antiguo
        assertFalse(personas.first { it.id == "b" }.admin)
        assertEquals("Ana", personas.first { it.id == "b" }.nombre)
        assertNull(personas.first { it.id == "b" }.usuario)                  // crea su usuario después
        // Cada uno conserva su clave como clave completa, sin clave de avisos todavía.
        val a = grupo.validar("clave-b")!!
        assertEquals("b", a.persona.id)
        assertTrue(a.completa)
        assertEquals("moto g7", a.dispositivo.modelo)
        assertNull(a.dispositivo.hashAvisos)
        assertEquals("casa", grupo.lugar("b", grupo.dispositivos()))
        assertNotNull(guarda.grupo)                                           // quedó migrado
    }

    @Test fun sinInvitacionSoloEntraElPrimero() {
        val primera = grupo.vincular("moto edge", "wol").getOrThrow()
        assertTrue(primera.persona.admin)
        assertNull(primera.persona.usuario)
        assertEquals(Grupo.NECESITA_INVITACION, grupo.vincular("moto g7", "wol").error())
        assertEquals(1, grupo.personas().size)
    }

    @Test fun laInvitacionDefineRolYPermisosYEsDeUnSoloUso() {
        val primera = grupo.vincular("moto edge", "wol", "juan", clave).getOrThrow()
        val permisos = Permisos(equipos = setOf("pc"), monitor = false, camaras = emptySet(), presencia = false)
        val (inv, codigo) = grupo.invitar("Mamá", false, permisos, 48 * hora, primera.persona.id).getOrThrow()
        assertEquals(listOf(inv.id), grupo.invitaciones().map { it.id })
        assertFalse(guarda.grupo!!.contains(codigo))                          // se guarda sólo el hash

        // Un usuario o una contraseña que no sirven no gastan la invitación.
        assertEquals(Grupo.USUARIO_OCUPADO, grupo.unirse(codigo, "juan", "otra-clave-larga", "A14", "wol").error())
        assertEquals(Grupo.CONTRASENA_DEBIL, grupo.unirse(codigo, "mama", "corta", "A14", "wol").error())
        assertEquals(Grupo.CONTRASENA_DEBIL, grupo.unirse(codigo, "mama", "1234567890", "A14", "wol").error())
        assertEquals(Grupo.USUARIO_INVALIDO, grupo.unirse(codigo, "ma", "otra-clave-larga", "A14", "wol").error())

        val alta = grupo.unirse(codigo, " Mama ", "otra-clave-larga", "Galaxy A14", "wol").getOrThrow()
        assertEquals("Mamá", alta.persona.nombre)
        assertEquals("mama", alta.persona.usuario)
        assertFalse(alta.persona.admin)
        assertEquals(permisos, alta.persona.permisos)
        assertTrue(grupo.invitaciones().isEmpty())
        assertEquals(Grupo.CODIGO_USADO, grupo.unirse(codigo, "otro", "otra-clave-larga", "A14", "wol").error())
        assertEquals(Grupo.CODIGO_INVALIDO, grupo.unirse("cualquiera", "otro", "otra-clave-larga", "A14", "wol").error())
        // m4: como pide el diseño, `invitacion_usada` y sólo para quienes administran.
        assertTrue(novedades.lista().any { it.tipo == "invitacion_usada" && it.soloAdmin && it.texto == "Usó la invitación de moto edge." })
    }

    @Test fun lasInvitacionesVencen() {
        val primera = grupo.vincular("moto edge", "wol", "juan", clave).getOrThrow()
        assertEquals(Grupo.DATOS_INVALIDOS, grupo.invitar("X", false, Permisos.TODOS, 8 * 24 * hora, null).error())
        val (_, codigo) = grupo.invitar("Mamá", false, Permisos.TODOS, 48 * hora, primera.persona.id).getOrThrow()
        ahora += 48 * hora
        assertEquals(Grupo.CODIGO_VENCIDO, grupo.unirse(codigo, "mama", "otra-clave-larga", "A14", "wol").error())
        assertTrue(grupo.invitaciones().isEmpty())
    }

    @Test fun unAdministradorInvitadoTieneTodosLosPermisos() {
        val (_, mama) = casa(Permisos(equipos = emptySet()), admin = true)
        assertEquals(Permisos.TODOS, mama.persona.permisos)
    }

    @Test fun comoMuchoDiezInvitacionesPendientes() {
        val primera = grupo.vincular("moto edge", "wol", "juan", clave).getOrThrow()
        repeat(Grupo.MAX_INVITACIONES) { grupo.invitar("P$it", false, Permisos.TODOS, hora, primera.persona.id).getOrThrow() }
        assertEquals(Grupo.DEMASIADAS_INVITACIONES, grupo.invitar("Otra", false, Permisos.TODOS, hora, null).error())
        grupo.revocarInvitacion(grupo.invitaciones().first().id).getOrThrow()
        assertTrue(grupo.invitar("Otra", false, Permisos.TODOS, hora, null).isSuccess)
    }

    @Test fun conUsuarioYContrasenaSumaDispositivos() {
        val (_, mama) = casa()
        val tablet = grupo.entrar("MAMA", "otra-clave-larga", "Tablet", "wol").getOrThrow()
        assertEquals(mama.persona.id, tablet.persona.id)
        assertEquals(2, grupo.dispositivosDe(mama.persona.id).size)
        assertEquals(tablet.dispositivo.id, grupo.validar(tablet.clave)!!.dispositivo.id)
        assertTrue(novedades.lista().any { it.tipo == "dispositivo_nuevo" && it.para == mama.persona.id })
        assertTrue(novedades.lista().any { it.tipo == "dispositivo_nuevo" && it.soloAdmin })
        assertEquals(Grupo.CREDENCIALES, grupo.entrar("mama", "equivocada!!", "X", "wol").error())
        assertEquals(Grupo.CREDENCIALES, grupo.entrar("nadie", "otra-clave-larga", "X", "wol").error())
    }

    @Test fun cincoFallosBloqueanYCadaBloqueoDuraElDoble() {
        val (_, mama) = casa()
        repeat(5) { grupo.entrar("mama", "equivocada!!", "X", "wol") }
        val f = grupo.entrar("mama", "otra-clave-larga", "X", "wol").exceptionOrNull() as FalloGrupo
        // Ni con la correcta, y contesta igual que una contraseña mala o un usuario inexistente (no lo delata).
        assertEquals(Grupo.CREDENCIALES, f.codigo)
        val inexistente = grupo.entrar("nadie", "otra-clave-larga", "X", "wol").exceptionOrNull() as FalloGrupo
        assertEquals(inexistente.message, f.message)
        assertNull(f.hasta)
        assertEquals(ahora + Grupo.BLOQUEO_INICIAL, grupo.persona(mama.persona.id)!!.bloqueoHasta)
        assertTrue(novedades.lista().any { it.tipo == "intentos_fallidos" && it.para == mama.persona.id })
        ahora += Grupo.BLOQUEO_INICIAL
        repeat(5) { grupo.entrar("mama", "equivocada!!", "X", "wol") }
        assertTrue(grupo.entrar("mama", "otra-clave-larga", "X", "wol").isFailure)
        assertEquals(ahora + 2 * Grupo.BLOQUEO_INICIAL, grupo.persona(mama.persona.id)!!.bloqueoHasta)
        ahora += 2 * Grupo.BLOQUEO_INICIAL
        assertTrue(grupo.entrar("mama", "otra-clave-larga", "X", "wol").isSuccess)
        assertEquals(0L, grupo.persona(mama.persona.id)!!.bloqueoMs)            // entrar bien vuelve a empezar
    }

    @Test fun laClaveDeAvisosEsDistintaYSoloLaReconoce() {
        val (primera, _) = casa()
        val completa = grupo.validar(primera.clave)!!
        val avisos = grupo.validar(primera.claveAvisos)!!
        assertTrue(completa.completa)
        assertFalse(avisos.completa)
        assertFalse(avisos.administra)                                          // con la de avisos no administra
        assertEquals(completa.dispositivo.id, avisos.dispositivo.id)
        assertNull(grupo.validar("otra"))
        val nueva = grupo.nuevaClaveAvisos(completa.dispositivo.id).getOrThrow()
        assertNull(grupo.validar(primera.claveAvisos))                          // la anterior deja de valer
        assertFalse(grupo.validar(nueva)!!.completa)
    }

    @Test fun contrasenaYRecuperacion() {
        val (primera, mama) = casa()
        val id = mama.persona.id
        assertEquals(Grupo.CONTRASENA_ACTUAL, grupo.cambiarContrasena(id, "mala-mala-mala", "nueva-clave-larga").error())
        assertTrue(grupo.cambiarContrasena(id, "otra-clave-larga", "nueva-clave-larga").isSuccess)
        assertTrue(grupo.entrar("mama", "nueva-clave-larga", "X", "wol").isSuccess)

        val (_, codigo) = grupo.codigoRecuperacion(id, primera.persona.id).getOrThrow()
        assertTrue(grupo.invitaciones().isEmpty())                              // no es una invitación
        assertEquals(Grupo.CODIGO_INVALIDO, grupo.unirse(codigo, "x-x-x", "otra-clave-larga", "X", "wol").error())
        assertTrue(grupo.recuperar(codigo, "recuperada-123").isSuccess)
        assertTrue(grupo.entrar("mama", "recuperada-123", "X", "wol").isSuccess)
        assertEquals(Grupo.CODIGO_USADO, grupo.recuperar(codigo, "otra-vez-1234").error())
    }

    @Test fun quienVieneDeAntesCreaSuUsuarioUnaVez() {
        val p = grupo.vincular("moto edge", "wol").getOrThrow().persona
        assertEquals(Grupo.SIN_USUARIO, grupo.codigoRecuperacion(p.id, null).error())
        assertEquals("juan", grupo.crearUsuario(p.id, "Juan", clave).getOrThrow().usuario)
        assertEquals(Grupo.YA_TIENE_USUARIO, grupo.crearUsuario(p.id, "otro", clave).error())
    }

    @Test fun sacarPersonasDispositivosYNuncaQuedarSinAdministrador() {
        val (primera, mama) = casa()
        val idJuan = primera.persona.id
        assertEquals(Grupo.ULTIMO_ADMIN, grupo.sacar(idJuan).error())
        assertEquals(Grupo.ULTIMO_ADMIN, grupo.cambiar(idJuan, admin = false).error())

        // Un dispositivo se va sin llevarse a la persona (tiene usuario: puede volver a entrar).
        val tablet = grupo.entrar("mama", "otra-clave-larga", "Tablet", "wol").getOrThrow()
        assertTrue(grupo.sacarDispositivo(tablet.dispositivo.id, dePersona = idJuan).isFailure)   // no es de Juan
        assertTrue(grupo.sacarDispositivo(tablet.dispositivo.id, dePersona = mama.persona.id).isSuccess)
        assertNull(grupo.validar(tablet.clave))
        assertNotNull(grupo.validar(mama.clave))

        assertTrue(grupo.cambiar(mama.persona.id, admin = true).isSuccess)
        assertTrue(grupo.sacar(idJuan).isSuccess)                              // ahora sí
        assertNull(grupo.validar(primera.clave))
        assertTrue(grupo.sacar(mama.persona.id).isSuccess)                     // la única que queda puede irse
        assertTrue(grupo.vacia())
    }

    @Test fun elUltimoDispositivoDeAlguienSinUsuarioSeLlevaALaPersona() {
        val p = grupo.vincular("moto edge", "wol").getOrThrow()
        assertTrue(grupo.sacarDispositivo(p.dispositivo.id).isSuccess)
        assertTrue(grupo.vacia())
    }

    @Test fun laPresenciaEsLaDelUltimoDispositivoQueSeUso() {
        val (_, mama) = casa()
        val tablet = grupo.entrar("mama", "otra-clave-larga", "Tablet", "wol").getOrThrow()
        grupo.presente(tablet.dispositivo.id, Dispositivo.CASA)
        ahora += 61_000
        grupo.presente(mama.dispositivo.id, Dispositivo.AFUERA)
        assertEquals(Dispositivo.AFUERA, grupo.lugar(mama.persona.id, grupo.dispositivos()))
        assertTrue(novedades.lista().any { it.tipo == "salio" && it.objeto == Novedad.LUGAR })
        // La presencia escribe sólo si cambia o pasó un minuto.
        val antes = guarda.grupo
        grupo.presente(mama.dispositivo.id, null)
        assertSame(antes, guarda.grupo)
    }

    @Test fun losPermisosSeLeenYSeEscriben() {
        val p = Permisos(equipos = setOf("pc", "nb"), monitor = false, camaras = null, presencia = false)
        assertEquals(p, Permisos.desde(p.json()))
        assertEquals("todas", p.json().getString("camaras"))
        assertTrue(p.equipo("pc")); assertFalse(p.equipo("tv"))
        assertTrue(p.camara("cualquiera"))
        assertEquals(Permisos.TODOS, Permisos.desde(JSONObject()))
        assertEquals(Permisos.TODOS, Persona("x", "X", admin = true, permisos = p).efectivos)
    }
}
