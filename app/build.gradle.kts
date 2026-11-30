plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.budsgestures"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.budsgestures"
        minSdk = 29
        targetSdk = 35
        // Each GitHub build gets a higher version number, so Android installs it as an update
        val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = run
        versionName = "0.1.$run"
    }

    // Always sign with the same key (kept in the repo), so a new APK installs over the old one
    // instead of failing with "package conflicts with an existing package".
    signingConfigs {
        create("fixed") {
            storeFile = file("budsgestures.keystore")
            storePassword = "budsgestures"
            keyAlias = "budsgestures"
            keyPassword = "budsgestures"
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("fixed") }
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("fixed") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
