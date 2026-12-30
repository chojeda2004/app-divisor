# QR Split Bridge

Herramienta experimental para capturar la mitad de la pantalla donde aparece un QR y convertirla en un vídeo H.264 estático que puede servir como fuente de una cámara virtual.

## Qué hace esta app

1. Solicita permiso de captura de pantalla de Android (MediaProjection).
2. Mantiene una captura de pantalla en un servicio en primer plano.
3. Permite elegir la mitad superior, inferior, izquierda o derecha.
4. Desde la notificación, el usuario pulsa **Capturar QR** mientras el código está visible.
5. Genera `DCIM/Camera1/virtual.mp4` con el fotograma capturado.

## Qué NO hace por sí sola

Android no permite a una aplicación normal sustituir la cámara de otra aplicación mediante el permiso de Accesibilidad. Esta app solo prepara el vídeo. Para que WhatsApp consuma ese vídeo como cámara se necesita una capa de inyección de cámara dentro del proceso de la instancia que escanea.

## Ruta experimental sin root

El proyecto abierto [VCAM](https://github.com/Yaahua/vcam) declara soporte para Camera1/Camera2 y para LSPatch sin root. La ruta experimental sería:

1. Hacer copia de seguridad de los chats de la instancia de WhatsApp que se va a modificar.
2. Instalar y configurar LSPatch Manager y VCAM desde sus proyectos oficiales.
3. Parchear únicamente la instancia que va a escanear, seleccionando el módulo VCAM.
4. Dar a esa instancia permiso de lectura de vídeos/archivos cuando el sistema lo permita.
5. En VCAM, seleccionar la fuente local y usar `DCIM/Camera1/virtual.mp4`.
6. Abrir de nuevo el escáner de WhatsApp después de capturar el QR.

**Advertencias importantes:**
- LSPatch está archivado y en modo solo lectura desde diciembre de 2023. No se garantiza compatibilidad con todas las versiones de Android, WhatsApp o ROM.
- LSPatch reempaqueta la aplicación objetivo. La firma del APK modificado puede cambiar; Android puede impedir instalarlo encima de la versión original. No desinstales WhatsApp ni borres sus datos sin verificar antes una copia de seguridad que se pueda restaurar.
- Este flujo todavía necesita pruebas reales con la versión de Android del teléfono, la versión de WhatsApp y el paquete de la segunda instancia.
- Si WhatsApp marca la pantalla del QR como segura, Android puede entregar una captura negra. La aplicación debe informar ese caso, no saltárselo.

## Compilación

El proyecto usa Kotlin, AndroidX y Android Gradle Plugin 8.7.3. El APK de depuración se compila automáticamente con GitHub Actions al subir cambios a `main`.

## Privacidad

La captura de pantalla se procesa localmente en el dispositivo. El vídeo se guarda en el almacenamiento multimedia local. No se envía a ningún servidor.
