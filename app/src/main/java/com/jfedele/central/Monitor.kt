package com.jfedele.central

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

sealed interface ResultadoMonitor {
    /** La PC respondió: [json] es la respuesta de `/api/v1/estado` tal cual, para pasársela al celular. */
    data class Ok(val json: JSONObject, val host: String) : ResultadoMonitor
    /** El Monitor respondió pero no aceptó la clave (en la PC tocaron «Cambiar clave»). */
    data object Clave : ResultadoMonitor
    /** Ninguna dirección respondió bien: la PC está apagada o el Monitor cerrado. [motivo] dice qué pasó con cada una. */
    data class SinRespuesta(val motivo: String = "") : ResultadoMonitor
}

object Monitor {
    private const val TIMEOUT_MS = 2500

    /**
     * Consulta el estado probando cada dirección. Nunca tira excepción.
     * Va por la ruta normal, sin atarse al Wi-Fi: con una VPN activa (Tailscale) Android no deja atar sockets a otra
     * red (EPERM), y no hace falta porque Tailscale sólo toma 100.64.0.0/10; la red de casa sigue saliendo por el Wi-Fi.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun consultar(link: MonitorLink, red: Network?): ResultadoMonitor = withContext(Dispatchers.IO) {
        // Desde la Central se llega por la red de casa; la IP de Tailscale de la PC queda al final.
        val hosts = link.hosts.sortedBy { Red.esTailscale(it) }
        val motivos = mutableListOf<String>()
        for (host in hosts) {
            val url = runCatching { URL("http", host, link.port, "/api/v1/estado") }.getOrNull() ?: continue
            val conn = runCatching { url.openConnection() as HttpURLConnection }.getOrNull() ?: continue
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("Authorization", "Bearer ${link.key}")
                conn.setRequestProperty("Accept", "application/json")
                when (conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        return@withContext ResultadoMonitor.Ok(JSONObject(body), host)
                    }
                    401 -> return@withContext ResultadoMonitor.Clave
                    else -> { motivos += "$host: HTTP ${conn.responseCode}"; continue }
                }
            } catch (e: Exception) {
                motivos += "$host: ${e.javaClass.simpleName}${e.message?.let { " ($it)" } ?: ""}"
                continue
            } finally {
                conn.disconnect()
            }
        }
        ResultadoMonitor.SinRespuesta(motivos.joinToString("; "))
    }
}
