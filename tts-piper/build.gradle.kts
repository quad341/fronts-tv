// OPTIONAL on-device neural voice. The code here is Apache-2.0 like the rest of the repo, but it
// pulls in sherpa-onnx's bundled espeak-ng (GPL-3.0) and Piper voices with non-commercial data
// licenses, so any app *binary* that includes this module is subject to those terms.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.frontstv.piper"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("onnx", "bin", "txt") }
}

dependencies {
    implementation(project(":sherpa-onnx"))
}
