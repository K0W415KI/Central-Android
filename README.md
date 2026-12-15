# Central — el celular viejo que queda en casa

App Android que convierte un celular viejo, enchufado y conectado al Wi-Fi de casa, en la **central** de [WOL-Android](https://github.com/K0W415KI/WOL-Android): desde cualquier lado, por **Tailscale**, le pedís que encienda la PC o que te diga cómo está.

Sirve aunque el proveedor de internet use CGNAT: no se abre ningún puerto en el router.

| Activa (oscuro) | Activa (claro) | Primera vez | Vincular un celular |
|---|---|---|---|
| ![](screenshots/1_activa_oscuro.png) | ![](screenshots/2_activa_claro.png) | ![](screenshots/3_primera_vez.png) | ![](screenshots/4_vincular.png) |

**Panel web de administración** (desde el navegador de cualquier equipo de la casa o de Tailscale):

![](screenshots/5_panel_web.jpg)

## Qué hace y qué no

La Central **centraliza**: recibe los pedidos de los celulares y los reenvía en la red de casa, y guarda el registro de equipos y claves. Las tareas de cada sistema quedan en él: encender y ver el estado de una PC se hace desde **Wake on LAN**; las métricas y alertas son del **Monitor del sistema**. Por eso ni la pantalla ni el panel tienen botón de encender ni muestran el estado de las PC.

```
Celular (afuera) ──Tailscale──► Central (celular viejo en casa) ──Wi-Fi──► PC
                                  · manda el magic packet en la red de casa
                                  · le consulta al Monitor del sistema
```

## Puesta en marcha

1. En el celular viejo: instalá **Tailscale** (misma cuenta que tu celular) e instalá el APK de la Central.
2. Abrí la Central y activala. Permitile funcionar **sin restricciones de batería** (lo pide la propia app) y las notificaciones (queda un aviso fijo mientras atiende).
3. Agregá cada PC escaneando el código del **Monitor del sistema** (*Ajustes › Privacidad › Celular*) o cargándola a mano (nombre, MAC y, opcional, IP y puerto para ver si está prendida).
4. Tocá **Vincular un celular** y escaneá el código desde Wake on LAN.

Dejalo enchufado. Si tu celular tiene límite de carga (80 %), activalo: cuida la batería.

## API (v1)

Todo con `Authorization: Bearer <clave del QR>`. Sólo atiende la red de casa y Tailscale (`100.64.0.0/10`); con 10 claves erróneas en un minuto, responde 429 hasta que pase el minuto. Puerto `47812`.

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/central` | Nombre, versión y cantidad de equipos |
| GET | `/api/v1/equipos` | Lista con `encendida` (`true`/`false`, o `null` si no hay cómo saberlo) |
| GET | `/api/v1/equipos/{id}` | Lo mismo para uno, más `estado` (respuesta del Monitor) o `problema` (`clave_monitor`, `sin_respuesta`) |
| POST | `/api/v1/equipos/{id}/encender` | Manda el magic packet por el Wi-Fi de casa (202) |

La clave del Monitor de cada PC queda en la Central y nunca viaja al celular.

### Panel de administración

Desde cualquier navegador de la casa (`http://<ip de casa>:47812`) o con Tailscale (`http://<ip 100.x>:47812`) se entra con **usuario y contraseña**. La primera vez se crean con el QR de **Administrar desde otro equipo** en la Central (prueba de que se tiene el celular en la mano): trae `http://<ip>:47812/#clave=…`; la clave va en el fragmento (`#`), que el navegador no manda al servidor, y el panel la borra de la barra.

- La contraseña se guarda como PBKDF2-HMAC-SHA256 con sal; la sesión es un token al azar del que se guarda sólo el SHA-256 (12 h, o 30 días con *Recordar en este equipo*).
- Los inicios de sesión fallidos cuentan para el bloqueo de 10 por minuto.
- Cambiarla desde el panel pide la actual y cierra todas las sesiones.

Con una sesión del panel o la clave del QR (los celulares vinculados reciben 403 en estas rutas):

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/admin/central` | Modelo, versión, direcciones, batería del celular y últimos 30 accesos |
| GET | `/api/v1/admin/equipos` | Equipos con su configuración (sin la clave del Monitor) |
| POST | `/api/v1/admin/equipos` | Alta: `{nombre, mac, ip?, puerto?}` o `{enlace: "wolmon://…"}` |
| PUT | `/api/v1/admin/equipos/{id}` | Cambios (el vínculo con el Monitor se conserva) |
| DELETE | `/api/v1/admin/equipos/{id}` | Baja |
| GET | `/api/v1/admin/vinculo` · `/vinculo.png` | Enlace para vincular celulares y su QR |
| POST | `/api/v1/admin/vinculo/clave` | Clave nueva para los celulares |
| GET · POST | `/api/v1/admin/usuario` | Usuario del panel; crearlo o cambiarlo (desde una sesión pide `actual`) |
| DELETE | `/api/v1/admin/sesion` | Cerrar la sesión |
| GET · POST | `/api/v1/sesion` (sin credencial) | Si hay usuario; entrar con `{usuario, contrasena, recordar}` |

### Cámaras (pasarela de video)

La Central deja ver desde afuera las cámaras de la casa que se le dieron de alta (la app **Cámaras** lo hace al vincularse con el QR de administración). Sólo IPv4 de la red de casa; nunca reenvía a otro lado.

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/v1/camaras` | Cámaras (id y nombre) y puerto de la pasarela |
| POST | `/api/v1/camaras/{id}/onvif/{servicio}` | Reenvía el sobre SOAP (PTZ) a la cámara; servicios `device_service`, `media_service`, `ptz_service` |
| GET · POST | `/api/v1/admin/camaras` | Lista completa · alta o cambio por id `{id, nombre, host, puertoRtsp?, puertoOnvif?}` |
| DELETE | `/api/v1/admin/camaras/{id}` | Baja |

**Pasarela** (puerto de la API + 1, `47813`): el celular abre TCP y manda `CAMARA/1 <id> <clave>\r\n`; con red de casa o Tailscale, clave válida y cámara dada de alta, la Central conecta a su RTSP, responde `OK` y copia bytes en los dos sentidos sin mirarlos (la contraseña de la cámara viaja dentro del RTSP, la Central no la conoce). Mismo bloqueo por intentos que la API, hasta 6 streams a la vez, y cada conexión queda en los accesos.

Las páginas del panel (`/`, `/panel.css`, `/panel.js`) se entregan sin clave porque no traen datos, con una política de contenido estricta (sin código en línea).

## Compilar

```bash
./gradlew testDebugUnitTest assembleRelease
```

Requiere JDK 17+ y Android SDK 35. Se firma con la misma clave fija que WOL-Android (propiedad `wolFirma`, ver el README de WOL-Android).

## Estructura

| Archivo | Qué hace |
|---|---|
| `Servidor.kt` | Servidor HTTP mínimo: filtro de red, clave y bloqueo por intentos |
| `Api.kt` | Rutas de la API v1 |
| `CentralService.kt` / `Arranque.kt` | Servicio en primer plano que mantiene todo andando; vuelve a arrancar al reiniciar el celular |
| `Red.kt` / `Monitor.kt` | Magic packet por el Wi-Fi real (no la VPN), chequeo por TCP y consulta al Monitor |
| `Equipos.kt` / `Vinculo.kt` | Equipos guardados, código del Monitor y QR de vínculo |
| `MainActivity.kt` | Pantalla de la Central |
| `assets/panel/` | Panel web de administración (HTML, CSS y JS sin librerías) |
