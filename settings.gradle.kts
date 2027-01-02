pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // io.requery:sqlite-android публикуется только через JitPack под
        // координатами com.github.requery:sqlite-android.
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "reader"

include(":app")
include(":core:design")
include(":core:library")
include(":rendering:api")
include(":rendering:pdf")
include(":rendering:epub")
include(":rendering:webflow")
include(":rendering:docx")
include(":rendering:fb2")
include(":rendering:html")
include(":rendering:txt")
include(":rendering:markdown")
include(":platform:documents")
include(":platform:library")
include(":testing:rendering")
include(":feature:library")
include(":feature:reader")
