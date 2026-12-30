# QR Split

Aplicación Android experimental para usar la cámara como lector QR mientras otra aplicación se muestra en la segunda ventana de Android.

## Primera versión
- Vista previa de la cámara trasera mediante CameraX.
- Detección local de códigos QR mediante Google ML Kit.
- Muestra el contenido del QR detectado.
- Actividad redimensionable para la función multiventana del sistema.

## Limitación de Android
Una aplicación Android normal no puede obligar universalmente al sistema a dividir la pantalla ni elegir la posición de cualquier otra app. Eso depende de Android, del fabricante y de si la aplicación elegida admite multiventana.

Para probarlo: abre QR Split, entra a Recientes, toca el icono de QR Split y selecciona **Pantalla dividida**. Luego abre WhatsApp u otra app en la segunda mitad. Mantén la cámara apuntando al QR.

El lector usa la cámara física. No captura ni analiza directamente los píxeles de la pantalla. Leer un QR de vinculación tampoco garantiza que WhatsApp complete la vinculación: eso lo controla WhatsApp.

## Requisitos
- Android Studio Ladybug o posterior.
- JDK 17.
- Android SDK 35.
- Android 8.0 o posterior con cámara.

## Compilar
Abre el proyecto en Android Studio, espera la sincronización de Gradle y ejecuta:
**Build > Build Bundle(s) / APK(s) > Build APK(s)**.

APK de depuración:
`app/build/outputs/apk/debug/app-debug.apk`

## Permisos
La app solicita permiso de cámara. El reconocimiento se realiza localmente en el dispositivo.

## Estado
Base inicial de desarrollo. Todavía requiere compilación y pruebas en un dispositivo real, incluido el ZTE Blade V60.
