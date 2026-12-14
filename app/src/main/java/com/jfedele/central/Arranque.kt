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
        if (Almacen(context).activa) CentralService.iniciar(context)
    }
}
