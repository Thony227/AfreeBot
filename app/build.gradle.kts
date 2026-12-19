plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.tonorg.autoliker"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.tonorg.autoliker"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        // Les classes android.* du SDK sont des stubs : on ne les appelle pas dans les tests JVM,
        // mais ce réglage évite toute exception "Stub!" si un appel indirect survient.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Aucune dépendance d'exécution : SDK Android + kotlin-stdlib (ajoutée par le plugin Kotlin).
    // JUnit n'est utilisé que pour les tests unitaires JVM (non embarqué dans l'APK).
    testImplementation("junit:junit:4.13.2")
}
