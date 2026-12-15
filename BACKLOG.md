# Backlog

Hecho hasta la 1.3.0 (2026-12-14): servidor con clave y bloqueo por intentos, encender y consultar al Monitor por Tailscale, panel web con usuario y contraseña, servicio permanente con vigía y arranque sin PIN, actualización desatendida desde GitHub Releases, vínculo automático sin QR (NSD + `/api/v1/vincular`), cámaras con credenciales y pasarela de video (esto último, de la sesión de Cámaras).

## Para probar
- ⬜ **Encender una PC apagada desde afuera** (celular con datos móviles + Tailscale). Es lo único del camino principal que no se probó con la PC apagada.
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
- ⬜ **Tailnet:** revisar en login.tailscale.com/admin qué equipos hay. Hoy cualquier equipo del tailnet puede vincularse solo (se puede revocar desde el panel).
- ⬜ **MagicDNS:** confirmar si está activo y con qué nombre figura el A05. Hoy las apps llegan por el anuncio NSD y por la IP de Tailscale.

## Ideas (no pedidas todavía)
- ⬜ Últimos accesos persistentes: hoy son los últimos 30 en memoria y se pierden al reiniciar el servicio.
- ⬜ Etapa 2 del plan original: **router** (quién está en casa, con el script del proyecto de seguridad) y **luces Tuya** (control local), siempre como reenvío desde la Central.
- ⬜ Avisos al celular (PC encendida, incidentes del Monitor) sin depender de una nube.
