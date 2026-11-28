# AnotherCheapEndoscopeCamera

Aplicación Android **open source** para usar **endoscopios USB UVC** en el celular: preview en vivo, foto, video y controles básicos de cámara.

**FREE: sin pagos, sin publicidad, para siempre.**

> Probada con un endoscopio USB genérico **JK982** (`6408:8977`) en Android 13 por ADB Wi‑Fi.

## Funciones

- **Preview en vivo** de cámara USB UVC.
- **Foto** y **grabación de video** (`.mp4`).
- **Timer de grabación** y botón para **cancelar** grabación (descarta el archivo).
- **Selector de resolución** desde Configuración.
- **Controles UVC** (si la cámara los soporta): brillo, contraste, saturación, nitidez, gamma, ganancia, exposición, auto exposición, balance de blancos, auto WB.
- **Rotar preview** (0°/90°/180°/270°).
- **Pantalla completa** (tocar la preview para salir).
- **Linterna del celular**.
- **Forzar landscape** (botón rápido y opción en Configuración).
- Panel inferior compacto con scroll horizontal, pensado para portrait/landscape.

## Captura

![AnotherCheapEndoscopeCamera](screenshots/app.png)

## UI

- Panel inferior superpuesto sobre la preview.
- Botón de engranaje: abre Configuración (resolución + controles UVC + landscape).
- Botón de cámara: toma foto.
- Botón rojo: inicia/detiene grabación; durante la grabación aparece timer y cancelar.

## Requisitos

- Android **7.0+** (minSdk 24).
- Celular con soporte **USB OTG**.
- Permiso de **Cámara** (necesario en Android 13 para dispositivos USB UVC).
- Android Studio / JDK 17 / Android SDK para compilar.

## Compilar

```bash
# Windows PowerShell
$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug
```

APK generado en:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Release

Para generar release firmado, crear `keystore.properties` en la raíz (no commitear):

```properties
storeFile=mi-release.jks
storePassword=***
keyAlias=***
keyPassword=***
```

Luego:

```bash
.\gradlew.bat :app:assembleRelease
```

## Instalar por ADB

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.cristianvw.endoscope2 android.permission.CAMERA
```

Si usás ADB por Wi‑Fi porque el puerto USB está ocupado por el endoscopio:

```bash
adb connect <IP_DEL_CELU>:<PUERTO>
adb -s <IP_DEL_CELU>:<PUERTO> install -r app/build/outputs/apk/debug/app-debug.apk
```

## Pedirle la instalación a una IA

Podés copiar y pegar este prompt en una IA con acceso a terminal/ADB (por ejemplo Codex, Claude Code, etc.):

```text
Cloná el repo https://github.com/cristianvw/AnotherCheapEndoscopeCamera, compilá el APK debug de Android y instalalo en mi celular conectado por ADB. Después de instalar, otorgá el permiso android.permission.CAMERA a com.cristianvw.endoscope2. Si ADB por USB no está disponible, ayudame a conectarlo por ADB Wi‑Fi. Cuando termines, decime cómo abrir la app y probar la cámara del endoscopio.
```

## Uso

1. Conectá el endoscopio por USB OTG.
2. Abrí la app y aceptá permisos.
3. Si no aparece imagen, abrí **Configuración** y probá otra resolución.
4. Si la imagen se ve oscura, subí **Brillo** o **Ganancia/Exposición** en Configuración (si el endoscopio lo soporta).
5. Usá el botón rojo para grabar; la **X** cancela la grabación sin guardarla.

## Backend UVC

La app usa **UVCAndroid** (`com.herohan:UVCAndroid:1.0.13`) como backend de cámara UVC.

Se probó también la integración con **AUSBC/libuvc** (`AndroidUSBCamera`), pero hay un conflicto de nativos JNI entre ambas librerías (`libUVCCamera.so` / `libuvc.so` con símbolos para paquetes distintos). Por eso el proyecto deja UVCAndroid como backend activo y incluye los `.so` de UVCAndroid en `app/src/main/jniLibs/`.

## Estructura relevante

```text
app/
  src/main/java/com/example/endoscope/MainActivity.kt
  src/main/res/layout/activity_main.xml
  src/main/res/xml/device_filter.xml
  src/main/jniLibs/               # Nativos UVCAndroid para evitar conflicto JNI
```

## Notas

- La compatibilidad depende del endoscopio UVC: no todos exponen los mismos controles ni todas las resoluciones.
- La rotación aplicada es de preview/vista; la rotación embebida en el archivo guardado puede depender del backend/cámara.
- El `applicationId` es `com.cristianvw.endoscope2` para evitar conflictos con instalaciones previas durante pruebas.

## Licencia y avisos de terceros

Open source. Antes de redistribuir APK/AAB, revisá licencias y obligaciones de dependencias y nativos incluidos.

- Ver [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) para el detalle verificado (UVCAndroid, AndroidUSBCamera/ernestp, nativos en `jniLibs` y pendientes de confirmación).