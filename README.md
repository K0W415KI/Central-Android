# Central — el celular viejo que queda en casa

App Android que convierte un celular viejo, enchufado y conectado al Wi-Fi de casa, en la **central** de [WOL-Android](https://github.com/K0W415KI/WOL-Android): desde cualquier lado, por **Tailscale**, le pedís que encienda la PC o que te diga cómo está.

Sirve aunque el proveedor de internet use CGNAT: no se abre ningún puerto en el router.

| Activa (oscuro) | Activa (claro) | Primera vez | Vincular un celular |
|---|---|---|---|
| ![](screenshots/1_activa_oscuro.png) | ![](screenshots/2_activa_claro.png) | ![](screenshots/3_primera_vez.png) | ![](screenshots/4_vincular.png) |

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
