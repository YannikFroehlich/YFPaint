import java.util.Properties

// AGP 9 compiles Kotlin itself (built-in Kotlin), no kotlin-android plugin needed.
plugins {
    id("com.android.application") version "9.2.1"
}

android {
    namespace = "de.yf.paint"
    compileSdk = 36
    defaultConfig {
        applicationId = "de.yf.paint"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "1.0"
    }
    // One key for debug and release builds, so either can be installed over the other without uninstalling
    // (uninstalling deletes the gallery). keystore.properties is gitignored; without it the default debug key is used.
    val keys = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keys != null) create("yf") {
            storeFile = file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        val yf = signingConfigs.findByName("yf")
        debug { if (yf != null) signingConfig = yf }
        release { signingConfig = yf }
    }
}

dependencies {
    // Front-buffered rendering (LowLatencyCanvasView) for the stroke in progress.
    implementation("androidx.graphics:graphics-core:1.0.4")
    // Predicts where the pen goes next, drawn as a short temporary tail to hide the remaining latency.
    implementation("androidx.input:input-motionprediction:1.0.1")
    // FileProvider for "Teilen". graphics-core already ships this version, declared only to compile against it.
    implementation("androidx.core:core:1.10.1")
}
