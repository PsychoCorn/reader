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
    }
}

rootProject.name = "reader"

include(":app")
include(":core:design")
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
include(":testing:rendering")
include(":feature:reader")
