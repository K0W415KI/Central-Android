package com.jfedele.central

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Versión publicada en GitHub Releases con su APK. */
data class Publicada(val version: String, val apk: String, val tamano: Long)

/**
 * Actualización desatendida desde GitHub Releases: la Central queda en casa con la pantalla apagada, así que no hay
 * a quién mostrarle un aviso. Baja el APK, verifica que esté firmado con la misma clave que la instalada y lo
 * instala con PackageInstaller sin pedir confirmación (Android 12+ lo permite cuando la app se actualiza a sí misma
 * y figura como su propio instalador). Después de instalarse, Android la relanza ([Arranque], MY_PACKAGE_REPLACED).
 */
object Actualizador {
    private const val REPO = "K0W415KI/Umbral-Central"
    private const val ULTIMA = "https://api.github.com/repos/$REPO/releases/latest"
    /** Página web del último release: redirige a `…/releases/tag/vX.Y.Z` y no cuenta para el límite de la API. */
    private const val WEB_ULTIMA = "https://github.com/$REPO/releases/latest"

    /** Nombre del APK en cada release (así se publican desde la 1.6.1). */
    fun nombreApk(version: String) = "Umbral-Central-$version.apk"

    /** Versión a partir de la redirección de la página web (`Location: …/releases/tag/v1.6.2`). */
    fun versionDeRedireccion(location: String?): String? {
        val tag = location?.substringAfter("/releases/tag/", "")?.substringBefore('?')?.substringBefore('#').orEmpty()
        val v = java.net.URLDecoder.decode(tag, "UTF-8").trim().removePrefix("v").removePrefix("V")
        return v.takeIf { it.isNotEmpty() && it.first().isDigit() && it.all { c -> c.isDigit() || c == '.' } }
    }

    /** Lo publicado armado desde la página web: sin tamaño (se verifica igual la firma del APK). */
    fun desdeWeb(location: String?): Publicada? = versionDeRedireccion(location)?.let { v ->
        Publicada(v, "https://github.com/$REPO/releases/download/v$v/${nombreApk(v)}", 0L)
    }
    private val enCurso = Mutex()
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val ocupado: Boolean get() = enCurso.isLocked

    /** Lee la respuesta de `releases/latest`. Null si no es un release final con APK por https. */
    fun parsear(json: String): Publicada? {
        val o = JSONObject(json)
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val v = o.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        if (v.isBlank()) return null
        val assets = o.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) } ?: return null
        val url = apk.optString("browser_download_url")
        if (!url.startsWith("https://")) return null
        return Publicada(v, url, apk.optLong("size"))
    }

    /** «1.10» > «1.9»; los números que faltan cuentan como 0. */
    fun esMasNueva(remota: String, actual: String): Boolean {
        fun partes(v: String) = v.trim().removePrefix("v").split('.', '-', '+').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val r = partes(remota); val a = partes(actual)
        for (i in 0 until maxOf(r.size, a.size)) {
            val d = r.getOrElse(i) { 0 } - a.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    fun versionActual(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /**
     * Consulta GitHub y anota lo disponible. Primero la API; si no contesta 200 (403/429 cuando la casa agotó las 60
     * consultas por hora sin autenticar), la página web, que no tiene ese límite. Nunca tira excepción.
     */
    suspend fun buscar(ctx: Context): Publicada? = withContext(Dispatchers.IO) {
        val a = Almacen(ctx)
        val p = runCatching {
            val c = URL(ULTIMA).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                if (c.responseCode == 200) parsear(c.inputStream.bufferedReader().use { it.readText() }) else null
            } finally { c.disconnect() }
        }.getOrNull() ?: runCatching {
            val c = URL(WEB_ULTIMA).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.instanceFollowRedirects = false
                c.requestMethod = "HEAD"
                if (c.responseCode in 300..399) desdeWeb(c.getHeaderField("Location")) else null
            } finally { c.disconnect() }
        }.getOrNull()
        a.actRevision = System.currentTimeMillis()
        a.actDisponible = p?.version?.takeIf { esMasNueva(it, versionActual(ctx)) }
        p
    }

    /** Busca y, si hay una versión más nueva, la baja, la verifica y la instala. Corre en segundo plano. */
    fun actualizar(ctx: Context, aunqueSeaManual: Boolean = true) {
        val app = ctx.applicationContext
        alcance.launch {
            if (!enCurso.tryLock()) return@launch
            val a = Almacen(app)
            try {
                if (!aunqueSeaManual && !a.actualizarSola) return@launch
                // Android puede tardar en aplicar una instalación (Play Protect la revisa); arrancar otra encima hace
                // que pida confirmación en pantalla.
                if (a.instalacionEnCurso) return@launch
                val p = buscar(app)
                if (p == null || !esMasNueva(p.version, versionActual(app))) {
                    a.actEstado = "Al día (${versionActual(app)})"
                    return@launch
                }
                a.actEstado = "Descargando ${p.version}…"
                val apk = descargar(app, p)
                verificarFirma(app, apk)
                a.actEstado = "Instalando ${p.version}…"
                a.actPendiente = p.version
                instalar(app, apk)
            } catch (e: Exception) {
                a.actEstado = "No se pudo actualizar: ${e.message ?: e.javaClass.simpleName}"
                a.actPendiente = null
            } finally {
                enCurso.unlock()
            }
        }
    }

    private fun descargar(ctx: Context, p: Publicada): File {
        val dir = File(ctx.cacheDir, "actualizaciones").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "Central-${p.version}.apk")
        val c = URL(p.apk).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 60_000
            require(c.responseCode == 200) { "GitHub respondió ${c.responseCode}" }
            c.inputStream.use { i -> out.outputStream().use { i.copyTo(it) } }
        } finally { c.disconnect() }
        require(p.tamano <= 0 || out.length() == p.tamano) { "la descarga quedó incompleta" }
        return out
    }

    /** El APK tiene que ser de esta misma app y estar firmado con la misma clave que la instalada. */
    private fun verificarFirma(ctx: Context, apk: File) {
        val pm = ctx.packageManager
        val nueva = pm.getPackageArchiveInfo(apk.path, firmas()) ?: error("el archivo bajado no es un APK válido")
        require(nueva.packageName == ctx.packageName) { "el APK es de otra app (${nueva.packageName})" }
        val instalada = pm.getPackageInfo(ctx.packageName, firmas())
        require(huellas(nueva).isNotEmpty() && huellas(nueva) == huellas(instalada)) { "el APK no está firmado con la clave de la Central" }
    }

    @Suppress("DEPRECATION")
    private fun firmas() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun huellas(p: android.content.pm.PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures
        return certs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun instalar(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("central.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, Intent(ctx, ResultadoInstalacion::class.java), flags)
            s.commit(pending.intentSender)
        }
    }

    // ---- Revisión diaria ----

    private const val TRABAJO = 4782

    fun programar(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        // Reprogramar si quedó el trabajo de una versión anterior sin la condición de celular quieto.
        val previo = js.getPendingJob(TRABAJO)
        if (previo != null && previo.isRequireDeviceIdle) return
        previo?.let { js.cancel(TRABAJO) }
        js.schedule(
            JobInfo.Builder(TRABAJO, ComponentName(ctx, RevisionDiaria::class.java))
                .setPeriodic(24 * 3_600_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                // Con la pantalla encendida, Play Protect puede pedir confirmación y esperar a que alguien toque;
                // con el celular quieto y apagado (como queda siempre) la aprobó sola. Se actualiza así.
                .setRequiresDeviceIdle(true)
                .setPersisted(true)
                .build()
        )
    }
}

/** Una vez por día (con Wi-Fi): si «Actualizar sola» está activado, busca e instala. */
class RevisionDiaria : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Actualizador.actualizar(this, aunqueSeaManual = false)
        return false
    }

    override fun onStopJob(params: JobParameters?) = true
}

/**
 * Resultado de la instalación. Si Android pide confirmación (por ejemplo, si la Central no figura como su propio
 * instalador), abre la pantalla de confirmación y lo anota para que se vea desde WOL o el panel.
 */
class ResultadoInstalacion : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val a = Almacen(ctx)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                a.actEstado = "Esperando que alguien confirme la instalación en la pantalla de la Central"
                @Suppress("DEPRECATION")
                val confirmar = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirmar?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            PackageInstaller.STATUS_SUCCESS -> a.actEstado = "Actualizada a ${Actualizador.versionActual(ctx)}"
            else -> {
                a.actEstado = "No se pudo instalar: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "error desconocido")
                a.actPendiente = null
            }
        }
    }
}
