cmake_minimum_required(VERSION 3.22.1)
project(transcriptor LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Sin optimizaciones la inferencia es decenas de veces más lenta (también en "debug").
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# Este mismo CMake genera dos librerías (ver app/ y engine-v82/):
#   transcriptor      -> cualquier arm64
#   transcriptor_v82  -> arm64 moderno (dotprod + fp16), bastante más rápida con modelos grandes
set(TRANSCRIPTOR_LIB "transcriptor" CACHE STRING "Nombre de la librería JNI")
set(TRANSCRIPTOR_ARM_ARCH "" CACHE STRING "Valor de -march para la variante optimizada")

# whisper.cpp lo clona el workflow de GitHub Actions en esta misma carpeta.
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp)
if (NOT EXISTS ${WHISPER_DIR}/CMakeLists.txt)
    message(FATAL_ERROR
        "Falta whisper.cpp en ${WHISPER_DIR}. Ejecuta:\n"
        "  git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp.git app/src/main/cpp/whisper.cpp")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
if (TRANSCRIPTOR_ARM_ARCH)
    set(GGML_CPU_ARM_ARCH "${TRANSCRIPTOR_ARM_ARCH}" CACHE STRING "" FORCE)
endif()

add_subdirectory(${WHISPER_DIR} whisper_build EXCLUDE_FROM_ALL)

add_library(${TRANSCRIPTOR_LIB} SHARED whisper_jni.cpp)
target_link_libraries(${TRANSCRIPTOR_LIB} PRIVATE whisper)

if (ANDROID)
    target_link_libraries(${TRANSCRIPTOR_LIB} PRIVATE log android)
    # Alineación a 16 KB: requerida por Android 15+ en dispositivos con páginas de 16 KB.
    target_link_options(${TRANSCRIPTOR_LIB} PRIVATE -Wl,-z,max-page-size=16384)
endif()
