package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** m4 y m8 del QA de la 2.3: novedades de invitaciones y dispositivos, e invitaciones vencidas. */
@RunWith(AndroidJUnit4::class)
class NovedadesYVencidasTest {
    private fun titulos(c: CasaDePrueba, clave: String) =
        c.pedir("GET", "/api/v1/novedades/0", clave).json.getJSONArray("novedades").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun laInvitacionUsadaSoloLaVenLosAdministradores() {
        val c = CasaDePrueba()
        try {
            val (admin, _, _) = c.primerAdmin()
            val miembro = c.unirse(c.invitar(admin, "Mamá"), "mama").json.getString("clave")
            c.relojServidor.avanzar(61_000)
            c.unirse(c.invitar(admin, "Tía"), "tia")
            assertTrue(titulos(c, admin).any { it.getString("tipo") == "invitacion_usada" && it.getString("titulo") == "Tía se unió a la casa" })
            assertTrue(titulos(c, miembro).none { it.getString("tipo") == "invitacion_usada" })
        } finally { c.cerrar() }
    }

    @Test fun losOtrosAdministradoresSeEnteranDelDispositivoNuevoDeUnAdministrador() {
        val c = CasaDePrueba()
        try {
            val (juan, _, _) = c.primerAdmin("juan", "una-clave-larga-1")
            val ana = c.unirse(c.invitar(juan, "Ana", admin = true), "ana").json.getString("clave")
            c.relojServidor.avanzar(61_000)
            val tablet = c.deApp("/api/v1/entrar", JSONObject().put("usuario", "juan").put("contrasena", "una-clave-larga-1").put("dispositivo", "Tablet"))
            assertEquals(201, tablet.codigo)
            val deAna = titulos(c, ana).map { it.getString("tipo") + ": " + it.getString("titulo") }
            assertTrue("Ana (otra administradora) se entera: $deAna", deAna.any { it.startsWith("dispositivo_nuevo: ") && it.endsWith(" entró desde un dispositivo nuevo") })
            val deJuan = titulos(c, juan).filter { it.getString("tipo") == "dispositivo_nuevo" }
            assertEquals("Juan ve sólo el suyo: ${deJuan.map { it.getString("titulo") }}", listOf("Entraste desde un dispositivo nuevo"), deJuan.map { it.getString("titulo") })
        } finally { c.cerrar() }
    }

    @Test fun unaVencidaContestaVencioUnaSemanaAunqueSeCreenOtras() {
        val c = CasaDePrueba()
        try {
            val (admin, _, _) = c.primerAdmin()
            val vieja = c.invitar(admin, "Primo", horas = 1)
            c.reloj.avanzar(2 * 3_600_000L); c.relojServidor.avanzar(2 * 3_600_000L)
            c.invitar(admin, "Otro")                                      // antes, esto la borraba y pasaba a dar 401
            assertEquals("codigo_vencido", c.unirse(vieja, "primo").error)
            c.reloj.avanzar(8 * 24 * 3_600_000L); c.relojServidor.avanzar(8 * 24 * 3_600_000L)
            c.invitar(admin, "Otro más")                                  // cualquier escritura limpia
            assertEquals("pasada la semana se borra sola", "codigo_invalido", c.unirse(vieja, "primo").error)
        } finally { c.cerrar() }
    }
}
