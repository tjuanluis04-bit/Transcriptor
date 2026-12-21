# Transcriptor

App Android que transcribe los videos y audios de tu teléfono y te deja todo el texto listo para copiar.
La transcripción se hace **en el propio teléfono** con Whisper: sin cuentas, sin subir nada, sin internet
(solo se necesita una vez para descargar el modelo de voz).

## Conseguir el APK con GitHub Actions

1. Crea un repositorio en GitHub y sube **todo** el contenido de esta carpeta. Incluye la carpeta oculta
   `.github` (ahí está el workflow) y la carpeta `keystore`.
2. Entra en la pestaña **Actions**. El workflow **Compilar APK** se ejecuta solo en cada push a `main`;
   también puedes lanzarlo con **Run workflow**.
3. La primera vez tarda entre 10 y 20 minutos. Cuando termine, descarga el APK desde **Releases**
   (columna derecha del repositorio) o desde el artefacto **Transcriptor-APK** del ejecución.
4. Instálalo en el teléfono (Android 8.0 o superior, 64 bits). Android te pedirá permitir
   «instalar apps desconocidas» para la app desde la que lo abras.

Los APK nuevos se instalan encima de los anteriores sin desinstalar nada, porque todos se firman con
la clave de `keystore/transcriptor.p12`. Si borras esa carpeta, el workflow crea una clave nueva y
Android pedirá desinstalar la versión anterior.

## Cómo se usa

- **Elegir video o audio**: selecciona uno o varios archivos (mp4, mkv, webm, mov, 3gp, mp3, m4a, ogg, wav…).
- También puedes **compartir** un video hacia Transcriptor desde la galería, WhatsApp o el administrador de archivos.
- Mientras trabaja ves el avance y el texto apareciendo en vivo. Puedes salir de la app: sigue en segundo plano
  con una notificación.
- En el resultado: **Copiar todo**, **Compartir**, **Guardar** como `.txt` o `.srt` (subtítulos), vista **Con tiempos**
  y tamaño de letra ajustable. El texto también se puede seleccionar con el dedo.
- **Calidad**: Rápida (32 MB), Equilibrada (60 MB, recomendada) o Precisa (190 MB). Cada modelo se descarga una sola vez.

## Cómo está hecho

| Parte | Tecnología |
| --- | --- |
| Interfaz | HTML + CSS + JS sin dependencias, dentro de un WebView (`app/src/main/assets/www`) |
| Audio | `MediaExtractor` + `MediaCodec` de Android → PCM 16 kHz mono, con corte en los silencios |
| Transcripción | [whisper.cpp](https://github.com/ggml-org/whisper.cpp) v1.9.6 vía JNI (`app/src/main/cpp`) |
| Trabajo en segundo plano | Servicio en primer plano con notificación y botón «Cancelar» |
| Compilación | Gradle 8.9 · AGP 8.7.3 · Kotlin 2.0.21 · NDK 27 (solo `arm64-v8a`) |

El workflow descarga whisper.cpp en cada compilación (`git clone --branch v1.9.6`), así que el repositorio
queda pequeño. Para cambiar de versión, edita esa línea de `.github/workflows/build-apk.yml`.

## Ver la interfaz en el navegador del computador

Abre una terminal en `app/src/main/assets/www` y ejecuta `python3 -m http.server 8000`; luego visita
`http://localhost:8000`. Sin la app Android, `dev/mock-native.js` simula el motor con datos de ejemplo,
así que puedes retocar `styles.css` y `app.js` y ver el resultado al instante.

## Si el workflow falla

Abre el run fallido, entra en el paso que salió en rojo y copia las últimas líneas del registro.
Los fallos más comunes son: subir el proyecto sin la carpeta `.github` (no aparece el workflow) o sin `gradle/wrapper`.

## Licencias

Whisper (modelos, OpenAI) y whisper.cpp: MIT. Tipografías Bricolage Grotesque y Literata: SIL Open Font License
(ver `app/src/main/assets/www/fonts`).
