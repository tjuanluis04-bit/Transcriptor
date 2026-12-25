plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.transcriptor.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.transcriptor.app"
        minSdk = 26
        targetSdk = 34 // sin edge-to-edge forzado: la interfaz web gestiona las barras del sistema
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = 2000 + run // siempre mayor que la versión 1, para instalarse encima
        versionName = "2.0.$run"

        ndk {
            // Todos los teléfonos Android modernos son arm64. Añade "x86_64" si quieres probar en emulador.
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // La misma clave en cada compilación: así cada APK nuevo se instala encima del anterior.
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/transcriptor.p12")
            storeType = "pkcs12"
            storePassword = "transcriptor"
            keyAlias = "transcriptor"
            keyPassword = "transcriptor"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":engine-v82"))
}
