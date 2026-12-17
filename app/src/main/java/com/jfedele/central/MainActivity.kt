package com.jfedele.central

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.jfedele.central.ui.CentralTheme
import com.jfedele.central.ui.LocalStatusColors
import com.jfedele.central.ui.Tabular
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CentralTheme { CentralApp(Almacen(this)) } }
    }
}

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CentralApp(almacen: Almacen) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val estado by CentralService.estadoPublico.collectAsStateWithLifecycle()
    var equipos by remember { mutableStateOf(almacen.equipos) }
    var ips by remember { mutableStateOf(Red.direcciones()) }
    var sinRestriccion by remember { mutableStateOf(true) }
    var manual by remember { mutableStateOf<Equipo?>(null) }
    var mostrarPanel by remember { mutableStateOf(false) }
    var claveAdmin by remember { mutableStateOf(almacen.claveAdmin) }
    // Quién administra (ver DialogoAdministra): el mismo grupo que usa la API.
    val grupo = remember { Casa.grupo(ctx) }
    var fichas by remember { mutableStateOf(grupo.fichas()) }
    var sinUso by remember { mutableStateOf(grupo.administradoresSinUso()) }
    var eligiendo by remember { mutableStateOf(false) }
    var errorAdministra by remember { mutableStateOf<String?>(null) }
    fun releerGrupo() { fichas = grupo.fichas(); sinUso = grupo.administradoresSinUso() }

    // Lo que se cambia desde el panel web aparece acá sin reabrir la app.
    val cambios by Almacen.cambios.collectAsStateWithLifecycle()
    LaunchedEffect(cambios) {
        equipos = almacen.equipos
        claveAdmin = almacen.claveAdmin
    }

    fun guardar(lista: List<Equipo>) { equipos = lista; almacen.equipos = lista }
    fun aviso(t: String) = scope.launch { snackbar.showSnackbar(t) }

    // Al volver a la pantalla: direcciones (Tailscale pudo prenderse) y permiso de batería.
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            ips = Red.direcciones()
            releerGrupo()
            sinRestriccion = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        }
    }

    val permisoNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        CentralService.iniciar(ctx)
    }
    fun activar() {
        if (Build.VERSION.SDK_INT >= 33) permisoNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        else CentralService.iniciar(ctx)
    }

    fun escanear() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(ctx, opts).startScan()
            .addOnSuccessListener { code ->
                val v = code.rawValue?.let { VinculoMonitor.parse(it) }
                when {
                    v == null -> aviso("Ese código no es del Monitor del sistema")
                    v.comoEquipo() == null -> manual = Equipo(nombre = v.nombre, mac = "", monitor = v.link,
                        ip = v.link.hosts.firstOrNull { !Red.esTailscale(it) } ?: "")
                    else -> {
                        val nuevo = v.comoEquipo()!!
                        val previo = equipos.firstOrNull { Red.normalizarMac(it.mac) == nuevo.mac }
                        guardar(if (previo != null) equipos.map { if (it.id == previo.id) nuevo.copy(id = previo.id) else it } else equipos + nuevo)
                        aviso("${nuevo.nombre} quedó guardada")
                    }
                }
            }
            .addOnFailureListener { aviso("No se pudo abrir el escáner") }
    }

    CentralPantalla(
        estado = estado, ips = ips, puerto = almacen.puerto, sinRestriccion = sinRestriccion, equipos = equipos,
        snackbar = snackbar,
        onActivar = ::activar,
        onDetener = { CentralService.detener(ctx) },
        onPermitirBateria = {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        },
        onNuevo = { manual = Equipo(nombre = "", mac = "") },
        onEditar = { manual = it },
        onBorrar = { e -> guardar(equipos.filterNot { it.id == e.id }) },
        onEscanear = ::escanear,
        onAdministrar = { mostrarPanel = true },
        avisoAdministracion = avisoAdministradores(sinUso),
        hayPersonas = fichas.isNotEmpty(),
        onElegirAdministra = { releerGrupo(); errorAdministra = null; eligiendo = true },
    )

    if (eligiendo) {
        DialogoAdministra(
            fichas = fichas,
            ahora = System.currentTimeMillis(),
            error = errorAdministra,
            onCambiar = { f, admin ->
                grupo.cambiar(f.persona.id, admin = admin, origen = "Desde la pantalla de la Central.").fold(
                    {
                        errorAdministra = null
                        aviso(if (admin) "${f.persona.nombre} ahora administra la casa" else "${f.persona.nombre} ya no administra la casa")
                    },
                    { e -> errorAdministra = if ((e as? FalloGrupo)?.codigo == Grupo.ULTIMO_ADMIN) "La casa necesita al menos un administrador: nombrá a otra persona antes." else "No se pudo: ${e.message}" },
                )
                releerGrupo()
            },
            onCerrar = { eligiendo = false },
        )
    }

    if (mostrarPanel) {
        val host = ips.firstOrNull { Red.esTailscale(it) } ?: ips.firstOrNull() ?: "127.0.0.1"
        DialogoQr(
            titulo = "Administrar desde otro equipo",
            enlace = Vinculo.panel(host, almacen.puerto, claveAdmin),
            texto = "Panel: http://$host:${almacen.puerto}\n\nEntrá con tu usuario y contraseña. La primera vez, escaneá " +
                "este código para crearlos. Sirve desde cualquier equipo de tu casa o con Tailscale.",
            onCambiarClave = {
                claveAdmin = almacen.cambiarClaveAdmin()
                aviso("Clave de administración nueva: los paneles abiertos se cierran")
            },
            onCerrar = { mostrarPanel = false },
        )
    }

    manual?.let { e ->
        DialogoEquipo(e, onCancelar = { manual = null }) { listo ->
            guardar(if (equipos.any { it.id == listo.id }) equipos.map { if (it.id == listo.id) listo else it } else equipos + listo)
            manual = null
        }
    }
}

/** Pantalla sin estado propio (así se puede dibujar en las pruebas con datos de ejemplo). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CentralPantalla(
    estado: EstadoCentral,
    ips: List<String>,
    puerto: Int,
    sinRestriccion: Boolean,
    equipos: List<Equipo>,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onActivar: () -> Unit = {},
    onDetener: () -> Unit = {},
    onPermitirBateria: () -> Unit = {},
    onNuevo: () -> Unit = {},
    onEditar: (Equipo) -> Unit = {},
    onBorrar: (Equipo) -> Unit = {},
    onEscanear: () -> Unit = {},
    onAdministrar: () -> Unit = {},
    /** Administradores sin dispositivos o sin uso (ver [avisoAdministradores]), o null. */
    avisoAdministracion: String? = null,
    /** Si hay personas en la casa (si no, no hay a quién elegir). */
    hayPersonas: Boolean = false,
    onElegirAdministra: () -> Unit = {},
) {
    Scaffold(
        topBar = { LargeTopAppBar(title = { Text("Central", Modifier.semantics { heading() }) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { TarjetaEstado(estado, ips, puerto, onActivar = onActivar, onDetener = onDetener) }
            if (!sinRestriccion) item {
                Aviso(
                    Icons.Rounded.BatteryAlert,
                    "Android puede cortar la Central para ahorrar batería. Permitile funcionar sin restricciones.",
                    "Permitir",
                    onAccion = onPermitirBateria,
                )
            }
            avisoAdministracion?.let { texto ->
                item { Aviso(Icons.Rounded.AdminPanelSettings, texto, "Elegir", onAccion = onElegirAdministra) }
            }
            if (ips.none { Red.esTailscale(it) }) item {
                Aviso(
                    Icons.Rounded.VpnKeyOff,
                    "Tailscale no está activo en este celular: sólo vas a poder usar la Central desde casa.",
                    null,
                    onAccion = {},
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Equipos", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onNuevo) { Text("Cargar a mano") }
                }
            }
            if (equipos.isEmpty()) item {
                Text(
                    "Escaneá el código del Monitor del sistema de cada PC (Ajustes › Privacidad › Celular), o cargala a mano.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(equipos, key = { it.id }) { e ->
                TarjetaEquipo(e, onEditar = { onEditar(e) }, onBorrar = { onBorrar(e) })
            }
            item {
                OutlinedButton(onClick = onEscanear, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Escanear código del Monitor")
                }
            }
            // Desde la 1.7 no hay QR para vincular celulares: su clave fija no se acepta (ver Credenciales). Los
            // celulares se unen solos (el primero) o con una invitación desde Umbral.
            item {
                OutlinedButton(onClick = onAdministrar, enabled = estado.activa, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Language, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Administrar desde otro equipo")
                }
            }
            // Con el celular de la Central en la mano (como la clave de administración del QR) se puede elegir quién
            // administra aunque nadie pueda hacerlo desde Umbral o el panel (por ejemplo, el rol quedó en un registro viejo).
            if (hayPersonas) item {
                OutlinedButton(onClick = onElegirAdministra, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.AdminPanelSettings, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Elegir quién administra")
                }
            }
        }
    }
}

@Composable
private fun TarjetaEstado(estado: EstadoCentral, ips: List<String>, puerto: Int, onActivar: () -> Unit, onDetener: () -> Unit) {
    val st = LocalStatusColors.current
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (estado.activa) Icons.Rounded.CheckCircle else Icons.Rounded.PowerOff, null,
                    tint = if (estado.activa) st.online else cs.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (estado.activa) "Atendiendo pedidos" else "Apagada",
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
                Switch(checked = estado.activa, onCheckedChange = { if (it) onActivar() else onDetener() })
            }
            Spacer(Modifier.height(8.dp))
            val ts = ips.firstOrNull { Red.esTailscale(it) }
            val lan = ips.firstOrNull { !Red.esTailscale(it) }
            Text("Tailscale: ${ts ?: "inactivo"}", style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = cs.onSurfaceVariant)
            Text("En casa: ${lan ?: "sin Wi-Fi"} · puerto $puerto", style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = cs.onSurfaceVariant)
            estado.ultimo?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant) }
            estado.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.error) }
        }
    }
}

@Composable
private fun Aviso(icono: androidx.compose.ui.graphics.vector.ImageVector, texto: String, accion: String?, onAccion: () -> Unit) {
    val st = LocalStatusColors.current
    Surface(shape = MaterialTheme.shapes.medium, color = st.wakingContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icono, null, tint = st.waking)
            Spacer(Modifier.width(12.dp))
            Text(texto, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (accion != null) TextButton(onClick = onAccion) { Text(accion) }
        }
    }
}

@Composable
private fun TarjetaEquipo(e: Equipo, onEditar: () -> Unit, onBorrar: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onEditar, shape = MaterialTheme.shapes.large, color = cs.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Computer, null, tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(e.nombre, style = MaterialTheme.typography.titleMedium)
                Text(e.mac, style = MaterialTheme.typography.bodySmall.merge(Tabular), color = cs.onSurfaceVariant)
                Text(
                    if (e.monitor != null) "Con Monitor del sistema" else if (e.ip.isNotBlank()) "Estado por ${e.ip}:${e.puerto}" else "Sin chequeo de estado",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            var confirmar by remember { mutableStateOf(false) }
            IconButton(onClick = { confirmar = true }) {
                Icon(Icons.Rounded.DeleteOutline, "Quitar ${e.nombre}", tint = cs.onSurfaceVariant)
            }
            if (confirmar) {
                AlertDialog(
                    onDismissRequest = { confirmar = false },
                    title = { Text("¿Quitar ${e.nombre}?") },
                    text = { Text("No vas a poder encenderla desde afuera hasta que la vuelvas a cargar.") },
                    confirmButton = { TextButton(onClick = { confirmar = false; onBorrar() }) { Text("Quitar") } },
                    dismissButton = { TextButton(onClick = { confirmar = false }) { Text("Cancelar") } },
                )
            }
        }
    }
}

@Composable
internal fun DialogoEquipo(inicial: Equipo, onCancelar: () -> Unit, onGuardar: (Equipo) -> Unit) {
    var nombre by remember { mutableStateOf(inicial.nombre) }
    var mac by remember { mutableStateOf(inicial.mac) }
    var ip by remember { mutableStateOf(inicial.ip) }
    var puerto by remember { mutableStateOf(inicial.puerto.toString()) }
    val macOk = Red.macValida(mac)
    AlertDialog(
        onDismissRequest = onCancelar,
        title = { Text(if (inicial.nombre.isBlank()) "Nuevo equipo" else "Editar equipo") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(nombre, { nombre = it }, label = { Text("Nombre") }, singleLine = true)
                OutlinedTextField(
                    mac, { mac = it }, label = { Text("MAC") }, singleLine = true,
                    isError = mac.isNotBlank() && !macOk,
                    supportingText = { Text("En la PC: ipconfig /all › Dirección física") },
                )
                OutlinedTextField(ip, { ip = it }, label = { Text("IP en casa (opcional)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (inicial.monitor == null) {
                    OutlinedTextField(puerto, { puerto = it.filter(Char::isDigit) }, label = { Text("Puerto para ver si está prendida") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = nombre.isNotBlank() && macOk, onClick = {
                onGuardar(inicial.copy(nombre = nombre.trim(), mac = Red.normalizarMac(mac), ip = ip.trim(),
                    puerto = puerto.toIntOrNull()?.takeIf { it in 1..65535 } ?: 3389))
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onCancelar) { Text("Cancelar") } },
    )
}

@Composable
internal fun DialogoQr(titulo: String, enlace: String, texto: String, onCambiarClave: () -> Unit, onCerrar: () -> Unit) {
    val qr = remember(enlace) { Vinculo.qr(enlace) }
    AlertDialog(
        onDismissRequest = onCerrar,
        title = { Text(titulo) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(qr, titulo, Modifier.size(260.dp))
                Spacer(Modifier.height(12.dp))
                Text(texto, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        },
        confirmButton = { TextButton(onClick = onCerrar) { Text("Listo") } },
        dismissButton = { TextButton(onClick = onCambiarClave) { Text("Cambiar clave") } },
    )
}
