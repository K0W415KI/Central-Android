package com.jfedele.central

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.jfedele.central.ui.CentralTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Capturas de la pantalla con datos de ejemplo (`./gradlew testDebugUnitTest` las deja en screenshots/). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class CapturasTest {
    @get:Rule val rule = createComposeRule()

    private val link = MonitorLink(listOf("192.168.0.50", "100.101.7.3"), 47811, "k".repeat(24))
    private val equipos = listOf(
        Equipo("pc", "PC-ESCRITORIO", "02:1A:2B:3C:4D:5E", "192.168.0.50", monitor = link),
        Equipo("nb", "Notebook", "A4:BB:6D:12:90:EE", "192.168.0.20", puerto = 3389),
    )
    private val ips = listOf("100.90.12.34", "192.168.0.30")

    private fun captura(nombre: String, oscuro: Boolean, contenido: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false   // el cursor de los campos titila y la prueba nunca quedaría quieta
        rule.setContent {
            CentralTheme(dark = oscuro) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { contenido() }
            }
        }
        rule.mainClock.advanceTimeBy(1000)
        rule.onRoot().captureRoboImage("../screenshots/$nombre.png")
    }

    @Test fun activaOscuro() = captura("1_activa_oscuro", true) {
        CentralPantalla(EstadoCentral(activa = true, ultimo = "Último pedido: 18:42, por Tailscale"), ips, 47812, true, equipos)
    }

    @Test fun activaClaro() = captura("2_activa_claro", false) {
        CentralPantalla(EstadoCentral(activa = true, ultimo = "Último pedido: 18:42, por Tailscale"), ips, 47812, true, equipos)
    }

    @Test fun primeraVez() = captura("3_primera_vez", true) {
        CentralPantalla(EstadoCentral(activa = false), listOf("192.168.0.30"), 47812, false, emptyList())
    }

    // ---- Issue #10: elegir quién administra (con el grupo migrado desde la 1.6 del caso real) ----

    private val zona = java.util.TimeZone.getDefault()
    @org.junit.Before fun zonaDeCasa() = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Argentina/Buenos_Aires"))
    @org.junit.After fun zonaOriginal() = java.util.TimeZone.setDefault(zona)

    private fun hora(dia: Int, h: Int, m: Int) = java.time.ZonedDateTime.of(2026, 12, dia, h, m, 0, 0,
        java.time.ZoneId.of("America/Argentina/Buenos_Aires")).toInstant().toEpochMilli()
    private val ahora get() = hora(17, 10, 0)

    private fun fichas(): List<FichaPersona> {
        fun d(id: String, persona: String, modelo: String, creado: Long, ultimo: Long) =
            Dispositivo(id, persona, modelo, "wol", "h-$id", creado = creado, ultimo = ultimo)
        val moto = "motorola edge 60 fusion"
        return listOf(
            FichaPersona(Persona("nuevo", moto), listOf(d("d2", "nuevo", moto, hora(15, 9, 6), hora(17, 9, 55)))),
            FichaPersona(Persona("tcl", "Mamá", usuario = "mama"), listOf(d("d3", "tcl", "TCL 40 SE", hora(15, 12, 0), hora(17, 8, 0)))),
            FichaPersona(Persona("viejo", moto, usuario = "juan", admin = true), listOf(d("d1", "viejo", moto, hora(14, 22, 31), hora(14, 22, 40)))),
        )
    }

    @Test fun elegirQuienAdministra() = captura("5_elegir_quien_administra", true) {
        DialogoAdministra(fichas(), ahora, onCambiar = { _, _ -> }, onCerrar = {})
    }

    @Test fun confirmarAdministrador() = captura("6_confirmar_administrador", true) {
        DialogoAdministra(fichas(), ahora, confirmandoInicial = fichas().first() to true, onCambiar = { _, _ -> }, onCerrar = {})
    }

    @Test fun avisoAdministradores() = captura("7_aviso_administradores", true) {
        val viejo = fichas().last().persona
        CentralPantalla(
            EstadoCentral(activa = true, ultimo = "Último pedido: 09:55, por Tailscale"), ips, 47812, true, equipos,
            avisoAdministracion = avisoAdministradores(listOf(AdministradorSinUso(viejo, AdministradorSinUso.SIN_DISPOSITIVOS, 0L))),
            hayPersonas = true,
        )
    }

    @Test fun vincular() = captura("4_vincular", true) {
        DialogoQr("Vincular un celular", Vinculo.enlace("moto g7", ips, 47812, "x".repeat(43)), "En Wake on LAN tocá el ícono de QR y escaneá este código.", onCambiarClave = {}, onCerrar = {})
    }
}
