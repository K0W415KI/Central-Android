package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrupoTest {
    private val guarda = object : GuardaDispositivos { override var dispositivos: String? = null }
    private var ahora = 1_000_000L
    private val grupo = Dispositivos(guarda, { ahora })

    @Test fun unaVersionViejaSinAdministradorNombraAlMasAntiguo() {
        guarda.dispositivos = JSONArray(listOf(
            JSONObject().put("id", "b").put("nombre", "moto g7").put("app", "camaras").put("hash", "h2").put("creado", 20).put("ultimo", 20),
            JSONObject().put("id", "a").put("nombre", "moto edge").put("app", "wol").put("hash", "h1").put("creado", 10).put("ultimo", 10),
        )).toString()
        val l = grupo.lista()
        assertTrue(l.first { it.id == "a" }.admin)
        assertFalse(l.first { it.id == "b" }.admin)
        assertEquals("moto edge", l.first { it.id == "a" }.modelo)        // el modelo arranca siendo el nombre de antes
        assertNull(l.first { it.id == "a" }.lugar)
    }

    @Test fun sacarMiembrosYAdministradores() {
        val (a, _) = grupo.vincular("moto edge", "wol")
        val (b, _) = grupo.vincular("moto g7", "wol")
        assertTrue(a.admin); assertFalse(b.admin)
        assertTrue(grupo.revocar(a.id).isFailure)                          // último administrador y quedan otros
        assertTrue(grupo.cambiar(b.id, admin = true).isSuccess)
        assertTrue(grupo.revocar(a.id).isSuccess)                          // ahora sí
        assertTrue(grupo.revocar(b.id).isSuccess)                          // el único que queda puede irse
        assertTrue(grupo.lista().isEmpty())
        assertTrue(grupo.vincular("nuevo", "wol").first.admin)            // la casa vacía vuelve a empezar
    }

    @Test fun laPresenciaEscribeSoloSiCambiaOPasoUnMinuto() {
        val (a, _) = grupo.vincular("moto edge", "wol")
        val antes = guarda.dispositivos
        assertEquals(a.lugar, grupo.presente(a.id, null)!!.lugar)
        assertSame(antes, guarda.dispositivos)                             // nada nuevo: no escribe
        assertEquals("casa", grupo.presente(a.id, "casa")!!.lugar)
        ahora += 61_000
        val d = grupo.presente(a.id, null)!!
        assertEquals("casa", d.lugar)                                      // sin dato se conserva el último lugar
        assertEquals(ahora, d.ultimo)
    }
}
