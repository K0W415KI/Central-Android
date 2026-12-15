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

    @Test fun vincular() = captura("4_vincular", true) {
        DialogoQr("Vincular un celular", Vinculo.enlace("moto g7", ips, 47812, "x".repeat(43)), "En Wake on LAN tocá el ícono de QR y escaneá este código.", onCambiarClave = {}, onCerrar = {})
    }
}
