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
        versionCode = 1
        versionName = "0.1"
    }
}

dependencies {
    // Front-buffered rendering (LowLatencyCanvasView) for the stroke in progress.
    implementation("androidx.graphics:graphics-core:1.0.4")
    // Predicts where the pen goes next, drawn as a short temporary tail to hide the remaining latency.
    implementation("androidx.input:input-motionprediction:1.0.1")
}
