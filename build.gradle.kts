import readerbuild.VerifyArchitectureTask

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

tasks.register<VerifyArchitectureTask>("verifyArchitecture") {
    group = "verification"
    description = "Проверяет границы модулей, отсутствие движков в API/UI и форматных ветвей."
}

subprojects {
    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(rootProject.tasks.named("verifyArchitecture"))
    }
}
