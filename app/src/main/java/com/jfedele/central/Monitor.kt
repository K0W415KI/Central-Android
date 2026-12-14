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
    /** Ninguna dirección respondió: la PC está apagada o el Monitor cerrado. */
    data object SinRespuesta : ResultadoMonitor
}

object Monitor {
    private const val TIMEOUT_MS = 2500

    /** Consulta el estado probando cada dirección por la red de casa. Nunca tira excepción. */
    suspend fun consultar(link: MonitorLink, red: Network?): ResultadoMonitor = withContext(Dispatchers.IO) {
        // Desde la Central se llega por la red de casa; la IP de Tailscale de la PC queda al final.
        val hosts = link.hosts.sortedBy { Red.esTailscale(it) }
        for (host in hosts) {
            val url = runCatching { URL("http", host, link.port, "/api/v1/estado") }.getOrNull() ?: continue
            val conn = runCatching { (red?.openConnection(url) ?: url.openConnection()) as HttpURLConnection }.getOrNull() ?: continue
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
                    else -> continue
                }
            } catch (_: Exception) {
                continue
            } finally {
                conn.disconnect()
            }
        }
        ResultadoMonitor.SinRespuesta
    }
}
