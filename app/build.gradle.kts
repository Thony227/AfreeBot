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

    // Build only the Android CPU architectures relevant to real phones.
    // Separate APKs prevent shipping both native ML Kit binaries in one file.
    splits {
        abi {
            isEnable = true
            reset()
            if (project.findProperty("modelOnlyArm64") == "true") {
                include("arm64-v8a")
            } else {
                include("arm64-v8a", "armeabi-v7a")
            }
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // CI signs this optimized test build with the standard debug key.
            signingConfig = signingConfigs.getByName("debug")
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
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
}
