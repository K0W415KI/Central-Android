package com.jfedele.central

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jfedele.central.ui.CentralTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * Issue #10, el camino en la interfaz: con el grupo migrado desde la 1.6 (el rol quedó en el registro viejo del mismo
 * Motorola), en la pantalla de la Central se elige al registro que se usa, la confirmación muestra nombre, modelo y
 * último uso, y después se le quita el rol al viejo. Sin tocar a la otra persona (el TCL).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ElegirQuienAdministraTest {
    @get:Rule val rule = createComposeRule()

    private val zona = TimeZone.getDefault()
    @Before fun zonaDeCasa() = TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"))
    @After fun zonaOriginal() = TimeZone.setDefault(zona)

    private fun hora(dia: Int, h: Int, m: Int) =
        ZonedDateTime.of(2026, 12, dia, h, m, 0, 0, ZoneId.of("America/Argentina/Buenos_Aires")).toInstant().toEpochMilli()

    private val ahora = hora(17, 10, 0)
    private val grupo = Grupo(object : GuardaGrupo {
        override var grupo: String? = null
        override var dispositivos: String? = JSONArray()
            .put(viejo("viejo", "motorola edge 60 fusion", true, hora(14, 22, 31), hora(14, 22, 40)))
            .put(viejo("nuevo", "motorola edge 60 fusion", false, hora(15, 9, 6), hora(17, 9, 55)))
            .put(viejo("tcl", "TCL 40 SE", false, hora(15, 12, 0), hora(17, 8, 0)))
            .toString()
    }, { ahora }, iteraciones = 1_000)

    private fun viejo(id: String, modelo: String, admin: Boolean, creado: Long, ultimo: Long) =
        JSONObject().put("id", id).put("nombre", modelo).put("modelo", modelo).put("app", "wol")
            .put("hash", Contrasenas.sha256("clave-$id-0123456789abcdef")).put("admin", admin).put("creado", creado).put("ultimo", ultimo)

    @Test fun sePasaElRolSoloConLaInterfaz() {
        rule.setContent {
            CentralTheme(dark = true) {
                var fichas by remember { mutableStateOf(grupo.fichas()) }
                var error by remember { mutableStateOf<String?>(null) }
                DialogoAdministra(fichas, ahora, error, onCambiar = { f, admin ->
                    grupo.cambiar(f.persona.id, admin = admin, origen = "Desde la pantalla de la Central.")
                        .onFailure { error = it.message }
                    fichas = grupo.fichas()
                }, onCerrar = {})
            }
        }
        // El único administrador (el registro viejo) no se puede quitar todavía.
        rule.onNodeWithText("Quitar administrador").assertIsNotEnabled()
        rule.onNodeWithText("Es la única persona que administra: nombrá a otra antes.", substring = true).assertExists()

        // Nombrar: el primero de la lista es el que se usó más recientemente (el registro del 15/12).
        rule.onAllNodesWithText("Nombrar administrador")[0].performScrollTo().performClick()
        rule.onNodeWithText("¿Nombrar a motorola edge 60 fusion administrador?").assertIsDisplayed()
        rule.onNodeWithText("Último uso 17/12/26 09:55 (hoy) · vinculado 15/12/26 09:06").assertExists()
        rule.onNodeWithText("Nombrar a motorola edge 60 fusion").performClick()
        assertTrue(grupo.persona("nuevo")!!.admin)
        assertTrue(grupo.persona("viejo")!!.admin)

        // Quitarle el rol al viejo (ya no es el único): la confirmación muestra que es el del 14/12.
        rule.onAllNodesWithText("Quitar administrador")[1].performScrollTo().performClick()
        rule.onNodeWithText("¿Quitarle el rol de administrador a motorola edge 60 fusion?").assertIsDisplayed()
        rule.onNodeWithText("Último uso 14/12/26 22:40 (hace 2 días) · vinculado 14/12/26 22:31").assertExists()
        rule.onNodeWithText("Quitarle el rol").performClick()

        assertTrue(grupo.persona("nuevo")!!.admin)
        assertFalse(grupo.persona("viejo")!!.admin)
        assertFalse(grupo.persona("tcl")!!.admin)                    // a la otra persona no se la tocó
        rule.onAllNodesWithText("Nombrar administrador").assertCountEquals(2)   // el viejo y el TCL
    }

    @Test fun cancelarNoCambiaNada() {
        rule.setContent {
            CentralTheme(dark = true) { DialogoAdministra(grupo.fichas(), ahora, onCambiar = { f, a -> grupo.cambiar(f.persona.id, admin = a) }, onCerrar = {}) }
        }
        rule.onAllNodesWithText("Nombrar administrador")[1].performScrollTo().performClick()
        rule.onNodeWithText("¿Nombrar a TCL 40 SE administrador?").assertIsDisplayed()
        rule.onNodeWithText("Cancelar").performClick()
        assertFalse(grupo.persona("tcl")!!.admin)
        rule.onNodeWithText("Elegir quién administra").assertIsDisplayed()
    }
}
