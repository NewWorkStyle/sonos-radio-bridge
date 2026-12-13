plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "de.familie.kuechenradio"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.familie.kuechenradio"
        minSdk = 24          // Android 7
        targetSdk = 33
        versionCode = runNumber
        versionName = "1.0.$runNumber"
    }

    // Fester Schlüssel, damit sich neue Versionen über die alte installieren lassen
    signingConfigs {
        create("familie") {
            storeFile = file("kuechenradio.jks")
            storePassword = "kuechenradio"
            keyAlias = "kuechenradio"
            keyPassword = "kuechenradio"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("familie")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("familie")
        }
    }

    // Die Web-Oberfläche wird aus ../../static übernommen (gleiche Dateien wie die Python-Bridge)
    sourceSets["main"].assets.srcDirs("../../static")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
