# Telcel Datos — Android Home Screen Widget

Widget nativo para Android (Kotlin) diseñado para monitorear el consumo de datos móviles de recargas prepago **Telcel Amigo Sin Límite** directamente desde tu pantalla de inicio.

<p align="center">
  <img src="docs/widget-preview.png" alt="Vista previa del widget Telcel Datos 4x2" width="420" />
</p>

## Características principales (v1.2.0)

- **Widget minimalista adaptativo (`4×2`, `4×1` y `2×2`):**
  - Muestra GB disponibles, cuota total y porcentaje restante (`de X GB · %`), consumo **de hoy**, ritmo diario (`MB/día`), días restantes y barra de progreso con semáforo dinámico (azul >35%, ámbar 15–35%, rojo ≤15% o ≤3 días).
  - Un único botón de **actualización (`↻`)** en cabecera y pie clicable (`Mi Telcel · HH:mm` / `Sync ↗`) para abrir el sincronizador al instante.
- **Motor híbrido de alta precisión (100% local):**
  - **Base binaria oficial Telcel:** `1 GB = 1,024 MB = 1,048,576 KB`, evitando el desvío sistemático de usar base decimal (`1000`).
  - **Baseline exacto + `TrafficStats` en tiempo real:** al sincronizar se guarda el acumulado de `NetworkStatsManager` junto con el contador móvil instantáneo (`TrafficStats`) y `elapsedRealtime` para detectar reinicios y reflejar consumo inmediato sin esperar 1–2 h a que cierren las cubetas de Android.
  - **Reconciliación de tráfico de sistema:** distribuye proporcionalmente el tráfico no atribuido a UIDs (`querySummaryForDevice` vs. `queryDetails`).
  - **Auto-calibración empírica (EMA):** aprende un factor acotado (`0.90–1.25×`) entre sincronizaciones consecutivas de Mi Telcel (visible y reiniciable en Ajustes).
  - **Exclusión inteligente de tráfico ilimitado:** redes sociales configurables por app (WhatsApp, Facebook, Messenger, Instagram, X, Snapchat) y ventanas de **Internet por tiempo ilimitado** detectadas por SMS.
  - **Sincronización en 1 toque con Mi Telcel (`WebView`):** auto-expande `"Mostrar detalles"` vía JS para capturar MB exactos desde `mitelcel.com` (sesión local en cookies).
- **App principal limpia:**
  - Pantalla principal enfocada en tarjeta resumen, 2 acciones (`Sync Mi Telcel`, `Calibrar`) y consumo por app.
  - Configuraciones ocasionales agrupadas en un `BottomSheet` de **Ajustes** (`sheet_settings.xml`): presets de recarga, Doble de Gigas (2×), redes ilimitadas excluidas, escaneo SMS, `*133#`, añadir widget, ajuste automático y último SMS procesado.
- **Procesamiento asíncrono y bajo consumo:**
  - Recorrido único (`single-pass`) de buckets con caché `uid -> Boolean`, snapshot compartido desde `WidgetSyncWorker` y ejecución en `Dispatchers.IO` (`goAsync()` en receivers y widget).
- **Alertas locales inteligentes:** notificación única por ciclo cuando tus datos bajan de `15%` o quedan `≤ 2 días` de vigencia.

## Privacidad y permisos

Todo el procesamiento ocurre **100% en tu dispositivo**. La app no envía telemetría, SMS ni historial de consumo a ningún servidor externo.

| Permiso | Para qué se usa | Obligatorio |
|---|---|---|
| `PACKAGE_USAGE_STATS` | Leer tráfico móvil por app vía `NetworkStatsManager` | Sí |
| `READ_SMS` / `RECEIVE_SMS` | Detectar automáticamente SMS oficiales de recarga/saldo de Telcel | Opcional |
| `INTERNET` | Abrir `mitelcel.com` en el sincronizador integrado bajo demanda | Opcional |
| `POST_NOTIFICATIONS` | Mostrar alertas locales de pocos datos (≤15%) o vencimiento (≤2 días) | Opcional |

## Compilación local

Requisitos: **JDK 17** y **Android SDK 35**.

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

El APK compilado queda en `app/build/outputs/apk/debug/app-debug.apk`.

Para instalar por USB en un dispositivo Android con depuración activa:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Para versión optimizada con R8 (shrinker de código y recursos):

```bash
./gradlew assembleRelease
```

## Estructura del proyecto

- `app/src/main/java/com/rolo/telceldatos/model/TelcelModels.kt` — Constantes binarias, modelos de datos y catálogo de paquetes Telcel.
- `app/src/main/java/com/rolo/telceldatos/data/UsageMath.kt` — Motor matemático puro (reconciliación, delta híbrido `TrafficStats`, EMA de calibración).
- `app/src/main/java/com/rolo/telceldatos/data/DataUsageRepository.kt` — Consulta `single-pass` a `NetworkStatsManager` + `TrafficStats` y gestión de anclas.
- `app/src/main/java/com/rolo/telceldatos/data/TelcelPrefs.kt` — Persistencia local (`SharedPreferences`) del plan, baseline y preferencias.
- `app/src/main/java/com/rolo/telceldatos/data/TelcelSmsParser.kt` — Parser de SMS reales de Telcel (recargas, *Internet por tiempo*, alertas y anti-spam).
- `app/src/main/java/com/rolo/telceldatos/data/MiTelcelDomParser.kt` — Extractor de métricas desde el DOM renderizado de `mitelcel.com`.
- `app/src/main/java/com/rolo/telceldatos/notification/AlertNotifier.kt` — Notificaciones locales de saldo bajo y vencimiento próximo.
- `app/src/main/java/com/rolo/telceldatos/receiver/` — Receivers asíncronos (`BootReceiver`, `TelcelSmsReceiver`).
- `app/src/main/java/com/rolo/telceldatos/worker/WidgetSyncWorker.kt` — Sincronización periódica con `WorkManager`.
- `app/src/main/java/com/rolo/telceldatos/widget/TelcelWidgetProvider.kt` — `AppWidgetProvider` adaptativo (`4×2`, `4×1`, `2×2`).
- `app/src/main/java/com/rolo/telceldatos/ui/` — `MainActivity` (con `BottomSheet` de Ajustes) y `MiTelcelSyncActivity` (`WebView` con auto-expansión).
- `app/src/test/java/com/rolo/telceldatos/data/` — Pruebas unitarias (`TelcelSmsParserTest`, `UsageMathTest`).

## Créditos e inspiración

Este proyecto tomó ideas de arquitectura, precisión y diseño minimalista de los siguientes proyectos de código abierto:

- **[itsdrnoob/DataMonitor](https://github.com/itsdrnoob/DataMonitor)** y **[FOXLIGO/DataPulse](https://github.com/FOXLIGO/DataPulse)** — arquitectura de monitoreo de datos móviles con `NetworkStatsManager`, `WorkManager` y manejo de ciclos personalizados.
- **[Muh-Asad-Habib/data-usage-widget](https://github.com/Muh-Asad-Habib/data-usage-widget)** y **[LeanBitLab/Lwidget](https://github.com/LeanBitLab/Lwidget)** — enfoque minimalista y jerarquía visual limpia para widgets de pantalla de inicio.
- **[amaynez/telcel-widget-agy](https://github.com/amaynez/telcel-widget-agy)** — selección de métricas clave para Telcel (datos restantes, ritmo diario y días de vigencia).

## Aviso legal

Proyecto independiente de código abierto bajo licencia [MIT](LICENSE). No está afiliado, patrocinado ni respaldado por Telcel ni América Móvil.
