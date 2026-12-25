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

## Actualizar desde la versión 1

Sube los archivos nuevos **al mismo repositorio** (incluida la carpeta nueva `engine-v82`) y compila otra vez.
El APK se instala encima del anterior: conserva tus transcripciones y modelos, siempre que no cambies
`keystore/transcriptor.p12`.

## Cómo se usa

- **Elegir video o audio**: uno o varios archivos (mp4, mkv, webm, mov, 3gp, mp3, m4a, ogg, wav…). También puedes
  **compartir** un video hacia Transcriptor desde la galería, WhatsApp o el administrador de archivos.
- **Transcribir una carpeta**: procesa todos sus videos, con subcarpetas si quieres. Se saltan los ya
  transcritos y, si lo activas, deja un `.txt` junto a cada video.
- La cola sigue en segundo plano (puedes cerrar la app o apagar la pantalla), con botones de pausa y cancelar.
  Cada video guarda puntos de control: tras un corte, reinicio o pausa continúa donde iba. Para colas de horas,
  acepta «sin restricciones de batería» y deja el teléfono cargando.
- En cada resultado: **imagen grande del video** (tócala para reproducirlo), **anterior / siguiente** (flechas o
  deslizando), copiar, compartir, guardar `.txt`/`.srt` y vista con tiempos. En la vista de carpeta puedes
  copiar todos los textos juntos.

## Modelos

| Nombre en la app | Modelo | Tamaño | RAM recomendada |
| --- | --- | --- | --- |
| Rápida | tiny (q5) | 32 MB | 2 GB |
| Equilibrada | base (q5) | 60 MB | 3 GB |
| Precisa | small (q5) | 190 MB | 4 GB |
| Muy precisa | medium (q5) | 539 MB | 6 GB |
| Turbo (recomendada para precisión) | large-v3-turbo (q5) | 574 MB | 6 GB |
| Turbo sin comprimir | large-v3-turbo | 1,6 GB | 8 GB |
| Máxima | large-v3 (q5) | 1,1 GB | 8 GB |
| Máxima sin comprimir | large-v3 | 3,1 GB | 12 GB |

- **Carpeta de modelos** (Ajustes o el selector de modelo): elige una carpeta del teléfono y los modelos se guardan
  ahí. Si desinstalas la app, al volver a elegirla se usan sin descargarlos otra vez.
- **Importar (.bin)** añade un modelo ggml de Whisper que ya tengas; **Guardar una copia** exporta uno.
- **Precisión máxima** (Ajustes) usa búsqueda por haces: algo mejor y bastante más lenta.

## Cómo está hecho

| Parte | Tecnología |
| --- | --- |
| Interfaz | HTML + CSS + JS sin dependencias, dentro de un WebView (`app/src/main/assets/www`) |
| Audio | `MediaExtractor` + `MediaCodec` de Android → PCM 16 kHz mono, con corte en los silencios |
| Transcripción | [whisper.cpp](https://github.com/ggml-org/whisper.cpp) v1.9.6 vía JNI (`app/src/main/cpp`) |
| Trabajo en segundo plano | Cola persistente + servicio en primer plano, con puntos de control |
| Compilación | Gradle 8.9 · AGP 8.7.3 · Kotlin 2.0.21 · NDK 27 (solo `arm64-v8a`) |
| Velocidad | `engine-v82` compila una segunda librería ARMv8.2 (dotprod + fp16) que se usa si el teléfono la soporta |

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
