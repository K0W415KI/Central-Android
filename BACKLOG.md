# Backlog

Hecho hasta la 1.3.0 (2026-12-14): servidor con clave y bloqueo por intentos, encender y consultar al Monitor por Tailscale, panel web con usuario y contraseña, servicio permanente con vigía y arranque sin PIN, actualización desatendida desde GitHub Releases, vínculo automático sin QR (NSD + `/api/v1/vincular`), cámaras con credenciales y pasarela de video (esto último, de la sesión de Cámaras).

## Para probar
- ✅ **Encender una PC apagada desde afuera** (2026-12-15). En la PC hizo falta: «Activar en Magic Packet», autorizar la placa a despertar y desactivar el Inicio rápido. Después de encender, Autologon + bloqueo automático dejan corriendo el Monitor y Claude; Tailscale en la PC (modo sin supervisión) da acceso por Escritorio remoto.
- ⬜ **El primer encendido por WOL quedó colgado en la pantalla del BIOS** (placa Gigabyte Z87X-OC Force, BIOS F3 de 2013). Si se repite: anotar el código del visor de diagnóstico de la placa. Soluciones: actualizar el BIOS (riesgoso, lo hace el usuario) o un enchufe inteligente para cortar y devolver la corriente (con «AC BACK: Always On»).
- ⬜ **Actualización diaria sola:** con la próxima versión, dejar que la encuentre el trabajo diario (celular quieto, pantalla apagada) sin pedirla desde el panel, y confirmar en el panel «Actualizada sola».
- ⬜ **Falla suelta del 2026-12-14 20:37:** en una prueba de 30 consultas con la pantalla apagada, una tardó más de 20 s (las demás, menos de 2 s). No coincidió con una reinstalación y no hubo registros para ver la causa. Si se repite: revisar el registro del A05 (Wi-Fi en ahorro, doze).

## Configuración del Galaxy A05 (hacerla una vez, a mano)
- ⬜ Desactivar el **reinicio automático** (Mantenimiento del dispositivo › Optimización automática): después de reiniciar, Tailscale no vuelve hasta que alguien ponga el PIN.
- ⬜ Agregar Central y Tailscale a **Apps que nunca se suspenden** (Batería › Límites de uso en segundo plano).
- ⬜ **Proteger batería** (cargar hasta 85 %).
- ⬜ **Cambiar el PIN**: quedó escrito en una conversación.

## Seguridad
- ⬜ **Clave de administración del QR:** ahora que hay usuario y contraseña, sólo hace falta para crear el usuario o recuperarlo. Rotarla desde la Central (*Administrar desde otro equipo › Cambiar clave*) y pensar en apagarla mientras haya usuario.
- ⬜ **Clave de celulares del QR:** cuando todos los celulares usen clave propia (vínculo automático), cambiarla o desactivarla.
- ✅ **Tailnet** (2026-12-15): sólo equipos del usuario: la PC (`pc-escritorio`), el A05 (`a05-central`) y el Edge (`moto-edge`). Cualquier equipo nuevo del tailnet puede vincularse solo; se revoca desde el panel.
- ⬜ **MagicDNS:** confirmar si está activo y con qué nombre figura el A05. Hoy las apps llegan por el anuncio NSD y por la IP de Tailscale.

## Hecho después de la 1.3.0 (2026-12-15)
- ✅ Grupo de la casa (miembros, administradores, presencia), app unificada **Umbral**.
- ✅ Búsqueda de cámaras en la red y cámaras Dahua/Imou (de la sesión de Cámaras).
- ⬜ Probar la cámara Dahua de 192.168.0.62 cuando esté reseteada (video directo y por la pasarela; Media3 con query en la URL).

## Ideas

Todas respetan la regla: la Central sólo centraliza y reenvía; cada tarea queda en su sistema. Orden sugerido: 1 → 2 → 3.

### 1. ✅ Avisos al celular, sin nube (1.5.0, 2026-12-15)
- Hecho: `Novedades.kt` + vigilancia cada minuto; Umbral las notifica cada 15 min por canales. Falta probar uno real (desenchufar la Central).
- **Qué:** notificaciones en el celular cuando pasa algo: la PC se encendió, el Monitor abrió un incidente crítico (temperatura, disco lleno), la Central está desenchufada o caliente, apareció un equipo nuevo en el Wi-Fi (si está la idea 2).
- **Cómo:** WOL le consulta a la Central cada cierto tiempo (WorkManager) un resumen de novedades y muestra la notificación. La Central junta lo del Monitor, lo propio y, si existe, lo del router.
- **Límite:** Android permite consultas en segundo plano como mucho cada 15 min, así que el aviso puede demorar. Para avisos instantáneos haría falta push (Firebase u otra nube), que rompe «todo en casa»; por eso la versión sin nube.
- Relacionado: «Avisos en el celular» del backlog de WOL-Android.

### 2. ✅ Router: quién está en casa (sólo lectura) (1.6.0, 2026-12-15)
- Hecho: `Router.kt` (XMO logIn/getValue/logOut), tarjeta «Red de casa» en Umbral, aviso de equipo nuevo. Probado con el router real.
- **Qué:** ver desde WOL qué equipos están conectados al Wi-Fi ahora: si están los celulares de la familia, si la PC está prendida aunque el Monitor esté cerrado, si apareció un equipo desconocido.
- **Cómo:** la Central consulta la lista de clientes del Sagemcom (API XMO, como `scripts/router_sagemcom.py hosts` del proyecto de seguridad) y se la pasa a WOL. El usuario y la contraseña del router quedan en la Central (almacenamiento protegido por dispositivo) y nunca van al celular.
- **Límite:** sólo lectura. Cambiar cosas del router desde afuera (bloquear equipos, abrir puertos) queda afuera salvo decisión explícita.

### 3. ⬜ Luces y enchufes Tuya (control local)
- **Qué:** prender y apagar desde WOL las luces del frente y los enchufes que hoy se manejan con Smart Life.
- **Cómo:** las teclas Tuya aceptan órdenes por la red de casa con una clave por dispositivo (`localKey`, protocolo 3.4/3.5). Se sacan una vez con la cuenta de Tuya; la Central las guarda y reenvía «prender/apagar». Desde afuera, por Tailscale como el resto.
- **Ventaja:** anda aunque la nube de Tuya o internet estén caídos (estando en casa), y todo queda en una sola app. Con un enchufe Tuya en la PC, sería un plan B para encenderla si falla el Wake on LAN (con «AC BACK: Always On» en el BIOS).
- **Límite:** Smart Life ya lo hace por la nube; la ganancia es depender menos de ella. Las claves cambian si se vuelve a emparejar un dispositivo.

### Menor
- ⬜ **Últimos accesos persistentes:** hoy son los últimos 30 en memoria y se pierden al reiniciar el servicio. Guardarlos ayudaría a investigar fallas como la del 2026-12-14 20:37.
