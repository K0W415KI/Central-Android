package com.jfedele.central

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Al reiniciar el celular (o actualizar la app), vuelve a levantar la Central si estaba activa.
 * `LOCKED_BOOT_COMPLETED` llega antes de que alguien ponga el PIN: la Central arranca igual (sus datos están en el
 * almacenamiento protegido por dispositivo). `BOOT_COMPLETED` llega después del primer desbloqueo.
 */
class Arranque : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val acciones = setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
        if (intent.action !in acciones) return
        val a = Almacen(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val fecha = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            val version = Actualizador.versionActual(context)
            // Sólo es «sola» si la instalación la inició la propia Central (no un `adb install` por cable).
            val propia = if (android.os.Build.VERSION.SDK_INT >= 30) {
                runCatching { context.packageManager.getInstallSourceInfo(context.packageName).initiatingPackageName }
                    .getOrNull() == context.packageName
            } else a.actPendiente != null
            a.actEstado = if (propia) "Actualizada sola a $version el $fecha" else "Instalada a mano (por cable) la $version el $fecha"
            a.actPendiente = null
            a.actDisponible = null
        }
        if (a.activa) CentralService.iniciar(context)
    }
}
