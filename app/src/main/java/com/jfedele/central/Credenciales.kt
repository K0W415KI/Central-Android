package com.jfedele.central

/**
 * Qué credenciales reconoce la Central y con qué rol. Lo usan [CentralService] y las pruebas de punta a punta
 * (`CasaDePrueba`): así las dos arman la autenticación igual.
 *
 * **Desde la 1.7 la clave fija de los celulares del QR (`wolcentral://vincular…&k=`, el viejo rol [Rol.CELULAR]) no
 * se acepta más**: ni en la API (401 `clave`, igual que una clave desconocida) ni en la pasarela de video
 * (`ERROR clave`). No era de ninguna persona, así que se salteaba los permisos y no se cortaba al sacar a nadie.
 * Cada celular entra con su propia clave, que consigue con una invitación ([Grupo.unirse]), con su usuario
 * ([Grupo.entrar]) o, en una casa vacía, con el vínculo automático ([Grupo.vincular]).
 *
 * La clave de administración del QR de la Central ([Rol.ADMIN], la de «Administrar desde otro equipo») sigue valiendo
 * sólo para el panel: la administración (`/api/v1/admin…`) y restablecer la contraseña de un administrador. No tiene
 * permisos de persona ([Peticion.permisos] vacíos): no enciende equipos, no lista ni mueve cámaras y la pasarela no la
 * acepta. Quien la tiene, tiene el celular de la Central en la mano; si quiere usar la casa, lo hace como una persona
 * (se invita o restablece la contraseña de un administrador), y eso queda en las novedades.
 */
class Credenciales(
    /** La clave de administración del QR de la Central (se lee cada vez: puede cambiar desde la pantalla). */
    private val claveAdmin: () -> String,
    private val grupo: Grupo,
    private val cuenta: Cuenta,
) {
    private val porClaveFija = Servidor.porClaves { mapOf(Rol.ADMIN to claveAdmin()) }

    /** La clave propia (completa o de avisos) de un dispositivo de una persona de la casa. */
    fun dispositivo(c: String): Rol? = Rol.DISPOSITIVO.takeIf { grupo.validar(c) != null }

    /** Para la API: la clave de administración, la de un dispositivo o una sesión del panel que siga valiendo. */
    fun api(c: String): Rol? = porClaveFija(c) ?: dispositivo(c) ?: Rol.PANEL.takeIf { sesionPanelValida(c) }

    /** Para la pasarela de video: sólo claves de dispositivos (la de administración no ve video). */
    fun pasarela(c: String): Rol? = dispositivo(c)

    /** Si esa clave puede ver esa cámara por la pasarela: la completa de una persona con permiso para ella. */
    fun puedeVer(c: String, camara: String): Boolean =
        grupo.validar(c)?.let { it.completa && it.persona.efectivos.camara(camara) } == true

    /**
     * Una sesión del panel vale si no venció y, si es de una persona, mientras siga en la casa y administrando: sacarla
     * o quitarle el rol cierra el panel enseguida.
     */
    fun sesionPanelValida(token: String): Boolean {
        if (!cuenta.valida(token)) return false
        val persona = cuenta.personaDe(token) ?: return true
        return grupo.persona(persona)?.admin == true
    }
}
