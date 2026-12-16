package com.jfedele.central

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hallazgos del informe de QA de Umbral 2.3 / Central 1.7 (`docs/qa/informe-2.3-central-1.7.md` en el repo de Umbral),
 * cada uno con la prueba que lo reproducía, contra una Central de verdad en localhost ([CasaDePrueba]).
 */
@RunWith(AndroidJUnit4::class)
class HallazgosQaTest {
    private var casa: CasaDePrueba? = null
    private fun nueva(c: CasaDePrueba) = c.also { casa = it }

    @After fun cerrar() { casa?.cerrar() }

    // ---------------------------------------------------------------- B3: claves fijas del QR

    /**
     * La clave fija del QR (rol CELULAR) no es de ninguna persona: no tiene permisos propios ni se corta al sacar a
     * alguien. Desde la 1.7 la Central no la acepta (ver [Credenciales]); la de administración no tiene permisos de
     * persona.
     */
    @Test fun laClaveDelQrNoSaltaLosPermisos() {
        val c = nueva(CasaDePrueba())
        c.primerAdmin()
        val encender = c.pedir("POST", "/api/v1/equipos/pc/encender", c.claveQr)
        assertEquals("con la clave del QR no se debería poder encender equipos", 401, encender.codigo)
        assertTrue("con la clave del QR no se debería poder ver cámaras por la pasarela", c.video("patio", c.claveQr).startsWith("ERROR"))
        assertEquals("ERROR clave", c.video("patio", c.claveQr))
        assertTrue(c.encendidos.isEmpty())

        // La de administración sirve para el panel, pero no para usar la casa como si fuera una persona.
        c.relojServidor.avanzar(61_000)
        assertEquals(200, c.pedir("GET", "/api/v1/admin/central", c.claveAdmin).codigo)
        assertEquals(200, c.pedir("GET", "/api/v1/admin/camaras", c.claveAdmin).codigo)
        val conAdmin = c.pedir("POST", "/api/v1/equipos/pc/encender", c.claveAdmin)
        assertEquals(403, conAdmin.codigo)
        assertEquals("sin_permiso", conAdmin.error)
        assertEquals(0, c.pedir("GET", "/api/v1/equipos", c.claveAdmin).json.getJSONArray("equipos").length())
        assertEquals(0, c.pedir("GET", "/api/v1/camaras", c.claveAdmin).json.getJSONArray("camaras").length())
        assertEquals(403, c.pedir("POST", "/api/v1/camaras/patio/onvif/ptz_service", c.claveAdmin, "<x/>").codigo)
        assertEquals("ERROR clave", c.video("patio", c.claveAdmin))
        assertTrue(c.encendidos.isEmpty())
    }

    /** La clave de celulares del QR contesta exactamente lo mismo que una clave inventada, en las rutas comunes. */
    @Test fun laClaveCelularDelQrDa401ComoUnaDesconocida() {
        val c = nueva(CasaDePrueba())
        val (admin, _, _) = c.primerAdmin()
        for (ruta in listOf("/api/v1/central", "/api/v1/equipos", "/api/v1/camaras", "/api/v1/grupo", "/api/v1/novedades")) {
            val qr = c.pedir("GET", ruta, c.claveQr)
            val inventada = c.pedir("GET", ruta, "clave-inventada-0123456789abcdefghij")
            assertEquals(ruta, 401, qr.codigo)
            assertEquals(ruta, inventada.texto, qr.texto)
            c.relojServidor.avanzar(61_000)
        }
        // La clave propia de un dispositivo sigue andando.
        assertEquals(200, c.pedir("GET", "/api/v1/equipos", admin).codigo)
        assertTrue(c.video("patio", admin).startsWith("OK"))
    }
}
