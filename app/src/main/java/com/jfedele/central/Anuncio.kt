package com.jfedele.central

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Anuncia la Central en el Wi-Fi de casa (NSD/mDNS, `_wolcentral._tcp`) para que las apps la encuentren solas la
 * primera vez, sin QR ni escribir nada. El TXT lleva la IP de Tailscale (`ts`), por la que después se vinculan.
 * Si cambia la IP de Tailscale (o aparece), vuelve a anunciarse.
 */
class Anuncio(context: Context, private val puerto: Int) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var registrado: NsdManager.RegistrationListener? = null
    private var tsAnunciada: String? = null

    fun iniciar() {
        alcance.launch {
            while (isActive) {
                val ts = Red.direcciones().firstOrNull { Red.esTailscale(it) }
                if (registrado == null || ts != tsAnunciada) {
                    quitar()
                    registrar(ts)
                }
                delay(5 * 60_000L)
            }
        }
    }

    private fun registrar(ts: String?) {
        val info = NsdServiceInfo().apply {
            serviceName = "Central ${Build.MODEL ?: ""}".trim()
            serviceType = TIPO
            port = puerto
            setAttribute("v", "1")
            setAttribute("n", Build.MODEL ?: "Central")
            ts?.let { setAttribute("ts", it) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, error: Int) { registrado = null }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, error: Int) {}
        }
        runCatching { nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); registrado = l; tsAnunciada = ts }
    }

    private fun quitar() {
        registrado?.let { runCatching { nsd?.unregisterService(it) } }
        registrado = null
    }

    fun detener() {
        alcance.cancel()
        quitar()
    }

    companion object {
        const val TIPO = "_wolcentral._tcp"
    }
}
