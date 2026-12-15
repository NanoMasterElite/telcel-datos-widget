# Telcel Datos — Android Home Screen Widget

Widget nativo para Android (Kotlin) diseñado para monitorear en tiempo real el consumo de datos móviles de recargas prepago **Telcel Amigo Sin Límite** directamente desde tu pantalla de inicio.

<p align="center">
  <img src="docs/widget-preview.png" alt="Vista previa del widget Telcel Datos 4x2" width="420" />
</p>

## Características principales

- **Widget adaptativo estilo One UI Dark Glass (`4×2`, `4×1` y `2×2`):**
  - Muestra GB disponibles, porcentaje restante, consumo real **de hoy**, presupuesto diario (`MB/día`), total usado/incluido, barra de progreso con semáforo dinámico (azul >35%, ámbar 15–35%, rojo ≤15% o ≤3 días), app con mayor consumo libre y tráfico excluido de redes ilimitadas.
  - Botones directos de **actualización instantánea (`↻`)** y **Sync Mi Telcel**.
- **Motor híbrido de alta precisión (100% local):**
  - **Detección automática por SMS Telcel:** reconoce recargas reales (`Tu recarga de ... de Saldo Amigo Folio ... activo el paquete SIN LIMITE ...`), prioriza el paquete activado en caso de cobro de *Adelanta*, detecta alertas de consumo (`50%`, `80%`, `Agotaste los datos`) y filtra SMS promocionales (`2890`, Claro Música, Amazon Prime, etc.).
  - **Medición nativa con `NetworkStatsManager.queryDetails`:** recorta proporcionalmente las cubetas horarias de Android en los límites exactos de inicio/fin de recarga.
  - **Exclusión inteligente de tráfico ilimitado:**
    - Redes sociales ilimitadas configurables por app (WhatsApp, Facebook, Messenger, Instagram, X, Snapchat).
    - Detección y exclusión automática de ventanas de **Internet por tiempo ilimitado** (1–4 horas) a partir de los SMS de activación y expiración.
  - **Sincronización en 1 toque con Mi Telcel (`WebView`):** lee el resumen o el detalle en MB directamente desde `mitelcel.com` (manteniendo sesión local en cookies) y calibra el contador local a partir de ese instante.
  - **Soporte para Promoción Doble de Gigas (2×):** toggle configurable para usuarios con promociones de doble cuota (ej. `ASL $200` de `3.5 GB` → `7.0 GB`).
- **Alertas locales inteligentes:** notificación única por ciclo cuando tus datos bajan de `15%` o quedan `≤ 2 días` de vigencia.

## Privacidad y permisos

Todo el procesamiento ocurre **100% en tu dispositivo**. La app no envía telemetría, SMS ni historial de consumo a ningún servidor externo.

| Permiso | Para qué se usa | Obligatorio |
|---|---|---|
| `PACKAGE_USAGE_STATS` | Leer tráfico móvil por app vía `NetworkStatsManager` | Sí |
| `READ_SMS` / `RECEIVE_SMS` | Detectar automáticamente SMS oficiales de recarga/saldo de Telcel | Opcional (puede usarse en modo manual) |
| `INTERNET` | Abrir `mitelcel.com` en el sincronizador integrado bajo demanda | Opcional |
| `POST_NOTIFICATIONS` | Mostrar alertas locales de pocos datos (≤15%) o vencimiento (≤2 días) | Opcional |

## Compilación local

Requisitos: **JDK 17** y **Android SDK 35**.

```bash
./gradlew testDebugUnitTest assembleDebug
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

- `app/src/main/java/com/rolo/telceldatos/data/TelcelSmsParser.kt` — Parser de SMS reales de Telcel (recargas, *Internet por tiempo*, alertas y filtro anti-spam).
- `app/src/main/java/com/rolo/telceldatos/data/DataUsageRepository.kt` — Agregación de `NetworkStatsManager.queryDetails` con exclusión de redes ilimitadas y ventanas de tiempo ilimitado.
- `app/src/main/java/com/rolo/telceldatos/data/MiTelcelDomParser.kt` — Extractor de métricas desde el DOM renderizado de `mitelcel.com`.
- `app/src/main/java/com/rolo/telceldatos/data/AlertNotifier.kt` — Notificaciones locales de saldo bajo y vencimiento próximo.
- `app/src/main/java/com/rolo/telceldatos/widget/TelcelWidgetProvider.kt` — `AppWidgetProvider` adaptativo (`4×2`, `4×1`, `2×2`).
- `app/src/main/java/com/rolo/telceldatos/ui/MiTelcelSyncActivity.kt` — Sincronizador integrado con `WebView`.

## Aviso legal

Proyecto independiente de código abierto bajo licencia [MIT](LICENSE). No está afiliado, patrocinado ni respaldado por Telcel ni América Móvil.
