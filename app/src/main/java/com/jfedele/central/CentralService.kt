package com.jfedele.central

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Estado que muestra la pantalla. */
data class EstadoCentral(val activa: Boolean = false, val ultimo: String? = null, val error: String? = null)

/**
 * Servicio en primer plano que mantiene el servidor escuchando. Retiene la CPU y el Wi-Fi despiertos:
 * la Central queda enchufada, así que el consumo no importa y sí que conteste a cualquier hora.
 */
class CentralService : Service() {
    private var servidor: Servidor? = null
    private var pasarela: Pasarela? = null
    private var anuncio: Anuncio? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "Central activa", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Aviso fijo mientras la Central atiende pedidos"
            }
        )
        ServiceCompat.startForeground(
            this, NOTIF, notificacion("Esperando pedidos"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "central:servidor").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "central:wifi").apply { setReferenceCounted(false); acquire() }
        iniciarServidor()
        Vigia.programar(this)
        Actualizador.programar(this)
        BusquedaDiaria.programar(this)
    }

    private val accesos = ArrayDeque<JSONObject>()
    private val desde = System.currentTimeMillis()

    private fun iniciarServidor() {
        val almacen = Almacen(this)
        val ctx = applicationContext
        val version = BuildConfigVersion.nombre(this)
        val acciones = object : Acciones {
            override suspend fun encender(e: Equipo) = Red.encender(ctx, e.mac)
            override suspend fun responde(e: Equipo) = Red.responde(ctx, e.ip, e.puerto)
            override suspend fun monitor(link: MonitorLink) = Monitor.consultar(link, Red.redDeCasa(ctx))
        }
        val datos = object : Datos {
            override var equipos: List<Equipo>
                get() = almacen.equipos
                set(v) { almacen.equipos = v }
            override fun info() = infoCentral(version, almacen.puerto)
            override fun enlaceCelulares() = Vinculo.enlace(Build.MODEL ?: "Central", Red.direcciones(), almacen.puerto, almacen.clave)
            override fun cambiarClaveCelulares(): String { almacen.cambiarClave(); return enlaceCelulares() }
            override fun qrPng(texto: String) = Vinculo.qrPng(texto)
            override val cuenta = Cuenta(almacen)
            override fun actualizacion(): JSONObject = JSONObject()
                .put("actual", Actualizador.versionActual(ctx))
                .put("disponible", almacen.actDisponible ?: JSONObject.NULL)
                .put("automatica", almacen.actualizarSola)
                .put("ultimaRevision", almacen.actRevision.takeIf { it > 0 } ?: JSONObject.NULL)
                .put("estado", almacen.actEstado ?: JSONObject.NULL)
                .put("enCurso", Actualizador.ocupado || almacen.instalacionEnCurso)
            override suspend fun buscarActualizacion(): JSONObject { Actualizador.buscar(ctx); return actualizacion() }
            override fun instalarActualizacion() = Actualizador.actualizar(ctx)
            override fun actualizarSola(si: Boolean) { almacen.actualizarSola = si }
            override val novedades = Novedades(almacen)
            override val grupo = Grupo(almacen, novedades = novedades)
            override fun datosCentral(): JSONObject = JSONObject()
                .put("nombre", Build.MODEL ?: "Central")
                .put("hosts", JSONArray(Red.direcciones()))
                .put("puerto", almacen.puerto)
                .put("pasarela", almacen.puerto + 1)
        }
        val almacenCamaras = AlmacenCamaras(this)
        val router = Router(almacen, datos.novedades)
        val api = Api(datos, acciones, version, router = ApiRouter(router), camaras = ApiCamaras(almacenCamaras, { almacen.puerto + 1 }, Descubrimiento.buscador(this)))
        val porClave = Servidor.porClaves { mapOf(Rol.ADMIN to almacen.claveAdmin, Rol.CELULAR to almacen.clave) }
        // Clave fija (QR) o clave propia (completa o de avisos) de un dispositivo de la casa.
        val porClaveODispositivo: (String) -> Rol? = { c -> porClave(c) ?: Rol.DISPOSITIVO.takeIf { datos.grupo.validar(c) != null } }
        // La pasarela, sólo con la clave completa y con permiso para esa cámara (las claves fijas ven todas).
        val puedeVer: (String, String) -> Boolean = { c, camara ->
            porClave(c) != null || datos.grupo.validar(c)?.let { it.completa && it.persona.efectivos.camara(camara) } == true
        }
        val s = Servidor(
            almacen.puerto,
            { credencial -> porClaveODispositivo(credencial) ?: Rol.PANEL.takeIf { sesionPanelValida(datos, credencial) } },
            api::atender, ::anotarAcceso,
            { p -> (if (p.metodo == "GET") archivoPanel(p.ruta) else null) ?: api.publico(p) },
        )
        // Pasarela de video de las cámaras (puerto de la API + 1). Si no abre, la Central sigue sin video de cámaras.
        val p = Pasarela(almacen.puerto + 1, porClaveODispositivo, { almacenCamaras.camaras }, { ip, rol, c ->
            anotarAcceso(Peticion("VIDEO", "/camaras/${c.id}", ip, rol))
        }, puedeVer = puedeVer)
        runCatching { p.iniciar(); pasarela = p }
        try {
            s.iniciar()
            servidor = s
            estado.value = EstadoCentral(activa = true)
            anuncio = Anuncio(this, almacen.puerto).also { it.iniciar() }
            vigilar(datos, acciones, router)
        } catch (e: Exception) {
            estado.value = EstadoCentral(activa = false, error = "No se pudo abrir el puerto ${almacen.puerto}: ${e.message}")
            stopSelf()
        }
    }

    /**
     * Una sesión del panel vale si no venció y, si es de una persona, mientras siga en la casa y administrando: sacarla
     * o quitarle el rol cierra el panel enseguida.
     */
    private fun sesionPanelValida(datos: Datos, token: String): Boolean {
        if (!datos.cuenta.valida(token)) return false
        val persona = datos.cuenta.personaDe(token) ?: return true
        return datos.grupo.persona(persona)?.admin == true
    }

    private fun anotarAcceso(p: Peticion) {
        val ip = p.ip.hostAddress ?: "?"
        val hora = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val via = if (Red.esTailscale(ip)) "por Tailscale" else "en casa"
        synchronized(accesos) {
            accesos.addFirst(
                JSONObject().put("hora", System.currentTimeMillis()).put("ip", ip).put("tailscale", Red.esTailscale(ip))
                    .put("metodo", p.metodo).put("ruta", p.ruta).put("panel", p.rol.administra)
            )
            while (accesos.size > 30) accesos.removeLast()
        }
        // El panel consulta seguido: no cuenta como «pedido» en el aviso fijo.
        if (p.rol.administra) return
        val texto = "Último pedido: $hora, $via"
        estado.value = estado.value.copy(ultimo = texto)
        getSystemService(NotificationManager::class.java).notify(NOTIF, notificacion(texto))
    }

    private val vigilancia = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Una vez por minuto mira las PC (Monitor o puerto) y la batería de la Central, y anota en las novedades lo que
     * cambió. Sólo junta: el Monitor sigue decidiendo qué es un incidente.
     */
    private fun vigilar(datos: Datos, acciones: Acciones, router: Router) {
        val vigilante = Vigilante(datos.novedades)
        vigilancia.launch {
            var vuelta = 0
            while (isActive) {
                // Cada 5 minutos, los equipos del router (si está configurado): avisa los que aparecen por primera vez.
                if (vuelta++ % 5 == 0 && router.config != null) {
                    router.equipos(maxEdadMs = 0).onSuccess { router.revisarNuevos(it) }
                }
                runCatching {
                    val estados = datos.equipos.map { e ->
                        async {
                            val m = e.monitor?.let { acciones.monitor(it) }
                            when {
                                m is ResultadoMonitor.Ok -> EstadoEquipo(e.id, e.nombre, true, incidentes(m.json))
                                m is ResultadoMonitor.Clave -> EstadoEquipo(e.id, e.nombre, true)
                                e.ip.isNotBlank() -> EstadoEquipo(e.id, e.nombre, acciones.responde(e))
                                e.monitor != null -> EstadoEquipo(e.id, e.nombre, false)
                                else -> EstadoEquipo(e.id, e.nombre, null)
                            }
                        }
                    }.awaitAll()
                    vigilante.equipos(estados)
                    vigilante.bateria(bateria())
                }
                delay(60_000)
            }
        }
    }

    private fun incidentes(estado: JSONObject): List<Incidente> {
        val a = estado.optJSONArray("incidentes") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Incidente(it.optString("id"), it.optString("titulo"), it.optString("nivel")) }
    }

    private fun bateria(): EstadoBateria {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val nivel = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
        val escala = (b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        return EstadoBateria(nivel?.let { it * 100 / escala }, (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0, temp?.div(10.0))
    }

    /** Lo que muestra el panel web sobre la Central misma. */
    private fun infoCentral(version: String, puerto: Int): JSONObject {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bateria = b?.let {
            val nivel = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val escala = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val temp = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            JSONObject()
                .put("nivel", if (nivel >= 0) nivel * 100 / escala else JSONObject.NULL)
                .put("enchufada", it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
                .put("temperatura", if (temp != Int.MIN_VALUE) temp / 10.0 else JSONObject.NULL)
                .put("salud", when (it.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
                    BatteryManager.BATTERY_HEALTH_GOOD -> "buena"
                    BatteryManager.BATTERY_HEALTH_OVERHEAT -> "recalentada"
                    BatteryManager.BATTERY_HEALTH_DEAD -> "agotada"
                    BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "sobretensión"
                    BatteryManager.BATTERY_HEALTH_COLD -> "fría"
                    else -> "desconocida"
                })
        }
        val direcciones = Red.direcciones()
        @Suppress("DEPRECATION")
        val rssi = runCatching { (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.rssi }
            .getOrNull()?.takeIf { it in -126..0 }
        val salud = JSONObject()
            .put("sinRestriccionBateria", getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            .put("tailscale", direcciones.any { Red.esTailscale(it) })
            .put("wifi", direcciones.any { !Red.esTailscale(it) })
            .put("senalWifi", rssi ?: JSONObject.NULL)
            .put("desbloqueado", getSystemService(android.os.UserManager::class.java)?.isUserUnlocked ?: true)
            .put("encendidoDesde", System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime())
        return JSONObject()
            .put("salud", salud)
            .put("nombre", Build.MODEL ?: "Central")
            .put("android", Build.VERSION.RELEASE)
            .put("version", version)
            .put("puerto", puerto)
            .put("direcciones", JSONArray(direcciones))
            .put("activaDesde", desde)
            .put("bateria", bateria ?: JSONObject.NULL)
            .put("accesos", JSONArray(synchronized(accesos) { accesos.toList() }))
    }

    /** Archivos del panel web (sin datos: se entregan sin clave). */
    private fun archivoPanel(ruta: String): Respuesta? {
        val (archivo, tipo) = when (ruta) {
            "/", "/index.html" -> "panel/index.html" to "text/html; charset=utf-8"
            "/panel.css" -> "panel/panel.css" to "text/css; charset=utf-8"
            "/panel.js" -> "panel/panel.js" to "text/javascript; charset=utf-8"
            else -> return null
        }
        val datos = runCatching { assets.open(archivo).use { it.readBytes() } }.getOrNull() ?: return null
        return Respuesta(200, datos, tipo, mapOf(
            "Content-Security-Policy" to "default-src 'self'; img-src 'self' blob:; style-src 'self'; script-src 'self'; " +
                "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
        ))
    }

    private fun notificacion(texto: String): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Central activa")
            .setContentText(texto)
            .setContentIntent(abrir)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        vigilancia.cancel()
        servidor?.detener()
        servidor = null
        pasarela?.detener()
        pasarela = null
        anuncio?.detener()
        anuncio = null
        runCatching { cpu?.release() }
        runCatching { wifi?.release() }
        estado.value = estado.value.copy(activa = false)
        super.onDestroy()
    }

    companion object {
        private const val CANAL = "central"
        private const val NOTIF = 1

        val estado = MutableStateFlow(EstadoCentral())
        val estadoPublico: StateFlow<EstadoCentral> get() = estado

        fun iniciar(context: Context) {
            Almacen(context).activa = true
            ContextCompat.startForegroundService(context, Intent(context, CentralService::class.java))
            Vigia.programar(context)
        }

        fun detener(context: Context) {
            Almacen(context).activa = false
            Vigia.cancelar(context)
            context.stopService(Intent(context, CentralService::class.java))
        }
    }
}

/** Versión instalada, para informarla en la API. */
object BuildConfigVersion {
    fun nombre(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}
