package com.jfedele.central

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PasarelaTest {
    private lateinit var camara: ServerSocket
    private lateinit var pasarela: Pasarela
    private val conexiones = mutableListOf<Pair<Rol, String>>()
    private var desdeCasa = true

    @Before
    fun preparar() {
        // "Cámara" de prueba: devuelve en mayúsculas cada línea que recibe.
        camara = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { camara.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use {
                        val r = BufferedReader(InputStreamReader(it.getInputStream()))
                        while (true) {
                            val l = r.readLine() ?: break
                            it.getOutputStream().write((l.uppercase() + "\n").toByteArray()); it.getOutputStream().flush()
                        }
                    }
                }
            }
        }
        val cams = listOf(
            CamaraCentral("frente", "Frente", "127.0.0.1", puertoRtsp = camara.localPort),
            CamaraCentral("patio", "Patio", "127.0.0.1", puertoRtsp = camara.localPort),
        )
        pasarela = Pasarela(
            puerto = 0,
            autenticar = { if (it == "clave-celular") Rol.CELULAR else null },
            camaras = { cams },
            alConectar = { _, rol, c -> synchronized(conexiones) { conexiones += rol to c.id } },
            permitida = { desdeCasa },
            puedeVer = { _, camara -> camara != "patio" },
        )
        pasarela.iniciar()
    }

    @After
    fun cerrar() {
        pasarela.detener()
        camara.close()
    }

    private fun abrir(linea: String): Pair<Socket, BufferedReader> {
        val s = Socket(InetAddress.getLoopbackAddress(), pasarela.puertoReal!!)
        s.soTimeout = 3000
        s.getOutputStream().write("$linea\r\n".toByteArray()); s.getOutputStream().flush()
        return s to BufferedReader(InputStreamReader(s.getInputStream()))
    }

    @Test
    fun `con la clave reenvia en los dos sentidos`() {
        val (s, r) = abrir("CAMARA/1 frente clave-celular")
        s.use {
            assertEquals("OK", r.readLine())
            s.getOutputStream().write("options rtsp://camara/ch1\n".toByteArray()); s.getOutputStream().flush()
            assertEquals("OPTIONS RTSP://CAMARA/CH1", r.readLine())
        }
        assertEquals(listOf(Rol.CELULAR to "frente"), synchronized(conexiones) { conexiones.toList() })
    }

    @Test
    fun `sin la clave no conecta`() {
        val (s, r) = abrir("CAMARA/1 frente otra-clave")
        s.use { assertEquals("ERROR clave", r.readLine()) }
        assertTrue(conexiones.isEmpty())
    }

    @Test
    fun `solo camaras dadas de alta`() {
        val (s, r) = abrir("CAMARA/1 192.168.0.1 clave-celular")
        s.use { assertEquals("ERROR camara_desconocida", r.readLine()) }
    }

    @Test
    fun `sin permiso para esa camara no conecta`() {
        val (s, r) = abrir("CAMARA/1 patio clave-celular")
        s.use { assertEquals("ERROR sin_permiso", r.readLine()) }
        assertTrue(conexiones.isEmpty())
    }

    @Test
    fun `fuera de casa y de Tailscale no atiende`() {
        desdeCasa = false
        val (s, r) = abrir("CAMARA/1 frente clave-celular")
        s.use { assertEquals("ERROR fuera_de_la_red", r.readLine()) }
    }

    @Test
    fun `bloquea despues de 10 claves erroneas`() {
        repeat(10) { val (s, r) = abrir("CAMARA/1 frente mala"); s.use { r.readLine() } }
        val (s, r) = abrir("CAMARA/1 frente clave-celular")
        s.use { assertEquals("ERROR demasiados_intentos", r.readLine()) }
    }
}
