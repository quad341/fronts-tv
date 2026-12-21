import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val ktor = "3.0.3"

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } } // host tests on Linux
    linuxX64() // Kotlin/Native tests on Linux: same stdlib (e.g. regex engine) as iOS/tvOS

    // Apple targets build only on macOS (CI); Gradle skips them elsewhere.
    listOf(iosArm64(), iosSimulatorArm64(), tvosArm64(), tvosSimulatorArm64()).forEach {
        it.binaries.framework { baseName = "FrontsShared"; isStatic = true }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            api("io.ktor:ktor-client-core:$ktor")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
        }
        androidMain.dependencies { implementation("io.ktor:ktor-client-okhttp:$ktor") }
        jvmMain.dependencies { implementation("io.ktor:ktor-client-okhttp:$ktor") }
        appleMain.dependencies { implementation("io.ktor:ktor-client-darwin:$ktor") }
        linuxMain.dependencies { implementation("io.ktor:ktor-client-cio:$ktor") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("io.ktor:ktor-client-mock:$ktor")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
        }
    }
}

android {
    namespace = "app.frontstv.shared"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
