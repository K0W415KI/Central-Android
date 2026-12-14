package com.jfedele.central

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Cada 15 minutos (lo mínimo que permite Android) revisa que la Central siga atendiendo y, si el sistema la cortó,
 * la vuelve a levantar. La Central está exenta del ahorro de batería, así que puede arrancar su servicio desde acá.
 */
class Vigia : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (Almacen(this).activa && !CentralService.estado.value.activa) CentralService.iniciar(this)
        return false
    }

    override fun onStopJob(params: JobParameters?) = true

    companion object {
        private const val ID = 4781

        fun programar(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(context, Vigia::class.java))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
            )
        }

        fun cancelar(context: Context) = context.getSystemService(JobScheduler::class.java)?.cancel(ID)
    }
}
