# Telcel Datos — Android Home Screen Widget

Widget nativo para Android (Kotlin) diseñado para monitorear el consumo de datos móviles de recargas prepago **Telcel Amigo Sin Límite** directamente desde tu pantalla de inicio.

<p align="center">
  <img src="docs/widget-preview.png" alt="Vista previa del widget Telcel Datos 4x2" width="420" />
</p>

## Características principales (v1.3.2)

- **Sin permisos invasivos y firma release propia:**
  - **Sin `READ_SMS`, `RECEIVE_SMS` ni `QUERY_ALL_PACKAGES`** (eliminados de raíz junto con `TelcelSmsReceiver`).
  - **Sincronización automática con Mi Telcel (`WebView` bajo demanda):** abre `mitelcel.com`, auto-expande `"Mostrar detalles"` vía JS y captura MB exactos localmente en sesión (`INTERNET` solo para este sincronizador).
  - **Importación de SMS sin permiso de SMS:** usa **Compartir → Telcel Datos** (`ACTION_SEND`) o el botón **Importar SMS** (diálogo pegar/importar) en Ajustes.
  - Visibilidad de apps acotada con `<queries>` (mantiene Top Apps y exclusión de redes sociales ilimitadas sin listar paquetes de forma irrestricta).
  - `android:allowBackup="false"` y APK de `release` firmado localmente con keystore propio (sin obfuscación innecesaria para transparencia).
- **Widget minimalista adaptativo (`4×2`, `4×1` y `2×2`):**
  - Muestra GB disponibles, cuota total y porcentaje restante (`de X GB · %`), consumo **de hoy**, ritmo diario (`MB/día`), días restantes y barra de progreso con semáforo dinámico (azul >35%, ámbar 15–35%, rojo ≤15% o ≤3 días).
  - Un único botón de **actualización (`↻`)** en cabecera y pie clicable (`Mi Telcel · HH:mm` / `Sync ↗`) para abrir el importador/sincronizador al instante.
- **Motor híbrido de alta precisión (100% local):**
  - **Base binaria oficial Telcel:** `1 GB = 1,024 MB = 1,048,576 KB`, evitando el desvío sistemático de usar base decimal (`1000`).
  - **Baseline exacto por UID (`queryDetails` + `querySummary`):** al sincronizar se guarda el acumulado de `NetworkStatsManager` por UID. Cuando hay exclusión de redes sociales activa, se ignora el contador global `TrafficStats` (ya que en Android 7+ `getUidRxBytes` devuelve `-1` para otras apps y terminaría descontando redes ilimitadas); además soporta apps clonadas / Dual Messenger (`uid % 100_000`). Cuando no hay exclusiones sociales activas, `TrafficStats` complementa el consumo instantáneo.
  - **Reconciliación de tráfico de sistema:** distribuye proporcionalmente el tráfico no atribuido a UIDs (`querySummaryForDevice` vs. `queryDetails`).
  - **Auto-calibración empírica (EMA):** aprende un factor acotado (`0.90–1.25×`) entre sincronizaciones consecutivas de Mi Telcel (visible y reiniciable en Ajustes).
  - **Exclusión inteligente de tráfico ilimitado:** redes sociales configurables por app (WhatsApp, Facebook, Messenger, Instagram / Lite, X / Lite, Snapchat) y ventanas de **Internet por tiempo ilimitado** detectadas en SMS importados.
- **App principal limpia:**
  - Pantalla principal enfocada en tarjeta resumen, 2 acciones (`Sync Mi Telcel`, `Calibrar`) y consumo por app.
  - Configuraciones ocasionales agrupadas en un `BottomSheet` de **Ajustes** (`sheet_settings.xml`): presets de recarga, Doble de Gigas (2×), redes ilimitadas excluidas, importar texto (SMS/Mi Telcel), `*133#`, añadir widget, ajuste automático y último SMS importado.
- **Procesamiento asíncrono y bajo consumo:**
  - Recorrido único (`single-pass`) de buckets con caché `uid -> Boolean`, snapshot compartido desde `WidgetSyncWorker` y ejecución en `Dispatchers.IO` (`goAsync()` en widget).
- **Alertas locales inteligentes:** notificación única por ciclo cuando tus datos bajan de `15%` o quedan `≤ 2 días` de vigencia.

## Privacidad y permisos

Todo el procesamiento ocurre **100% en tu dispositivo**. La app no envía telemetría ni lee tu bandeja de SMS.

| Permiso | Para qué se usa | Obligatorio |
|---|---|---|
| `PACKAGE_USAGE_STATS` | Leer tráfico móvil por app vía `NetworkStatsManager` | Sí |
| `INTERNET` | Abrir `mitelcel.com` en el sincronizador `WebView` bajo demanda | Opcional |
| `POST_NOTIFICATIONS` | Mostrar alertas locales de pocos datos (≤15%) o vencimiento (≤2 días) | Opcional |
| `RECEIVE_BOOT_COMPLETED` | Reprogramar la actualización periódica del widget tras reiniciar | Automático |

## Compilación local y firma release

Requisitos: **JDK 17** y **Android SDK 35**.

Para firmar `release` con tu propio keystore, crea `keystore.properties` en la raíz (ignorado por Git):

```properties
storeFile=telceldatos-release.jks
storePassword=TU_PASSWORD
keyAlias=telceldatos
keyPassword=TU_PASSWORD
```

Coloca el archivo `telceldatos-release.jks` dentro de `app/`.

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

El APK firmado queda en `app/build/outputs/apk/release/app-release.apk`.

Para instalar por USB en un dispositivo Android con depuración activa:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

*(Si previamente tenías instalada una compilación `debug` con otra firma, desinstálala una vez antes de instalar la versión `release` firmada).*

## Estructura del proyecto

- `app/src/main/java/com/rolo/telceldatos/model/TelcelModels.kt` — Constantes binarias, modelos de datos y catálogo de paquetes Telcel.
- `app/src/main/java/com/rolo/telceldatos/data/UsageMath.kt` — Motor matemático puro (reconciliación, delta híbrido `TrafficStats`, EMA de calibración).
- `app/src/main/java/com/rolo/telceldatos/data/DataUsageRepository.kt` — Consulta `single-pass` a `NetworkStatsManager` + `TrafficStats` y gestión de anclas.
- `app/src/main/java/com/rolo/telceldatos/data/TelcelPrefs.kt` — Persistencia local (`SharedPreferences`) del plan, baseline y preferencias.
- `app/src/main/java/com/rolo/telceldatos/data/TelcelSmsParser.kt` — Parser puro de texto de SMS de Telcel (recargas, *Internet por tiempo*, alertas y anti-spam) vía compartir/pegar.
- `app/src/main/java/com/rolo/telceldatos/data/MiTelcelDomParser.kt` — Extractor de métricas desde texto copiado/compartido de `mitelcel.com`.
- `app/src/main/java/com/rolo/telceldatos/notification/AlertNotifier.kt` — Notificaciones locales de saldo bajo y vencimiento próximo.
- `app/src/main/java/com/rolo/telceldatos/receiver/BootReceiver.kt` — Reprogramación de sincronización al reiniciar o actualizar la app.
- `app/src/main/java/com/rolo/telceldatos/worker/WidgetSyncWorker.kt` — Sincronización periódica con `WorkManager`.
- `app/src/main/java/com/rolo/telceldatos/widget/TelcelWidgetProvider.kt` — `AppWidgetProvider` adaptativo (`4×2`, `4×1`, `2×2`).
- `app/src/main/java/com/rolo/telceldatos/ui/` — `MainActivity` (con receptor `ACTION_SEND`, diálogo pegar SMS y `BottomSheet` de Ajustes) y `MiTelcelSyncActivity` (`WebView` con auto-expansión).
- `app/src/test/java/com/rolo/telceldatos/data/` — Pruebas unitarias (`TelcelSmsParserTest`, `UsageMathTest`).

## Créditos e inspiración

Este proyecto tomó ideas de arquitectura, precisión y diseño minimalista de los siguientes proyectos de código abierto:

- **[itsdrnoob/DataMonitor](https://github.com/itsdrnoob/DataMonitor)** y **[FOXLIGO/DataPulse](https://github.com/FOXLIGO/DataPulse)** — arquitectura de monitoreo de datos móviles con `NetworkStatsManager`, `WorkManager` y manejo de ciclos personalizados.
- **[Muh-Asad-Habib/data-usage-widget](https://github.com/Muh-Asad-Habib/data-usage-widget)** y **[LeanBitLab/Lwidget](https://github.com/LeanBitLab/Lwidget)** — enfoque minimalista y jerarquía visual limpia para widgets de pantalla de inicio.
- **[amaynez/telcel-widget-agy](https://github.com/amaynez/telcel-widget-agy)** — selección de métricas clave para Telcel (datos restantes, ritmo diario y días de vigencia).

## Aviso legal

Proyecto independiente de código abierto bajo licencia [MIT](LICENSE). No está afiliado, patrocinado ni respaldado por Telcel ni América Móvil.
