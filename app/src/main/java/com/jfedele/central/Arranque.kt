package com.jfedele.central

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Al reiniciar el celular (o actualizar la app), vuelve a levantar la Central si estaba activa. */
class Arranque : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Almacen(context).activa) CentralService.iniciar(context)
    }
}
