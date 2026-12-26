import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.psychocorn.reader.rendering.api"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    // Публичный контракт использует Flow/StateFlow и типы AndroidX Fragment.
    api(libs.kotlinx.coroutines.core)
    api(libs.androidx.fragment)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
