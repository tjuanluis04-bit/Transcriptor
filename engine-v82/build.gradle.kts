// Segunda copia del motor de voz, compilada con instrucciones ARMv8.2 (dotprod + fp16). Con los modelos
// grandes es bastante más rápida; la app la usa solo si el procesador del teléfono las soporta.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.transcriptor.engine.v82"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_static",
                    "-DTRANSCRIPTOR_LIB=transcriptor_v82",
                    "-DTRANSCRIPTOR_ARM_ARCH=armv8.2-a+dotprod+fp16"
                )
                targets += "transcriptor_v82"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../app/src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
