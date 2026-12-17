package com.jfedele.central

import android.content.Context

/**
 * El grupo y las novedades de la casa, uno por proceso: los comparten el servicio (la API) y la pantalla de la
 * Central («Elegir quién administra»). [Grupo] sincroniza sus lecturas y escrituras por instancia, así que dos
 * instancias sobre el mismo almacén podrían pisarse.
 */
object Casa {
    private var novedades: Novedades? = null
    private var grupo: Grupo? = null

    @Synchronized
    fun novedades(context: Context): Novedades = novedades ?: Novedades(Almacen(context)).also { novedades = it }

    @Synchronized
    fun grupo(context: Context): Grupo = grupo ?: Grupo(Almacen(context), novedades = novedades(context)).also { grupo = it }
}
