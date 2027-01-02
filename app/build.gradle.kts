import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.psychocorn.reader"
    compileSdk = 37
    compileSdkExtension = 19

    defaultConfig {
        applicationId = "io.github.psychocorn.reader"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":feature:reader"))
    implementation(project(":feature:library"))
    implementation(project(":core:library"))
    implementation(project(":platform:library"))
    implementation(project(":rendering:api"))
    implementation(project(":rendering:pdf"))
    implementation(project(":rendering:epub"))
    implementation(project(":rendering:docx"))
    implementation(project(":rendering:fb2"))
    implementation(project(":rendering:html"))
    implementation(project(":rendering:txt"))
    implementation(project(":rendering:markdown"))
    implementation(project(":rendering:webflow"))
    implementation(project(":platform:documents"))
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(project(":testing:rendering"))
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit.ktx)
}
