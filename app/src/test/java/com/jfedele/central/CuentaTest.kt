package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CuentaTest {
    private class Memoria : GuardaCuenta {
        override var usuario: String? = null
        override var contrasena: String? = null
        override var sesiones: String? = null
    }

    private var ahora = 1_000_000L
    private val g = Memoria()
    private val c = Cuenta(g, { ahora }, iteraciones = 1_000)

    @Test fun creaYEntra() {
        assertFalse(c.hayUsuario)
        assertTrue(c.crear("jonatan", "una-clave-larga").isSuccess)
        assertTrue(c.hayUsuario)
        assertFalse(g.contrasena!!.contains("una-clave-larga"))   // nunca en texto plano
        assertTrue(g.contrasena!!.startsWith("pbkdf2$1000$"))
        val s = c.entrar("jonatan", "una-clave-larga", recordar = false)!!
        assertTrue(c.valida(s.token))
        assertFalse(g.sesiones!!.contains(s.token))                // se guarda sólo el hash del token
    }

    @Test fun rechazaDatosErroneos() {
        c.crear("jonatan", "una-clave-larga")
        assertNull(c.entrar("jonatan", "otra-clave-larga", false))
        assertNull(c.entrar("otro", "una-clave-larga", false))
        assertFalse(c.valida("token-inventado"))
    }

    @Test fun validaElUsuarioYLaContrasena() {
        assertTrue(c.crear("ab", "una-clave-larga").isFailure)
        assertTrue(c.crear("jonatan fedele", "una-clave-larga").isFailure)
        assertTrue(c.crear("jonatan", "corta").isFailure)
        assertFalse(c.hayUsuario)
    }

    @Test fun lasSesionesVencen() {
        c.crear("jonatan", "una-clave-larga")
        val corta = c.entrar("jonatan", "una-clave-larga", recordar = false)!!
        val larga = c.entrar("jonatan", "una-clave-larga", recordar = true)!!
        ahora += 13 * 3_600_000L
        assertFalse(c.valida(corta.token))
        assertTrue(c.valida(larga.token))
        ahora += 30 * 24 * 3_600_000L
        assertFalse(c.valida(larga.token))
    }

    @Test fun salirYCambiarContrasenaCierranSesiones() {
        c.crear("jonatan", "una-clave-larga")
        val a = c.entrar("jonatan", "una-clave-larga", false)!!
        val b = c.entrar("jonatan", "una-clave-larga", false)!!
        c.salir(a.token)
        assertFalse(c.valida(a.token))
        assertTrue(c.valida(b.token))
        assertTrue(c.contrasenaCorrecta("una-clave-larga"))
        c.crear("jonatan", "otra-clave-larga")
        assertFalse(c.valida(b.token))
        assertNull(c.entrar("jonatan", "una-clave-larga", false))
        assertNotNull(c.entrar("jonatan", "otra-clave-larga", false))
    }
}
