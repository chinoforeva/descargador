plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mams.descargador"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mams.descargador"
        minSdk = 26
        targetSdk = 35
        // En GitHub cada compilación sube el número, así Android la acepta como actualización
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Un APK por tipo de procesador (más ligero) + uno universal
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
        }
    }

    // Firma siempre igual (la clave vive en un secreto de GitHub, no en el repositorio).
    // Sin ella, cada APK nuevo no se instalaría encima del anterior.
    val claveFirma = file("descargador.jks")
    if (claveFirma.exists()) {
        signingConfigs {
            create("fija") {
                storeFile = claveFirma
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "descargador"
                keyAlias = "descargador"
                keyPassword = System.getenv("KEYSTORE_PASSWORD") ?: "descargador"
            }
        }
    }

    buildTypes {
        debug {
            if (claveFirma.exists()) signingConfig = signingConfigs.getByName("fija")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (claveFirma.exists()) signingConfigs.getByName("fija")
                            else signingConfigs.getByName("debug")
        }
    }

    // youtubedl-android necesita que las librerías nativas se extraigan al instalar
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // yt-dlp + Python + ffmpeg empaquetados para Android
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
