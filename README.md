<p align="center"><img src="docs/logo.png" alt="Umbral" width="480"></p>

# Umbral Central — el celular viejo que queda en casa

App Android que convierte un celular viejo, enchufado y conectado al Wi-Fi de casa, en la **central** de [Umbral](https://github.com/K0W415KI/Umbral): desde cualquier lado, por **Tailscale**, los celulares de la casa encienden las PC, ven las cámaras, saben quién está y reciben avisos.

Sirve aunque el proveedor de internet use CGNAT: no se abre ningún puerto en el router.

| Activa (oscuro) | Activa (claro) | Primera vez |
|---|---|---|
| ![](screenshots/1_activa_oscuro.png) | ![](screenshots/2_activa_claro.png) | ![](screenshots/3_primera_vez.png) |

**Panel web de administración** (desde el navegador de cualquier equipo de la casa o de Tailscale):

![](screenshots/5_panel_web.jpg)

## Qué hace y qué no

La Central **centraliza**: recibe los pedidos de los celulares y los reenvía en la red de casa, y guarda el registro de equipos y claves. Las tareas de cada sistema quedan en él: encender y ver el estado de una PC se hace desde **Umbral**; las métricas y alertas son del **Monitor del sistema**; el video, de cada cámara. Por eso ni la pantalla ni el panel tienen botón de encender ni muestran el estado de las PC.

Además de reenviar, la Central:
- lleva el **grupo de la casa**: personas con usuario y contraseña, cada una con sus dispositivos y sus permisos (qué equipos y cámaras ve, si ve el Monitor y dónde están los demás). El primer celular de una casa vacía se une solo y administra; los demás entran con una **invitación** de un solo uso;
- junta **novedades** para los avisos (PC encendida, incidente crítico del Monitor, Central desenchufada o caliente, llegadas, cámaras y equipos nuevos);
- **busca cámaras** en la red una vez por día (WS-Discovery de ONVIF y barrido del puerto 554), para que un administrador las agregue;
- lee los equipos conectados al **router** (Sagemcom F@st), sólo lectura.

```
Umbral (afuera) ──Tailscale──► Central (celular viejo en casa) ──Wi-Fi──► PC, cámaras, router
                                  · manda el magic packet en la red de casa
                                  · le consulta al Monitor del sistema
```

## Puesta en marcha

1. En el celular viejo: instalá **Tailscale** (misma cuenta que tu celular) e instalá el APK de la Central.
2. Abrí la Central y activala. Permitile funcionar **sin restricciones de batería** (lo pide la propia app) y las notificaciones (queda un aviso fijo mientras atiende).
3. Agregá cada PC escaneando el código del **Monitor del sistema** (*Ajustes › Privacidad › Celular*) o cargándola a mano (nombre, MAC y, opcional, IP y puerto para ver si está prendida).
4. Abrí **Umbral** en tu celular, en el Wi-Fi de casa y con Tailscale: encuentra la Central y se une solo (el primero administra). Los demás entran con una invitación desde Umbral.

Dejalo enchufado. Si tu celular tiene límite de carga (80 %), activalo: cuida la batería.

En la consola de Tailscale, **desactivá el vencimiento de la clave de la Central** (*Machines › la Central › Disable key expiry*). Si vence, todos los que entran por Tailscale, invitados incluidos, se quedan sin acceso.

> **Si venís de la 1.6:** la Central se actualiza sola y migra a cada miembro a una persona con sus mismos permisos y su misma clave. **Actualizala antes que Umbral** (Umbral 2.3 necesita la Central 1.7). El código QR de la Central ya no vincula celulares: se entra con una invitación desde Umbral o con el usuario.

## API (v1)

Todo con `Authorization: Bearer <clave del dispositivo>` (la que la Central le dio a ese celular al unirse o entrar), según los permisos de su persona. Sólo atiende la red de casa y Tailscale (`100.64.0.0/10`); con 10 claves erróneas en un minuto, responde 429 hasta que pase el minuto. Puerto `47812`.

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/central` | Nombre, versión y cantidad de equipos |
| GET | `/api/v1/equipos` | Lista con `encendida` (`true`/`false`, o `null` si no hay cómo saberlo) |
| GET | `/api/v1/equipos/{id}` | Lo mismo para uno, más `estado` (respuesta del Monitor) o `problema` (`clave_monitor`, `sin_respuesta`) |
| POST | `/api/v1/equipos/{id}/encender` | Manda el magic packet por el Wi-Fi de casa (202) |

La clave del Monitor de cada PC queda en la Central y nunca viaja al celular.

**Claves fijas del QR (desde la 1.7).** La clave de celulares del QR (`wolcentral://vincular…&k=`) **ya no se acepta**: en la API da 401 `clave` y en la pasarela `ERROR clave`, igual que una clave desconocida. No era de ninguna persona, así que se salteaba los permisos y no se cortaba al sacar a nadie. Un celular vinculado así tiene que volver a entrar con una invitación (o con su usuario, si ya lo creó). La clave de administración del QR (*Administrar desde otro equipo*) sirve sólo para el panel: administrar y restablecer la contraseña de un administrador. No tiene permisos de persona (no enciende equipos ni ve o mueve cámaras, y la pasarela no la acepta). Ver `Credenciales.kt`.

### Panel de administración

Desde cualquier navegador de la casa (`http://<ip de casa>:47812`) o con Tailscale (`http://<ip 100.x>:47812`) entran **las personas que administran la casa, con su usuario y contraseña de Umbral**. Antes de que haya administradores con usuario (una Central recién instalada), se usa una cuenta propia del panel que se crea con el QR de **Administrar desde otro equipo** en la Central (prueba de que se tiene el celular en la mano): trae `http://<ip>:47812/#clave=…`; la clave va en el fragmento (`#`), que el navegador no manda al servidor, y el panel la borra de la barra.

- **Desde la 1.7** la cuenta única de antes pasa sola, la primera vez que se entra con ella, a la persona administradora más antigua que todavía no tiene usuario (con el mismo usuario y contraseña), y deja de existir.
- La contraseña se guarda como PBKDF2-HMAC-SHA256 con sal; la sesión es un token al azar del que se guarda sólo el SHA-256 (12 h, o 30 días con *Recordar en este equipo*).
- Los inicios de sesión fallidos cuentan para el bloqueo de 10 por minuto por dirección y para el bloqueo del usuario (5 fallos: 15 minutos, cada vez el doble).
- Cambiarla desde el panel cambia la de Umbral, pide la actual y cierra las sesiones del panel de esa persona. Sacar a una persona o quitarle la administración cierra su panel enseguida.
- **Si el último administrador olvida la contraseña:** con el QR de la Central se restablece sin la actual (`POST /api/v1/admin/usuario` con la clave de administración).
- **Personas (1.7.2):** nombre, rol, permisos y dispositivos (modelo, vinculado, último uso) de cada persona; nombrar o quitar administradores y sacar personas. Cada acción se confirma con la ficha de la persona (nombre, modelo y último uso), y no se puede dejar la casa sin administradores. Revocar el último dispositivo de alguien lo avisa y ofrece sacarla; si administra, lo advierte.
- **Aviso de administradores sin uso (1.7.2):** el panel y `/api/v1/admin/central` (`administradoresSinUso`) muestran a quienes administran sin dispositivos o sin usar ninguno hace más de 7 días.

**Si el rol quedó en un registro viejo** (casas que vienen de la 1.6 donde un celular se volvió a vincular: el mismo modelo aparece dos veces y el que se usa no administra): en el panel, sección *Personas*, nombrá al registro con el último uso reciente y después sacá al viejo. Si nadie puede entrar al panel, en la pantalla de la Central tocá **Elegir quién administra** (vale como la clave del QR: hace falta tener el celular de la Central en la mano).

| ![](screenshots/8_panel_personas.png) | ![](screenshots/5_elegir_quien_administra.png) |
|---|---|

Con una sesión del panel o la clave del QR (los celulares vinculados reciben 403 en estas rutas):

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/admin/central` | Modelo, versión, direcciones, batería del celular y últimos 30 accesos |
| GET | `/api/v1/admin/equipos` | Equipos con su configuración (sin la clave del Monitor) |
| POST | `/api/v1/admin/equipos` | Alta: `{nombre, mac, ip?, puerto?}` o `{enlace: "wolmon://…"}` |
| PUT | `/api/v1/admin/equipos/{id}` | Cambios (el vínculo con el Monitor se conserva) |
| DELETE | `/api/v1/admin/equipos/{id}` | Baja |
| GET | `/api/v1/admin/vinculo` · `/vinculo.png` | Enlace `wolcentral://` de antes y su QR (desde la 1.7 su clave no se acepta; sin uso) |
| POST | `/api/v1/admin/vinculo/clave` | Clave nueva para ese enlace |
| GET · POST | `/api/v1/admin/usuario` | Usuario del panel; crearlo o cambiarlo (desde una sesión pide `actual`) |
| DELETE | `/api/v1/admin/sesion` | Cerrar la sesión |
| GET · POST | `/api/v1/sesion` (sin credencial) | Si hay usuario; entrar con `{usuario, contrasena, recordar}` |

### Grupo de la casa y avisos

Cada dispositivo de una persona tiene dos claves: la **completa** y la **de avisos**, que sólo sirve para `GET /api/v1/novedades` (la usa Umbral en segundo plano). Umbral informa dónde está con `X-Central-Lugar: casa|afuera`. Cada persona ve y usa sólo lo que le permiten sus permisos; sin permiso, 403 `sin_permiso`. Diseño completo en el repo de Umbral: `docs/invitaciones.md` y `docs/autenticacion.md`.

**Sin clave** (sólo con `X-Central-App` y sin `Origin`; cuentan para el bloqueo por intentos):

| Método | Ruta | Qué hace |
|---|---|---|
| POST | `/api/v1/vincular` | Sólo con la casa vacía y por Tailscale: el primer celular, que administra. Si no, 403 `necesita_invitacion` |
| POST | `/api/v1/unirse` | `{codigo, usuario, contrasena, dispositivo}`: entra con una invitación (401 inválida, 410 usada o vencida) |
| POST | `/api/v1/entrar` | `{usuario, contrasena, dispositivo}`: suma un dispositivo (5 fallos bloquean 15 min, cada bloqueo el doble, hasta 24 h; bloqueado contesta 401 `credenciales`, igual y en el mismo tiempo que un usuario inexistente o una contraseña mala) |
| POST | `/api/v1/recuperar` | `{codigo, contrasena}`: contraseña nueva con un código de recuperación |

Las tres primeras devuelven `{clave, claveAvisos, persona, central}`.

**Con la clave de un dispositivo:**

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/grupo` | `{yo, administro, tieneUsuario, permisos, miembros:[{id, nombre, modelo, admin, lugar, ultimo}]}` (sin permiso de presencia, sin `lugar`; los administradores ven además usuario, permisos y dispositivos) |
| PUT · DELETE | `/api/v1/grupo/yo` | `{nombre}` / irse de la casa |
| POST | `/api/v1/grupo/yo/usuario` | `{usuario, contrasena}`: crea su usuario (quienes vienen de antes de la 1.7) |
| PUT | `/api/v1/grupo/yo/contrasena` | `{actual, nueva}` |
| GET · DELETE | `/api/v1/grupo/yo/dispositivos[/{id}]` | Sus dispositivos / sacar uno |
| POST | `/api/v1/grupo/yo/avisos` | Clave de avisos para este dispositivo (los de antes de la 1.7) |
| GET · POST | `/api/v1/grupo/invitaciones` | Pendientes / nueva `{nombre, admin, permisos, venceHoras}` → `{codigo, enlace}` (administradores; hasta 10 pendientes) |
| DELETE | `/api/v1/grupo/invitaciones/{id}` | Revoca una invitación (administradores) |
| PUT · DELETE | `/api/v1/grupo/{id}` | `{nombre?, admin?, permisos?}` o sacarla de la casa (administradores; nunca deja la casa sin administrador: 409) |
| POST | `/api/v1/grupo/{id}/recuperacion` | Código de recuperación de contraseña, vence en 48 h (administradores) |
| DELETE | `/api/v1/grupo/{id}/dispositivos/{id}` | Saca un dispositivo de esa persona (administradores) |
| GET | `/api/v1/novedades[/{id}]` | Novedades posteriores a `id` que la persona puede ver, y `yo` |

**Grupo ilegible.** Si lo guardado de las personas no se puede leer (por ejemplo, una escritura cortada), la Central no lo toma como una casa vacía: no reconoce a nadie, `/vincular` contesta 503 `grupo_ilegible` (igual que entrar al panel o crear su cuenta), no escribe encima del original, guarda una copia aparte (`grupoIlegible`) y el panel lo muestra en «Este celular». Si el texto vuelve a poder leerse, sigue todo como antes.

`permisos`: `{equipos: "todos" | [ids], monitor, camaras: "todas" | [ids], presencia}`. Las personas administradoras tienen todos y pueden todo lo de `/api/v1/admin` con su clave completa.

### Router (sólo lectura)

| Método | Ruta | Qué hace |
|---|---|---|
| GET · PUT · DELETE | `/api/v1/admin/router` | Configuración (sin la contraseña) · `{url, usuario, contrasena?}`: prueba entrar y guarda · olvidar |
| GET | `/api/v1/admin/red` | Equipos que conoce el router: `{equipos:[{mac, ip, nombre, activo, interfaz, tipo}]}` |

Protocolo XMO de Sagemcom (`/cgi/json-req`, SHA-512). El cliente sólo implementa `logIn`, `getValue` y `logOut`, cierra la sesión después de cada lectura y fija la huella del certificado HTTPS la primera vez.

### Cámaras (pasarela de video)

La Central deja ver desde afuera las cámaras de la casa que se le dieron de alta (la app **Cámaras** lo hace con la clave propia que recibe al vincularse). Sólo IPv4 de la red de casa; nunca reenvía a otro lado.

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/camaras` | Cámaras (id y nombre) y puerto de la pasarela |
| POST | `/api/v1/camaras/{id}/onvif/{servicio}` | Reenvía el sobre SOAP (PTZ) a la cámara; servicios `device_service`, `media_service`, `ptz_service` |
| GET · POST | `/api/v1/admin/camaras` | Lista completa · alta o cambio por id `{id, nombre, host, puertoRtsp?, puertoOnvif?}` |
| DELETE | `/api/v1/admin/camaras/{id}` | Baja |
| GET | `/api/v1/admin/camaras/encontradas` | Cámaras halladas en la red sin dar de alta (`tipo` deducido: `thingino`, `dahua` o null) |
| POST | `/api/v1/admin/camaras/buscar` · `/encontradas/{id}/ignorar` | Buscar ahora · no mostrarla más |

Cada cámara tiene `tipo` (`thingino` o `dahua`), que define la ruta RTSP. Al darla de alta, la Central comprueba usuario y contraseña con la cámara (ONVIF o un DESCRIBE de RTSP) y no guarda credenciales que la cámara rechaza.

**Pasarela** (puerto de la API + 1, `47813`): el celular abre TCP y manda `CAMARA/1 <id> <clave>\r\n`; con red de casa o Tailscale, clave válida y cámara dada de alta, la Central conecta a su RTSP, responde `OK` y copia bytes en los dos sentidos sin mirarlos (la contraseña de la cámara viaja dentro del RTSP, la Central no la conoce). Mismo bloqueo por intentos que la API, hasta 6 streams a la vez, y cada conexión queda en los accesos.

Las páginas del panel (`/`, `/panel.css`, `/panel.js`) se entregan sin clave porque no traen datos, con una política de contenido estricta (sin código en línea).

## Compilar

```bash
./gradlew testDebugUnitTest assembleRelease
```

Requiere JDK 17+ y Android SDK 35. Se firma con la misma clave fija que Umbral (propiedad `wolFirma`, ver el README de Umbral). Las versiones se pasan con `-PcentralVersionCode` y `-PcentralVersionName`.

## Estructura

| Archivo | Qué hace |
|---|---|
| `Servidor.kt` | Servidor HTTP mínimo: filtro de red, clave y bloqueo por intentos |
| `Api.kt` | Rutas de la API v1 |
| `CentralService.kt` / `Arranque.kt` | Servicio en primer plano que mantiene todo andando; vuelve a arrancar al reiniciar el celular |
| `Red.kt` / `Monitor.kt` | Magic packet por el Wi-Fi real (no la VPN), chequeo por TCP y consulta al Monitor |
| `Equipos.kt` / `Vinculo.kt` | Equipos guardados, código del Monitor y QR de vínculo |
| `MainActivity.kt` | Pantalla de la Central |
| `Grupo.kt` | Grupo de la casa: personas, dispositivos, permisos, invitaciones, recuperación y presencia |
| `Contrasenas.kt` | Contraseñas (PBKDF2), claves y códigos al azar |
| `Novedades.kt` | Novedades para los avisos y el vigilante que las genera |
| `Descubrir.kt` · `Camaras.kt` · `Pasarela.kt` | Búsqueda de cámaras, alta con verificación y pasarela de video |
| `Router.kt` | Router Sagemcom en sólo lectura (XMO) |
| `Actualizador.kt` | Actualización desatendida desde GitHub Releases, con verificación de firma |
| `assets/panel/` | Panel web de administración (HTML, CSS y JS sin librerías) |

## Licencia

[Apache 2.0](LICENSE).
