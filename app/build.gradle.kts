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

    // The signing key is never in the repo: the GitHub build decodes it from the encrypted
    // secrets SIGNING_KEYSTORE_BASE64 / SIGNING_PASSWORD into a temporary file and passes its
    // path here. Without them (a fork, or a build on another computer) the build is signed
    // with that computer's own debug key, which can't update the installed app.
    val keystorePath = System.getenv("SIGNING_KEYSTORE_FILE")
    val keystorePassword = System.getenv("SIGNING_PASSWORD")
    val haveKey = !keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank()
    signingConfigs {
        if (haveKey) create("release") {
            storeFile = file(keystorePath!!)
            storePassword = keystorePassword
            keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "budsgestures"
            keyPassword = keystorePassword
        }
    }

    buildTypes {
        // this is the build that gets published, so nobody should be able to attach a debugger to it
        debug { isDebuggable = false; if (haveKey) signingConfig = signingConfigs.getByName("release") }
        release { isMinifyEnabled = false; if (haveKey) signingConfig = signingConfigs.getByName("release") }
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
