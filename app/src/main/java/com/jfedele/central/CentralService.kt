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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.InetAddress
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
    }

    private fun iniciarServidor() {
        val almacen = Almacen(this)
        val ctx = applicationContext
        val acciones = object : Acciones {
            override suspend fun encender(e: Equipo) = Red.encender(ctx, e.mac)
            override suspend fun responde(e: Equipo) = Red.responde(ctx, e.ip, e.puerto)
            override suspend fun monitor(link: MonitorLink) = Monitor.consultar(link, Red.redDeCasa(ctx))
        }
        val api = Api({ almacen.equipos }, acciones, BuildConfigVersion.nombre(this))
        val s = Servidor(almacen.puerto, { almacen.clave }, api::atender, ::anotarAcceso)
        try {
            s.iniciar()
            servidor = s
            estado.value = EstadoCentral(activa = true)
        } catch (e: Exception) {
            estado.value = EstadoCentral(activa = false, error = "No se pudo abrir el puerto ${almacen.puerto}: ${e.message}")
            stopSelf()
        }
    }

    private fun anotarAcceso(ip: InetAddress) {
        val hora = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val desde = if (Red.esTailscale(ip.hostAddress ?: "")) "por Tailscale" else "en casa"
        val texto = "Último pedido: $hora, $desde"
        estado.value = estado.value.copy(ultimo = texto)
        getSystemService(NotificationManager::class.java).notify(NOTIF, notificacion(texto))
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
        servidor?.detener()
        servidor = null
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
        }

        fun detener(context: Context) {
            Almacen(context).activa = false
            context.stopService(Intent(context, CentralService::class.java))
        }
    }
}

/** Versión instalada, para informarla en la API. */
object BuildConfigVersion {
    fun nombre(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}
