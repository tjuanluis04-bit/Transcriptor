// Puente JNI mínimo entre Kotlin y whisper.cpp.
// Clase Kotlin asociada: com.transcriptor.app.WhisperJni (object con @JvmStatic external).
#include <jni.h>

#include <unistd.h>

#include <atomic>
#include <cstdio>
#include <string>

#include "whisper.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "Transcriptor", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "Transcriptor", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (std::fprintf(stderr, __VA_ARGS__), std::fprintf(stderr, "\n"))
#define LOGE(...) (std::fprintf(stderr, __VA_ARGS__), std::fprintf(stderr, "\n"))
#endif

namespace {

std::atomic<bool> g_abort{false};

// whisper.cpp la consulta durante la inferencia: permite cancelar sin esperar al final del bloque.
bool abort_callback(void * /*user_data*/) {
    return g_abort.load();
}

inline whisper_context * as_ctx(jlong ptr) {
    return reinterpret_cast<whisper_context *>(ptr);
}

struct FdReader {
    FILE * file;
};

size_t fd_read(void * ctx, void * output, size_t size) {
    auto * r = static_cast<FdReader *>(ctx);
    return r->file != nullptr ? std::fread(output, 1, size, r->file) : 0;
}

bool fd_eof(void * ctx) {
    auto * r = static_cast<FdReader *>(ctx);
    return r->file == nullptr || std::feof(r->file) != 0;
}

void fd_close(void * ctx) {
    auto * r = static_cast<FdReader *>(ctx);
    if (r->file != nullptr) {
        std::fclose(r->file);
        r->file = nullptr;
    }
}

} // namespace

extern "C" {

// Carga el modelo desde un descriptor de archivo abierto por Android (almacenamiento privado o una
// carpeta elegida por la persona). El descriptor pasa a ser propiedad de esta función.
JNIEXPORT jlong JNICALL
Java_com_transcriptor_app_WhisperJni_loadFd(JNIEnv *, jclass, jint fd) {
    FILE * file = fdopen(fd, "rb");
    if (file == nullptr) {
        close(fd);
        return 0;
    }
    FdReader reader{file};
    whisper_model_loader loader{};
    loader.context = &reader;
    loader.read    = fd_read;
    loader.eof     = fd_eof;
    loader.close   = fd_close;

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;

    whisper_context * ctx = whisper_init_with_params(&loader, cparams);
    fd_close(&reader); // whisper ya lo cierra; esto solo cubre un fallo temprano
    if (ctx == nullptr) LOGE("No se pudo cargar el modelo");
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_transcriptor_app_WhisperJni_release(JNIEnv *, jclass, jlong ptr) {
    if (ptr != 0) whisper_free(as_ctx(ptr));
}

JNIEXPORT void JNICALL
Java_com_transcriptor_app_WhisperJni_setAbort(JNIEnv *, jclass, jboolean value) {
    g_abort.store(value == JNI_TRUE);
}

// Devuelve el número de segmentos (>= 0), -1 si el contexto no es válido, -2 si falló la inferencia
// y -3 si se canceló.
JNIEXPORT jint JNICALL
Java_com_transcriptor_app_WhisperJni_transcribe(JNIEnv * env, jclass, jlong ptr, jfloatArray jsamples,
                                                jint nSamples, jstring jlang, jint threads, jint beamSize) {
    whisper_context * ctx = as_ctx(ptr);
    if (ctx == nullptr) return -1;

    whisper_full_params params = whisper_full_default_params(
        beamSize > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    if (beamSize > 1) params.beam_search.beam_size = beamSize;
    params.print_realtime   = false;
    params.print_progress   = false;
    params.print_timestamps = false;
    params.print_special    = false;
    params.translate        = false;
    params.no_context       = true;
    params.single_segment   = false;
    params.n_threads        = threads > 0 ? threads : 4;
    params.offset_ms        = 0;
    params.abort_callback           = abort_callback;
    params.abort_callback_user_data = nullptr;

    const char * lang = env->GetStringUTFChars(jlang, nullptr);
    std::string language = lang != nullptr ? lang : "auto";
    if (lang != nullptr) env->ReleaseStringUTFChars(jlang, lang);
    params.language = language.c_str(); // "auto" activa la detección de idioma
    params.detect_language = false;

    jfloat * samples = env->GetFloatArrayElements(jsamples, nullptr);
    if (samples == nullptr) return -2;

    // El flag de cancelación lo reinicia Kotlin al empezar cada trabajo (WhisperJni.setAbort(false)).
    const int rc = whisper_full(ctx, params, samples, nSamples);
    env->ReleaseFloatArrayElements(jsamples, samples, JNI_ABORT);

    if (g_abort.load()) return -3;
    if (rc != 0) {
        LOGE("whisper_full devolvió %d", rc);
        return -2;
    }
    return whisper_full_n_segments(ctx);
}

// El texto se devuelve como bytes UTF-8 para evitar problemas de "Modified UTF-8" (emojis, etc.).
JNIEXPORT jbyteArray JNICALL
Java_com_transcriptor_app_WhisperJni_segmentText(JNIEnv * env, jclass, jlong ptr, jint index) {
    whisper_context * ctx = as_ctx(ptr);
    const char * text = ctx != nullptr ? whisper_full_get_segment_text(ctx, index) : nullptr;
    if (text == nullptr) text = "";
    const jsize len = static_cast<jsize>(std::char_traits<char>::length(text));
    jbyteArray out = env->NewByteArray(len);
    if (out != nullptr && len > 0) {
        env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte *>(text));
    }
    return out;
}

// Tiempos en centésimas de segundo, relativos al inicio del bloque transcrito.
JNIEXPORT jlong JNICALL
Java_com_transcriptor_app_WhisperJni_segmentStart(JNIEnv *, jclass, jlong ptr, jint index) {
    return ptr != 0 ? static_cast<jlong>(whisper_full_get_segment_t0(as_ctx(ptr), index)) : 0;
}

JNIEXPORT jlong JNICALL
Java_com_transcriptor_app_WhisperJni_segmentEnd(JNIEnv *, jclass, jlong ptr, jint index) {
    return ptr != 0 ? static_cast<jlong>(whisper_full_get_segment_t1(as_ctx(ptr), index)) : 0;
}

// Código de idioma detectado en la última transcripción ("es", "en", ...), o "" si no hay.
JNIEXPORT jstring JNICALL
Java_com_transcriptor_app_WhisperJni_language(JNIEnv * env, jclass, jlong ptr) {
    if (ptr == 0) return env->NewStringUTF("");
    const int id = whisper_full_lang_id(as_ctx(ptr));
    const char * code = id >= 0 ? whisper_lang_str(id) : nullptr;
    return env->NewStringUTF(code != nullptr ? code : "");
}

} // extern "C"
