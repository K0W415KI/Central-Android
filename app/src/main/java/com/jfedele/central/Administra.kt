package com.jfedele.central

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jfedele.central.ui.LocalStatusColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Una persona con sus dispositivos, para elegirla sin confundirla con otra: nombre, usuario, modelo y último uso. */
data class FichaPersona(val persona: Persona, val dispositivos: List<Dispositivo>) {
    val ultimo: Long get() = dispositivos.maxOfOrNull { it.ultimo } ?: 0L
}

/** Las personas de la casa con sus dispositivos, de la que se usó más recientemente a la que hace más que no. */
fun Grupo.fichas(): List<FichaPersona> {
    val todos = dispositivos()
    return personas().map { p -> FichaPersona(p, todos.filter { it.persona == p.id }.sortedByDescending { it.ultimo }) }
        .sortedByDescending { it.ultimo }
}

/** El aviso de la pantalla (y del panel) cuando hay administradores que nadie parece estar usando, o null. */
fun avisoAdministradores(lista: List<AdministradorSinUso>): String? {
    if (lista.isEmpty()) return null
    val quienes = lista.joinToString(", ") {
        it.persona.nombre + if (it.motivo == AdministradorSinUso.SIN_DISPOSITIVOS) " (sin dispositivos)" else " (sin uso desde ${fechaCorta(it.ultimo)})"
    }
    return "Hay administradores sin dispositivos o sin uso hace más de ${Grupo.DIAS_SIN_USO} días: $quienes. " +
        "Si es un registro viejo, elegí quién administra y sacalo."
}

fun fechaCorta(ms: Long): String = if (ms <= 0) "nunca" else SimpleDateFormat("dd/MM/yy HH:mm", Locale("es", "AR")).format(Date(ms))

/** «hoy», «ayer» o «hace N días» (para leer de un vistazo cuál es el celular que se usa). */
fun haceCuanto(ms: Long, ahora: Long): String {
    if (ms <= 0) return "nunca"
    val dias = ((ahora - ms) / 86_400_000L).coerceAtLeast(0)
    return when (dias) {
        0L -> "hoy"
        1L -> "ayer"
        else -> "hace $dias días"
    }
}

/**
 * «Elegir quién administra», en la pantalla de la Central. Para cuando el administrador quedó en un registro viejo
 * (por ejemplo, un celular que se volvió a vincular en la 1.6) y nadie puede nombrar a otro desde Umbral ni desde el
 * panel. Vale lo mismo que la clave de administración del QR: quien ve esta pantalla tiene el celular de la Central en
 * la mano. Cada cambio se confirma mostrando nombre, modelo y último uso, y queda en las novedades de los
 * administradores. Respeta [Grupo.ULTIMO_ADMIN]: no se puede quitar el rol al único que administra.
 */
@Composable
fun DialogoAdministra(
    fichas: List<FichaPersona>,
    ahora: Long,
    error: String? = null,
    /** Una persona a confirmar ya elegida (para las capturas); null para empezar por la lista. */
    confirmandoInicial: Pair<FichaPersona, Boolean>? = null,
    onCambiar: (FichaPersona, Boolean) -> Unit,
    onCerrar: () -> Unit,
) {
    var confirmando by remember { mutableStateOf(confirmandoInicial) }
    confirmando?.let { (f, admin) ->
        ConfirmarAdministra(f, admin, ahora, onConfirmar = { confirmando = null; onCambiar(f, admin) }, onCancelar = { confirmando = null })
        return
    }
    val admins = fichas.count { it.persona.admin }
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onCerrar,
        icon = { Icon(Icons.Rounded.AdminPanelSettings, null) },
        title = { Text("Elegir quién administra") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Quien administra puede invitar, sacar gente y cambiar la Central. Fijate el modelo y el último uso " +
                        "para no confundirte: un celular que se volvió a vincular aparece dos veces.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                )
                error?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodyMedium) }
                fichas.forEach { f ->
                    TarjetaPersona(f, ahora) {
                        val unicoAdmin = f.persona.admin && admins == 1
                        if (f.persona.admin) {
                            OutlinedButton(onClick = { confirmando = f to false }, enabled = !unicoAdmin) { Text("Quitar administrador") }
                            if (unicoAdmin) {
                                Text(
                                    "Es la única persona que administra: nombrá a otra antes.",
                                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                                )
                            }
                        } else {
                            Button(onClick = { confirmando = f to true }) { Text("Nombrar administrador") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onCerrar) { Text("Listo") } },
    )
}

/** La ficha de una persona: nombre, rol, usuario y cada dispositivo con modelo, vinculado y último uso. */
@Composable
private fun TarjetaPersona(f: FichaPersona, ahora: Long, acciones: @Composable ColumnScope.() -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val st = LocalStatusColors.current
    Surface(shape = MaterialTheme.shapes.medium, color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.persona.nombre, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                if (f.persona.admin) {
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Rounded.AdminPanelSettings, null, Modifier.size(18.dp), tint = cs.primary)
                    Text(" Administra", style = MaterialTheme.typography.labelLarge, color = cs.primary)
                }
            }
            Text(
                f.persona.usuario?.let { "Usuario: $it" } ?: "Sin usuario",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            if (f.dispositivos.isEmpty()) {
                Text("Sin dispositivos", style = MaterialTheme.typography.bodyMedium, color = st.waking, fontWeight = FontWeight.SemiBold)
            }
            f.dispositivos.forEach { d ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(16.dp).padding(top = 2.dp), tint = cs.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text(d.modelo, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Último uso ${fechaCorta(d.ultimo)} (${haceCuanto(d.ultimo, ahora)}) · vinculado ${fechaCorta(d.creado)}",
                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
            acciones()
        }
    }
}

/** Confirmación con la ficha completa de la persona elegida: el botón dice a quién y qué. */
@Composable
internal fun ConfirmarAdministra(f: FichaPersona, admin: Boolean, ahora: Long, onConfirmar: () -> Unit, onCancelar: () -> Unit) {
    val nombre = f.persona.nombre
    AlertDialog(
        onDismissRequest = onCancelar,
        title = { Text(if (admin) "¿Nombrar a $nombre administrador?" else "¿Quitarle el rol de administrador a $nombre?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Revisá que sea la persona correcta:", style = MaterialTheme.typography.bodyMedium)
                TarjetaPersona(f, ahora)
                Text(
                    if (admin) "Va a poder invitar, sacar gente y cambiar la Central desde Umbral y el panel."
                    else "Deja de poder invitar y administrar. Sigue en la casa con sus permisos.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirmar) { Text(if (admin) "Nombrar a $nombre" else "Quitarle el rol") }
        },
        dismissButton = { TextButton(onClick = onCancelar) { Text("Cancelar") } },
    )
}
