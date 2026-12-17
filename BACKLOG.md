# Backlog

Regla de diseño: la Central sólo centraliza y reenvía; cada tarea queda en su sistema (encender y ver el estado es de Umbral, las métricas del Monitor del sistema, el video de cada cámara).

## Hecho
- ✅ 1.0–1.3: servidor con clave y bloqueo por intentos, encender y consultar al Monitor por Tailscale, panel web con usuario y contraseña, servicio permanente con vigía y arranque sin PIN, actualización desatendida desde GitHub Releases, vínculo automático sin QR (NSD + `/api/v1/vincular`), cámaras con credenciales y pasarela de video.
- ✅ 1.4: grupo de la casa (miembros, administradores, presencia).
- ✅ 1.5: novedades para los avisos (vigilancia cada minuto) y búsqueda de cámaras en la red.
- ✅ 1.6: cámaras Dahua/Imou y router Sagemcom en sólo lectura (XMO `logIn`/`getValue`/`logOut`, aviso de equipo nuevo).
- ✅ 1.6.2: las actualizaciones siguen andando aunque se agote el límite de la API de GitHub (página web del release como alternativa).
- ✅ 1.7.0: personas con usuario y contraseña y varios dispositivos; invitaciones de un solo uso con rol y permisos; permisos por persona (equipos, Monitor, cámaras, presencia) en la API, la pasarela y las novedades; clave de avisos; recuperación de contraseña; sin invitación sólo entra el primero. Panel web con el usuario de cada administrador (la cuenta única pasa al administrador más antiguo).

## Para probar
- ⬜ **Actualización diaria sola:** que el trabajo diario (celular quieto, pantalla apagada) la encuentre e instale sin pedirla desde el panel, y que el panel muestre «Actualizada sola».
- ⬜ **Cámaras Dahua/Imou reales:** video directo y por la pasarela. Media3 arma el control de cada pista sobre el `Content-Base`, que en Dahua trae la query de la URL.
- ⬜ **Avisos de punta a punta:** desenchufar la Central y ver el aviso en Umbral.

## Puesta en marcha recomendada (documentar en el README)
- Desactivar el reinicio automático del celular: después de reiniciar, Tailscale no vuelve hasta que alguien lo desbloquee.
- Agregar la Central y Tailscale a las apps que nunca se suspenden, y limitar la carga (80–85 %) si el celular lo permite.
- Si la placa de la PC se cuelga al encender por Wake on LAN, un enchufe inteligente con «AC BACK: Always On» en el BIOS sirve de plan B.

## Seguridad
- ✅ **Clave del QR de los celulares:** desde la 1.7 no se acepta (API 401, pasarela `ERROR clave`); la de administración del QR ya no tiene permisos de persona (ver `Credenciales.kt`).
- ⬜ **Clave de administración del QR:** con usuario y contraseña creados sólo sirve para crearlos o recuperarlos. Permitir desactivarla mientras haya usuario.

## QA 2.3/1.7
Menores del informe de QA de Umbral 2.3 y la Central 1.7 (`docs/qa/informe-2.3-central-1.7.md` en el repo de Umbral). B3, M1, M2 y M4 ya están corregidos.
- ⬜ **m1. Cuenta única vieja sin heredera** (`Api.kt` `/sesion`, `panel.js` `pintarCuenta`): si el administrador creó antes su usuario en Umbral, la cuenta única del panel nunca pasa a nadie. `Panel.Casa` da «Usuario o contraseña incorrectos.» sin explicar por qué, y con el QR el panel dice «Es el mismo usuario y contraseña que usás en Umbral», que es falso. Avisar que esa cuenta quedó vieja (o borrarla cuando ya hay administradores con usuario) y no mostrar ese texto.
- ⬜ **m3. `/vincular` sin usuario** (`Grupo.vincular`): el primer celular de una casa vacía puede quedar administrando sin usuario ni contraseña (lo crea después desde Casa). El diseño pide que `/vincular` también los pida; exigirlos cuando la app es 2.3 o posterior.
- ✅ **m4 (1.7.1). Novedades de invitaciones y dispositivos** (`Grupo.unirse`, `Grupo.entrar`): falta `invitacion_usada` (sólo para administradores; hoy se anota `miembro_nuevo` para todos), y `dispositivo_nuevo` no les llega a los otros administradores si la persona que entra es administradora.
- ✅ **m5 (rama `claude/invitacion-magicdns`, para la 1.7.1). Nombre MagicDNS en el enlace de invitación** (`Api.enlaceInvitacion`): el enlace trae sólo IP (`h=<ip-ts>,…`). Sumar el nombre `*.ts.net` de la Central como respaldo por si cambia la IP de Tailscale en el tailnet del invitado. Según la documentación de Tailscale, en el tailnet del invitado la IP de la Central compartida es «normalmente» la misma, pero puede cambiar si está ocupada, y a las máquinas compartidas se llega por `<equipo>.<tailnet>.ts.net`. La prueba 7 (invitado real) no se hizo: la aceptó el usuario como excepción. La Central no sabe su nombre MagicDNS: habría que pedirlo en el panel o leerlo de Tailscale.
- ✅ **m8 (1.7.1). Invitaciones vencidas** (`Grupo.codigoValido`, `Grupo.limpiar`): sólo se borran al crear otra invitación o un código de recuperación, así que una vencida contesta 410 `codigo_vencido` o 401 `codigo_invalido` según si ya se limpió. El diseño dice que se borra sola y la nombra `invitacion_vencida`. Unificar el código (la app ya maneja los dos).
- ✅ **m6.** «probá después de las 12:43 p. m..»: el texto desapareció con M1 (el panel ya no dice hasta cuándo está bloqueado un usuario).
- ⬜ **Resolver un grupo ilegible (M4):** hoy la Central queda cerrada hasta que el texto vuelva a poder leerse y guarda una copia en `grupoIlegible`. Falta cómo salir desde la Central: intentar reparar la copia, o empezar de cero a propósito (con confirmación en la pantalla de la Central).

## Batería de la Central
Origen: comentario de René Rivera en LinkedIn (16/12/2026). Un celular enchufado 24/7 puede hinchar la batería antes de tiempo; algunos (Xiaomi nuevos) se apagan solos al detectarlo, y en el peor caso la batería puede incendiarse.

Hoy la Central avisa si se desenchufa, si le queda poca batería o si pasa de 45 °C (`Novedades.bateria`), y lee la salud de la batería (`EXTRA_HEALTH`), pero sólo la muestra en el panel (`/api/v1/admin/central`).
- ⬜ **Aviso por salud de la batería:** anotar una novedad grave cuando `EXTRA_HEALTH` pasa a `OVERHEAT`, `DEAD`, `OVER_VOLTAGE` o `UNSPECIFIED_FAILURE`, con el mismo silencio que la de temperatura.
- ⬜ **Calor sostenido:** además del aviso inmediato a 45 °C, avisar si la batería pasa varias horas por encima de ~38 °C. El calor constante degrada la batería aunque nunca llegue al umbral.
- ⬜ **Límite de carga:** si el celular no expone el límite de carga (80–85 %), recomendarlo en la primera puesta en marcha y mostrar en el panel si la batería pasa mucho tiempo al 100 %.
- ⬜ **Plan B sin límite de carga:** documentar el uso de un enchufe inteligente que corte la carga al llegar a ~80 % y la vuelva a dar cerca del 40 % (conecta con la idea de enchufes Tuya).
- ✅ **README:** sección «Seguridad de la batería» con ubicación, límite de carga y revisión periódica.

## Ideas
### ⬜ Luces y enchufes Tuya (control local)
- **Qué:** prender y apagar desde Umbral luces y enchufes Tuya / Smart Life.
- **Cómo:** los dispositivos Tuya aceptan órdenes por la red de casa con una clave por dispositivo (`localKey`, protocolo 3.4/3.5). Se obtienen una vez con la cuenta de Tuya; la Central las guarda y reenvía «prender/apagar». Desde afuera, por Tailscale como el resto.
- **Ventaja:** anda aunque la nube de Tuya o internet estén caídos. Con un enchufe Tuya en la PC, sirve de plan B si falla el Wake on LAN.
- **Límite:** las claves cambian si se vuelve a emparejar un dispositivo.

### ⬜ Estado de los equipos de la casa (TV, decos)
- **Qué:** saber si la tele, el deco y otros equipos están prendidos, apagados o en espera, verlo en Umbral y recibir avisos (por ejemplo, «La tele del living quedó prendida»).
- **Cómo:** sólo lectura, sin cambiar nada en los equipos:
  - si están en la red, con la lista del router que ya lee la Central y un ping o ARP;
  - si responden en los puertos y servicios propios de cada marca (Cast/DIAL en Android TV y Chromecast, `_googlecast._tcp` por mDNS, puertos de control de Samsung y LG, SSDP/UPnP);
  - los decos, en general, sólo por presencia en la red.
- **Permisos:** un permiso nuevo «equipos de la casa», como los de PC y cámaras.
- **Límite:** muchos equipos en espera siguen conectados al Wi-Fi: «en la red» no siempre quiere decir «prendido». Hay que probar marca por marca qué se puede saber.

### ⬜ Datos de los dispositivos conectados a la red
- **Qué:** una ficha por dispositivo conectado, más allá de la lista actual de *Red de casa*:
  - nombre, IP y MAC, y fabricante según la MAC;
  - si está por cable o Wi-Fi, en qué banda y con qué señal;
  - desde cuándo está conectado y cuándo se vio por última vez;
  - los servicios que anuncia (mDNS, SSDP).
- **Organizar:** ponerle nombre y dueño a cada dispositivo («Tele del living», «Celular de Mamá») y marcar los conocidos, así el aviso de equipo nuevo sólo salta con los desconocidos.
- **Cómo:** lo que da el router (que la Central ya lee en sólo lectura) más lo que la Central descubre por su cuenta en la red. Sólo administradores, como hoy *Red de casa*.

### Menor
- ⬜ **Últimos accesos persistentes:** hoy son los últimos 30 en memoria y se pierden al reiniciar el servicio.
- ⬜ **Panel web:** mostrar quién administra la casa y la red del router.
