package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class NovedadesTest {
    private var ahora = 1_000_000L
    private val novedades = Novedades(object : GuardaNovedades { override var novedades: String? = null }) { ahora }
    private fun tipos() = novedades.lista().map { it.tipo }
    private val comun = Persona("p", "Juan")
    private fun guardaGrupo() = object : GuardaGrupo {
        override var grupo: String? = null
        override var dispositivos: String? = null
    }

    @Test fun numeraYSilenciaLoRepetido() {
        assertEquals(1L, novedades.anotar("a", "A", "")!!.id)
        assertEquals(2L, novedades.anotar("b", "B", "", clave = "x", silencioMs = 60_000)!!.id)
        assertNull(novedades.anotar("b", "B", "", clave = "x", silencioMs = 60_000))        // repetido enseguida
        ahora += 61_000
        assertNotNull(novedades.anotar("b", "B", "", clave = "x", silencioMs = 60_000))
        assertEquals(listOf(2L, 3L), novedades.desde(1, comun).map { it.id })
        repeat(Novedades.MAX + 5) { novedades.anotar("n", "N", "") }
        assertEquals(Novedades.MAX, novedades.lista().size)                               // guarda sólo las últimas
        assertEquals(Novedades.MAX + 8L, novedades.ultimo())
    }

    @Test fun lasDeAdministracionSoloLasVenLosAdministradores() {
        novedades.anotar("camara_encontrada", "Cámara nueva", "", soloAdmin = true)
        novedades.anotar("pc_encendida", "PC", "")
        assertEquals(listOf("pc_encendida"), novedades.desde(0, comun).map { it.tipo })
        assertEquals(2, novedades.desde(0, comun.copy(admin = true)).size)
        assertEquals(2, novedades.desde(0, null).size)                                  // el panel
    }

    @Test fun lasDeAlguienYLasDeUnEquipoSoloLasVeQuienCorresponde() {
        novedades.anotar("dispositivo_nuevo", "Entraste desde otro celular", "", para = "mama")
        novedades.anotar("pc_encendida", "PC", "", objeto = "pc:pc")
        novedades.anotar("llego", "Juan llegó", "", objeto = Novedad.LUGAR)
        val mama = Persona("mama", "Mamá", permisos = Permisos(equipos = emptySet(), presencia = false))
        assertEquals(listOf("dispositivo_nuevo"), novedades.desde(0, mama).map { it.tipo })
        assertEquals(listOf("pc_encendida", "llego"), novedades.desde(0, comun).map { it.tipo })
        assertEquals(listOf("pc_encendida", "llego"), novedades.desde(0, null).map { it.tipo })   // el panel no ve las de alguien
    }

    @Test fun elVigilanteAvisaSoloLoQueCambia() {
        val v = Vigilante(novedades)
        val critico = Incidente("t1", "CPU a 95 °C", "critico")
        v.equipos(listOf(EstadoEquipo("pc", "PC", false)))
        v.equipos(listOf(EstadoEquipo("nb", "Notebook", true)))       // ya estaba prendida al arrancar: nada
        assertTrue(tipos().isEmpty())
        v.equipos(listOf(EstadoEquipo("pc", "PC", true, listOf(critico))))
        assertEquals(listOf("pc_encendida"), tipos())                 // el incidente existente al prender no se avisa
        v.equipos(listOf(EstadoEquipo("pc", "PC", true, listOf(critico, Incidente("d1", "Disco lleno", "critico"), Incidente("w", "RAM alta", "advertencia")))))
        assertEquals(listOf("pc_encendida", "incidente"), tipos())    // sólo el crítico nuevo
        assertEquals("PC: Disco lleno", novedades.lista().last().titulo)
        v.equipos(listOf(EstadoEquipo("pc", "PC", null)))             // sin dato no cambia nada
        assertEquals(2, tipos().size)
    }

    @Test fun elVigilanteMiraLaBateriaDeLaCentral() {
        val v = Vigilante(novedades)
        v.bateria(EstadoBateria(90, enchufada = true, temperatura = 30.0))
        v.bateria(EstadoBateria(80, enchufada = false, temperatura = 30.0))
        v.bateria(EstadoBateria(20, enchufada = false, temperatura = 47.0))
        v.bateria(EstadoBateria(19, enchufada = false, temperatura = 47.0))   // sigue baja y caliente: no repite
        v.bateria(EstadoBateria(19, enchufada = true, temperatura = 40.0))
        assertEquals(listOf("central_desenchufada", "central_bateria", "central_caliente", "central_enchufada"), tipos())
    }

    @Test fun llegadasYMiembrosNuevos() {
        val grupo = Grupo(guardaGrupo(), { ahora }, novedades, iteraciones = 1_000)
        val alta = grupo.vincular("moto g7", "wol").getOrThrow()
        assertEquals(listOf("miembro_nuevo"), tipos())
        grupo.presente(alta.dispositivo.id, "afuera")   // primer dato: no es una llegada ni una salida
        assertEquals(1, tipos().size)
        ahora += 120_000
        grupo.presente(alta.dispositivo.id, "casa")
        assertEquals("moto g7 llegó a casa", novedades.lista().last().titulo)
        assertEquals(alta.persona.id, novedades.lista().last().miembro)
        assertEquals(Novedad.LUGAR, novedades.lista().last().objeto)
    }

    @Test fun laApiLasEntregaSoloAMiembros() {
        val grupo = Grupo(guardaGrupo(), { ahora }, novedades, iteraciones = 1_000)
        val clave = grupo.vincular("moto g7", "wol").getOrThrow().clave
        novedades.anotar("camara_encontrada", "Cámara", "", soloAdmin = true)
        val datos = object : Datos {
            override var equipos: List<Equipo> = emptyList()
            override fun info() = JSONObject()
            override fun enlaceCelulares() = ""
            override fun cambiarClaveCelulares() = ""
            override fun qrPng(texto: String) = ByteArray(0)
            override val cuenta = Cuenta(object : GuardaCuenta {
                override var usuario: String? = null
                override var contrasena: String? = null
                override var sesiones: String? = null
            }, iteraciones = 1_000)
            override fun actualizacion() = JSONObject()
            override suspend fun buscarActualizacion() = JSONObject()
            override fun instalarActualizacion() {}
            override fun actualizarSola(si: Boolean) {}
            override val grupo = grupo
            override fun datosCentral() = JSONObject()
            override val novedades = this@NovedadesTest.novedades
        }
        val api = Api(datos, object : Acciones {
            override suspend fun encender(e: Equipo) {}
            override suspend fun responde(e: Equipo) = false
            override suspend fun monitor(link: MonitorLink) = ResultadoMonitor.SinRespuesta()
        }, "1.0")
        fun pedir(ruta: String, rol: Rol, credencial: String? = null) =
            runBlocking { api.atender(Peticion("GET", ruta, InetAddress.getByName("100.64.0.20"), rol, "", credencial)) }

        assertEquals(403, pedir("/api/v1/novedades", Rol.CELULAR).codigo)                 // la clave del QR no es miembro
        val r = pedir("/api/v1/novedades/0", Rol.DISPOSITIVO, clave)
        assertEquals(200, r.codigo)
        assertEquals(2L, r.cuerpo.getLong("ultimo"))
        // El primero en unirse administra: ve también la de administración.
        assertEquals(2, r.cuerpo.getJSONArray("novedades").length())
        assertEquals(0, pedir("/api/v1/novedades/2", Rol.DISPOSITIVO, clave).cuerpo.getJSONArray("novedades").length())
        assertEquals(400, pedir("/api/v1/novedades/x", Rol.DISPOSITIVO, clave).codigo)
    }
}
