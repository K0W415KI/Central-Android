# Backlog

Regla de diseño: la Central sólo centraliza y reenvía; cada tarea queda en su sistema (encender y ver el estado es de Umbral, las métricas del Monitor del sistema, el video de cada cámara).

## Hecho
- ✅ 1.0–1.3: servidor con clave y bloqueo por intentos, encender y consultar al Monitor por Tailscale, panel web con usuario y contraseña, servicio permanente con vigía y arranque sin PIN, actualización desatendida desde GitHub Releases, vínculo automático sin QR (NSD + `/api/v1/vincular`), cámaras con credenciales y pasarela de video.
- ✅ 1.4: grupo de la casa (miembros, administradores, presencia).
- ✅ 1.5: novedades para los avisos (vigilancia cada minuto) y búsqueda de cámaras en la red.
- ✅ 1.6: cámaras Dahua/Imou y router Sagemcom en sólo lectura (XMO `logIn`/`getValue`/`logOut`, aviso de equipo nuevo).
- ✅ 1.6.2: las actualizaciones siguen andando aunque se agote el límite de la API de GitHub (página web del release como alternativa).
- ✅ 1.7.0: personas con usuario y contraseña y varios dispositivos; invitaciones de un solo uso con rol y permisos; permisos por persona (equipos, Monitor, cámaras, presencia) en la API, la pasarela y las novedades; clave de avisos; recuperación de contraseña; sin invitación sólo entra el primero.

## Para probar
- ⬜ **Actualización diaria sola:** que el trabajo diario (celular quieto, pantalla apagada) la encuentre e instale sin pedirla desde el panel, y que el panel muestre «Actualizada sola».
- ⬜ **Cámaras Dahua/Imou reales:** video directo y por la pasarela. Media3 arma el control de cada pista sobre el `Content-Base`, que en Dahua trae la query de la URL.
- ⬜ **Avisos de punta a punta:** desenchufar la Central y ver el aviso en Umbral.

## Puesta en marcha recomendada (documentar en el README)
- Desactivar el reinicio automático del celular: después de reiniciar, Tailscale no vuelve hasta que alguien lo desbloquee.
- Agregar la Central y Tailscale a las apps que nunca se suspenden, y limitar la carga (80–85 %) si el celular lo permite.
- Si la placa de la PC se cuelga al encender por Wake on LAN, un enchufe inteligente con «AC BACK: Always On» en el BIOS sirve de plan B.

## Seguridad
- ⬜ **Panel web con el usuario de cada administrador** (en lugar de la cuenta única), como dice `docs/autenticacion.md` en el repo de Umbral.
- ⬜ **Clave del QR de los celulares:** entra sin persona y ve todo, sin permisos. Desactivarla cuando todos usen Umbral 2.3.
- ⬜ **Clave de administración del QR:** con usuario y contraseña creados sólo sirve para crearlos o recuperarlos. Permitir desactivarla mientras haya usuario.
- ⬜ **Clave de celulares del QR:** cuando todos los celulares usen clave propia, ofrecer desactivarla desde la administración.

## Ideas
### ⬜ Luces y enchufes Tuya (control local)
- **Qué:** prender y apagar desde Umbral luces y enchufes Tuya / Smart Life.
- **Cómo:** los dispositivos Tuya aceptan órdenes por la red de casa con una clave por dispositivo (`localKey`, protocolo 3.4/3.5). Se obtienen una vez con la cuenta de Tuya; la Central las guarda y reenvía «prender/apagar». Desde afuera, por Tailscale como el resto.
- **Ventaja:** anda aunque la nube de Tuya o internet estén caídos. Con un enchufe Tuya en la PC, sirve de plan B si falla el Wake on LAN.
- **Límite:** las claves cambian si se vuelve a emparejar un dispositivo.

### Menor
- ⬜ **Últimos accesos persistentes:** hoy son los últimos 30 en memoria y se pierden al reiniciar el servicio.
- ⬜ **Panel web:** mostrar quién administra la casa y la red del router.
